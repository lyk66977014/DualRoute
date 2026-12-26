package main

import (
	"context"
	"io"
	"net"
	"slices"
	"strings"
	"sync/atomic"
	"time"
)

// All decisions on one UID/egress share a revocation flag. It stays valid across
// unrelated changes and is checked both before dial and at socket registration.
type routeKey struct {
	uid              int
	gen, handle      uint64
	kind             NetKind
	node, path       string
	v6, virtual, lan bool
}

func (d RouteDecision) key(uid int) routeKey {
	return routeKey{uid, d.RuleGen, d.Handle, d.Kind, d.NodeID, d.PathKey, d.IsV6, d.VirtualDNS, d.IsLanBypass}
}
func (d RouteDecision) expired() bool { return d.revoked != nil && d.revoked.Load() }

func (r *Router) decisionCurrent(uid int, d RouteDecision) bool {
	return r.IsFlowCurrent(uid, d.RuleGen) && !d.expired()
}

type retirements struct {
	cancel []context.CancelFunc
	close  []io.Closer
}

func (b retirements) finish() int {
	for _, fn := range b.cancel {
		fn()
	}
	for _, c := range b.close {
		if c != nil {
			_ = c.Close()
		}
	}
	return len(b.close)
}

// Lock order: mu before connMu. Never close sockets while either lock is held.
func (r *Router) retireLocked(match func(routeKey) bool) retirements {
	return r.retireMatchingLocked(func(k routeKey, _ bool) bool { return match(k) })
}
func (r *Router) retireMatchingLocked(match func(routeKey, bool) bool) retirements {
	var b retirements
	r.connMu.Lock()
	defer r.connMu.Unlock()
	for k, flag := range r.tickets {
		if match(k, false) {
			flag.Store(true)
			delete(r.tickets, k)
		}
	}
	for id, d := range r.inFlightDials {
		if match(d.route, false) {
			b.cancel = append(b.cancel, d.Cancel)
			delete(r.inFlightDials, id)
		}
	}
	for id, c := range r.conns {
		if match(routeKey{c.UID, c.RuleGen, c.Handle, c.Kind, c.NodeID, c.PathKey, c.IsV6, c.VirtualDNS, c.IsLanBypass}, !c.dns && !c.VirtualDNS) {
			b.close = append(b.close, c.Closer)
			delete(r.conns, id)
		}
	}
	return b
}

func (r *Router) issueTicket(uid int, d *RouteDecision) {
	k := d.key(uid)
	r.connMu.Lock()
	defer r.connMu.Unlock()
	flag := r.tickets[k]
	if flag == nil {
		flag = new(atomic.Bool)
		r.tickets[k] = flag
	}
	d.revoked = flag
}
func (r *Router) clearTicketsLocked(changed map[int]bool) {
	for k, flag := range r.tickets {
		if changed == nil || changed[k.uid] {
			flag.Store(true)
			delete(r.tickets, k)
		}
	}
}

// The native engine is also used without Xray in lightweight builds.
type networkBound interface {
	updateHandles(NetworkState) func()
}

func (r *Router) updateInstancesLocked() []func() {
	var releases []func()
	for _, ob := range r.outbounds {
		if x, ok := ob.(networkBound); ok {
			ns := r.nets
			ns.Wifi = proxyTransport(ns.Wifi, r.proxyIPv4Only)
			ns.Cellular = proxyTransport(ns.Cellular, r.proxyIPv4Only)
			if release := x.updateHandles(ns); release != nil {
				releases = append(releases, release)
			}
		}
	}
	return releases
}

// A binding belongs to the UID and slot, not the shared node. URL Test reordering
// or an unrelated edit must not restart its outage clock.
func (r *Router) bindSlotsLocked(next, prev map[int]AppPolicyRule, changed map[string]bool) {
	now := time.Now()
	activity := map[string]*atomic.Int64{}
	for uid, rule := range next {
		old, had := prev[uid]
		bind := func(kind NetKind, ref *OutboundRef, prior OutboundRef) {
			if ref.Type != OutboundTypeProxy {
				return
			}
			ref.boundAt = now
			if had && old.Policy == rule.Policy && old.AllowProxyFallback() == rule.AllowProxyFallback() && prior.Type == ref.Type && prior.Binding == ref.Binding && !prior.boundAt.IsZero() {
				a, b := slices.Clone(prior.NodeIDs), slices.Clone(ref.NodeIDs)
				slices.Sort(a)
				slices.Sort(b)
				if slices.Equal(a, b) && !slices.ContainsFunc(b, func(id string) bool { return changed[id] }) {
					ref.boundAt = prior.boundAt
				}
			}
			if strings.HasPrefix(ref.Binding, "group:") {
				key := string(kind) + ":" + ref.Binding
				counter := activity[key]
				if counter == nil {
					counter = r.groupActivity[key]
				}
				if counter == nil {
					counter = new(atomic.Int64)
				}
				activity[key] = counter
				ref.activity = counter
			}
		}
		bind(KindWifi, &rule.WifiOutbound, old.WifiOutbound)
		bind(KindCellular, &rule.CellularOutbound, old.CellularOutbound)
		next[uid] = rule
	}
	r.groupActivity = activity
}

// A proxy can tunnel IPv6 over IPv4. Only direct traffic depends on the target family.
func lostCapability(a, b PhysicalNet) bool {
	return a.Handle != b.Handle || (a.HasV4 && !b.HasV4) || (a.HasV6 && !b.HasV6)
}
func linkChanged(a, b PhysicalNet) bool { return lostCapability(a, b) || lostCapability(b, a) }

// An interface zone cannot be rebound to an arbitrary Android network.
// Reject it before resolving or probing, even when dual stack is enabled.
func scopedProxyHost(host string) bool {
	return strings.Contains(host, ":") && strings.Contains(host, "%")
}
func proxyRestricted(host string, only4 bool) bool {
	return scopedProxyHost(host) || (only4 && isIPv6Literal(host))
}
func isIPv6Literal(host string) bool {
	raw, _, _ := strings.Cut(strings.Trim(strings.TrimSpace(host), "[]"), "%")
	ip := net.ParseIP(raw)
	return ip != nil && ip.To4() == nil
}
func proxyReachable(host string, p PhysicalNet) bool {
	if scopedProxyHost(host) {
		return false
	}
	ip := net.ParseIP(strings.Trim(strings.TrimSpace(host), "[]"))
	return ip == nil || supportsFamily(p, ip.To4() == nil)
}

// Literal proxy endpoints depend only on their own transport family.
// For hostnames the selected peer can change on resolution, so invalidate
// conservatively on a capability change. A different network always rechecks.
func proxyLinkChanged(host string, old, next PhysicalNet) bool {
	if old.Handle != next.Handle || physHasAnyIP(old) != physHasAnyIP(next) {
		return true
	}
	ip := net.ParseIP(strings.Trim(strings.TrimSpace(host), "[]"))
	if ip == nil {
		return lostCapability(old, next)
	}
	return supportsFamily(old, ip.To4() == nil) != supportsFamily(next, ip.To4() == nil)
}

func invalidPath(k routeKey, host string, old, p PhysicalNet) bool {
	if k.handle != p.Handle || !physHasAnyIP(p) {
		return true
	}
	if k.node != "" {
		if net.ParseIP(strings.Trim(host, "[]")) == nil {
			return lostCapability(old, p)
		}
		return !proxyReachable(host, p)
	}
	// Virtual DNS can use a different upstream family than its local destination.
	// Discard the old DNS choice when either family disappears on this network.
	if k.virtual {
		return lostCapability(old, p)
	}
	return !supportsFamily(p, k.v6)
}
