package main

import (
	"context"
	"errors"
	"io"
	"net"
	"os"
	"sync"
	"sync/atomic"
	"time"
)

// Called with both the router and monitor locks. An unreachable literal
// remains a failed group member (not an unknown, implicitly healthy peer).
// Record the actual loss once; re-ranking must not restart the outage.
func (r *Router) markMissingFamiliesLocked(ns NetworkState, paths map[PathHealthKey]bool) {
	now := time.Now()
	for k := range paths {
		p := ns.Wifi
		if k.Kind == KindCellular {
			p = ns.Cellular
		}
		if (r.proxyIPv4Only && !p.HasV4) || proxyRestricted(r.nodeConfigs[k.NodeID].Host, r.proxyIPv4Only) {
			continue
		}
		if !physHasAnyIP(p) || r.outbounds["node:"+k.NodeID] == nil || r.proxyReachableLocked(r.nodeConfigs[k.NodeID].Host, p) {
			continue
		}
		if e := r.health.entries[k]; e != nil && e.familyDown {
			continue
		}
		r.health.entries[k] = &healthEntry{state: HealthUnhealthy, familyDown: true, failedSince: now, lastError: "proxy_family_unavailable"}
	}
}

func (r *Router) resetNetworksLocked(old, next NetworkState) {
	m := r.health
	m.mu.Lock()
	defer m.mu.Unlock()
	changed := func(k PathHealthKey) bool {
		host := r.nodeConfigs[k.NodeID].Host
		mask := func(p PhysicalNet) PhysicalNet { return proxyTransport(p, r.proxyIPv4Only) }
		return k.Kind == KindWifi && proxyLinkChanged(host, mask(old.Wifi), mask(next.Wifi)) || k.Kind == KindCellular && proxyLinkChanged(host, mask(old.Cellular), mask(next.Cellular))
	}
	for k, e := range m.entries {
		if !changed(k) {
			continue
		}
		if e.confirmCancel != nil {
			e.confirmCancel()
		}
		if e.recoverCancel != nil {
			e.recoverCancel()
		}
		delete(m.pending, k)
		delete(m.entries, k)
	}
	paths := boundPaths(r.rules)
	r.markMissingFamiliesLocked(next, paths)
	if r.recheckFactory == nil {
		return
	}
	provider := func(kind NetKind) (PhysicalDialer, bool) {
		p, ok := r.proxyNetForKind(kind)
		if !ok {
			return nil, false
		}
		return r.recheckFactory(kind, p), true
	}
	for k := range paths {
		if !changed(k) {
			continue
		}
		p := next.Wifi
		if k.Kind == KindCellular {
			p = next.Cellular
		}
		ob := r.outbounds["node:"+k.NodeID]
		if !physHasAnyIP(p) || ob == nil || !r.proxyReachableLocked(r.nodeConfigs[k.NodeID].Host, p) {
			continue
		}
		e := &healthEntry{state: HealthUnhealthy, failedSince: time.Now()}
		m.entries[k] = e
		m.queueRecoveryLocked(k, e, ob, provider)
	}
}

// A group outage starts with the last viable member. All members must fail
// another recovery check after that deadline. Empty groups wait from binding time.
func (r *Router) waiting(kind NetKind, ref OutboundRef, obs map[string]Outbound) bool {
	m := r.health
	p := r.nets.Wifi
	if kind == KindCellular {
		p = r.nets.Cellular
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.fallbackWait <= 0 {
		return false
	}
	last := ref.boundAt
	var firstCheck time.Time
	live := false
	for _, id := range ref.NodeIDs {
		if (r.proxyIPv4Only && !p.HasV4) || proxyRestricted(r.nodeConfigs[id].Host, r.proxyIPv4Only) {
			continue
		}
		if obs["node:"+id] == nil {
			continue
		}
		e := m.entries[PathHealthKey{kind, id}]
		if !r.proxyReachableLocked(r.nodeConfigs[id].Host, p) {
			// No packet can reach this literal. Its missing address family
			// confirms the outage without dialing, even in mixed groups.
			if e == nil || !e.familyDown || e.failedSince.IsZero() {
				return true
			}
			if e.failedSince.After(last) {
				last = e.failedSince
			}
			continue
		}
		live = true
		if e == nil || (e.state != HealthUnhealthy && e.state != HealthRecovering) || e.failedSince.IsZero() || e.confirmedAt.IsZero() {
			return true
		}
		if e.failedSince.After(last) {
			last = e.failedSince
		}
		if firstCheck.IsZero() || e.confirmedAt.Before(firstCheck) {
			firstCheck = e.confirmedAt
		}
	}
	if !live {
		return last.IsZero() || time.Since(last) < m.fallbackWait
	}
	// First successful recovery probe does not revoke an already qualified fallback.
	return firstCheck.Before(last.Add(m.fallbackWait))
}

// Only proxy flows have an observer. No payloads or destinations are retained.
type flowWatch struct {
	activity             *atomic.Int64
	nextSend             time.Time
	mu                   sync.Mutex
	m                    *PathHealthMonitor
	key                  PathHealthKey
	entry                *healthEntry
	phys                 PhysicalDialer
	ob                   Outbound
	provider             func(NetKind) (PhysicalDialer, bool)
	valid                func() bool
	sent, received, done bool
	timer                *time.Timer
	nextUpdate           time.Time
}

func (r *Router) watch(ctx context.Context, uid int, d RouteDecision, phys PhysicalDialer, ob Outbound, provider func(NetKind) (PhysicalDialer, bool)) *flowWatch {
	if d.NodeID == "" {
		return nil
	}
	// Keep only identity fields, never a full RouteDecision or its DNS slices.
	kind, handle, gen, outboundID := d.Kind, d.Handle, d.RuleGen, d.OutboundID
	flag := d.revoked
	validLocked := func() bool {
		if (flag != nil && flag.Load()) || ctx.Err() != nil {
			return false
		}

		net := r.nets.Wifi
		if kind == KindCellular {
			net = r.nets.Cellular
		}
		return r.uidRuleGens[uid] == gen && net.Handle == handle && r.outbounds[outboundID] == ob
	}
	valid := func() bool { r.mu.RLock(); defer r.mu.RUnlock(); return validLocked() }
	r.mu.RLock()
	defer r.mu.RUnlock()
	if !validLocked() {
		return nil
	}
	k := PathHealthKey{d.Kind, d.NodeID}
	r.health.mu.Lock()
	e := r.health.getOrCreateLocked(k)
	r.health.mu.Unlock()
	return &flowWatch{activity: d.activity, m: r.health, key: k, entry: e, phys: phys, ob: ob, provider: provider, valid: valid}
}

func (w *flowWatch) close() {
	if w == nil {
		return
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	w.done = true
	if w.timer != nil {
		w.timer.Stop()
		w.timer = nil
	}
}

// Called by the client reader only. Upload-only traffic also keeps this group active.
func (w *flowWatch) sentBytes() {
	if w == nil || w.activity == nil {
		return
	}
	now := time.Now()
	if !now.Before(w.nextSend) {
		w.nextSend = now.Add(time.Second)
		w.activity.Add(1)
	}
}

func (w *flowWatch) sentRequest(timeout time.Duration) {
	if w == nil {
		return
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.done || w.sent || w.received {
		return
	}
	w.sent = true
	if timeout > 0 {
		w.timer = time.AfterFunc(timeout, func() { w.fail("no_first_response", true) })
	}
}

func (w *flowWatch) fail(reason string, requireSent bool) {
	w.recordFailure(reason, requireSent, false)
}
func (w *flowWatch) transportError(err error, reason string) {
	if err == nil || errors.Is(err, net.ErrClosed) || errors.Is(err, os.ErrDeadlineExceeded) || errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
		return
	}
	var ne net.Error
	if errors.As(err, &ne) && ne.Timeout() {
		return
	}
	w.recordFailure(reason, true, !errors.Is(err, io.EOF))
}
func (w *flowWatch) recordFailure(reason string, requireSent, afterResponse bool) {
	if w == nil {
		return
	}
	w.mu.Lock()
	if w.done || (w.received && !afterResponse) || (requireSent && !w.sent && !w.received) {
		w.mu.Unlock()
		return
	}
	if w.received {
		reason = "stream_reset"
	}
	w.done = true
	if w.timer != nil {
		w.timer.Stop()
		w.timer = nil
	}
	w.mu.Unlock()
	if w.valid() {
		w.m.failure(w.key, w.entry, w.phys, w.ob, reason, w.provider)
	}
}

// Only called by the upstream reader. Sample ongoing traffic at most once per second.
func (w *flowWatch) response() {
	if w == nil {
		return
	}
	now := time.Now()
	if now.Before(w.nextUpdate) {
		return
	}
	w.nextUpdate = now.Add(time.Second)
	if w.activity != nil {
		w.activity.Add(1)
	}
	w.mu.Lock()
	if w.timer != nil {
		w.timer.Stop()
		w.timer = nil
	}
	w.received = true
	w.mu.Unlock()
	if !w.valid() {
		return
	}
	w.m.mu.Lock()
	defer w.m.mu.Unlock()
	e := w.entry
	if w.m.entries[w.key] != e {
		return
	}
	e.lastTraffic = now
	if e.state == HealthHealthy || e.state == HealthDegraded {
		e.failStreak = 0
		e.lastError = ""
		e.lastCheckedAt = now.UnixMilli()
		if e.confirmCancel != nil {
			e.confirmCancel()
			e.confirmCancel = nil
			e.probing = false
			e.state = HealthHealthy
		}
	}
}
