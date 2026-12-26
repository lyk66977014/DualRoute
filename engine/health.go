package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const (
	HealthHealthy    = "HEALTHY"
	HealthDegraded   = "DEGRADED"
	HealthUnhealthy  = "UNHEALTHY"
	HealthRecovering = "RECOVERING"
)

type PathHealthKey struct {
	Kind   NetKind
	NodeID string
}

func (k PathHealthKey) PathKey() string {
	return string(k.Kind) + ":node:" + k.NodeID
}

type ProxyHealthSnapshot struct {
	PathKey       string `json:"pathKey"`
	Kind          string `json:"kind"`
	NodeID        string `json:"nodeId"`
	Status        string `json:"status"`
	LatencyMs     int64  `json:"latencyMs"`
	LastError     string `json:"lastError"`
	LastCheckedAt int64  `json:"lastCheckedAt"`
	ExitIPv4      string `json:"exitIpv4,omitempty"`
	ExitIPv6      string `json:"exitIpv6,omitempty"`
	ExitLoc       string `json:"exitLoc,omitempty"`
	HasV4         bool   `json:"hasV4"`
	HasV6         bool   `json:"hasV6"`
	ExitState     string `json:"exitState,omitempty"`
	ExitAt        int64  `json:"exitAt,omitempty"`
	ProbeSource   string `json:"probeSource,omitempty"`
	LatencyAt     int64  `json:"latencyAt,omitempty"`
	ExitChecked   bool   `json:"exitChecked"`
}

type healthEntry struct {
	// Cleared on the first observed failure. A fresh token prevents reuse after recovery.
	dnsStamp *byte
	// This path cannot be probed until the peer's address family returns.
	familyDown                            bool
	paused                                *pendingRecovery
	catalogOnly                           bool
	failedSince, confirmedAt, lastTraffic time.Time
	confirmCancel                         context.CancelFunc
	state                                 string
	failStreak                            int
	lastResetAt                           time.Time
	resetStreak                           int
	lastFailAt                            time.Time
	latencyMs                             int64
	lastError                             string
	source                                string
	latencyAt                             int64
	lastCheckedAt                         int64
	exitIPv4                              string
	exitIPv6                              string
	exitLoc                               string
	hasV4                                 bool
	hasV6                                 bool
	exitAt                                int64
	exitChecked                           bool
	backoffSec                            int
	probing                               bool
	recoverCancel                         context.CancelFunc
}

type proxyExitInfo struct {
	exitIPv4 string
	exitIPv6 string
	exitLoc  string
	hasV4    bool
	hasV6    bool
}

func fetchCloudflareTraceViaOutbound(ctx context.Context, phys PhysicalDialer, ob Outbound, isV6 bool) (resultIP string, resultLoc string, resultOK bool) {
	ctx = diagPurpose(ctx, "exit_probe", ob)
	defer func() { diagExit(ctx, phys, ob, resultIP, isV6) }()
	ipStr := "1.1.1.1"
	hostHdr := "1.1.1.1"
	timeout := 5000 * time.Millisecond
	if isV6 {
		ipStr = "2606:4700:4700::1111"
		hostHdr = "[2606:4700:4700::1111]"
		timeout = 4500 * time.Millisecond
	}
	tctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()

	// Use HTTPS (port 443) because Cloudflare 301-redirects HTTP http://1.1.1.1/cdn-cgi/trace -> HTTPS.
	conn, err := ob.DialTCP(tctx, phys, TargetAddr{
		IP:   net.ParseIP(ipStr),
		Port: 443,
		IsV6: isV6,
	})
	if err != nil {
		return "", "", false
	}
	defer conn.Close()
	stopClose := context.AfterFunc(tctx, func() { _ = conn.Close() })
	defer stopClose()
	if dl, ok := tctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	}

	tlsConn := tls.Client(conn, &tls.Config{
		ServerName: ipStr,
		MinVersion: tls.VersionTLS12,
	})
	if err := tlsConn.HandshakeContext(tctx); err != nil {
		return "", "", false
	}

	req := "GET /cdn-cgi/trace HTTP/1.1\r\nHost: " + hostHdr + "\r\nConnection: close\r\nUser-Agent: DualRoute/0.7\r\n\r\n"
	if _, err := tlsConn.Write([]byte(req)); err != nil {
		return "", "", false
	}
	resp, err := http.ReadResponse(bufio.NewReader(tlsConn), nil)
	if err != nil {
		return "", "", false
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", "", false
	}
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 4096))
	var ip, loc string
	for _, line := range strings.Split(string(raw), "\n") {
		line = strings.TrimSpace(line)
		if strings.HasPrefix(line, "ip=") {
			ip = strings.TrimSpace(strings.TrimPrefix(line, "ip="))
		} else if strings.HasPrefix(line, "loc=") {
			loc = strings.TrimSpace(strings.TrimPrefix(line, "loc="))
		}
	}
	if parsed := net.ParseIP(ip); parsed == nil || (parsed.To4() == nil) != isV6 {
		return "", "", false
	}
	return ip, loc, true
}

func ipv6ProbeAddress(raw string) bool {
	u, err := url.Parse(raw)
	return err == nil && strings.Contains(u.Hostname(), ":")
}

func probeProxyExit(ctx context.Context, phys PhysicalDialer, ob Outbound, ipv4Only bool) proxyExitInfo {
	if ipv4Only {
		ip, loc, ok := fetchCloudflareTraceViaOutbound(ctx, phys, ob, false)
		return proxyExitInfo{exitIPv4: ip, exitLoc: loc, hasV4: ok}
	}
	var res proxyExitInfo
	var loc4, loc6 string
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		ip, loc, ok := fetchCloudflareTraceViaOutbound(ctx, phys, ob, false)
		if ok {
			res.exitIPv4 = ip
			res.hasV4 = true
			loc4 = loc
		}
	}()
	go func() {
		defer wg.Done()
		ip, loc, ok := fetchCloudflareTraceViaOutbound(ctx, phys, ob, true)
		if ok {
			res.exitIPv6 = ip
			res.hasV6 = true
			loc6 = loc
		}
	}()
	wg.Wait()
	if loc4 != "" {
		res.exitLoc = loc4
	} else {
		res.exitLoc = loc6
	}
	return res
}

type PathHealthMonitor struct {
	measurementOnly     bool
	proxyIPv4Only       bool
	probeAddressBlocked bool
	notify              func(PathHealthKey, *healthEntry, bool)
	pending             map[PathHealthKey]*scheduledRecovery
	timer               *time.Timer
	wakeup              time.Time
	busy                int
	groups              map[PathHealthKey][]*groupDemand
	recoverySlots       chan struct{}
	mu                  sync.Mutex
	entries             map[PathHealthKey]*healthEntry
	fallbackWait        time.Duration
	failWindow          time.Duration
	stabilizeDuration   time.Duration
	backoffSteps        []int
	onBecameUnhealthy   func(kind NetKind, nodeID string)
	onRecovered         func(kind NetKind, nodeID string)
}

func NewPathHealthMonitor(
	onBecameUnhealthy func(kind NetKind, nodeID string),
	onRecovered func(kind NetKind, nodeID string),
) *PathHealthMonitor {
	return &PathHealthMonitor{
		recoverySlots:     make(chan struct{}, maxProxyProbeConcurrency),
		entries:           make(map[PathHealthKey]*healthEntry),
		failWindow:        8 * time.Second,
		stabilizeDuration: 3 * time.Second,
		backoffSteps:      []int{5, 10, 20, 30},
		onBecameUnhealthy: onBecameUnhealthy,
		onRecovered:       onRecovered,
	}
}

func (m *PathHealthMonitor) getOrCreateLocked(k PathHealthKey) *healthEntry {
	e := m.entries[k]
	if e == nil {
		e = &healthEntry{state: HealthHealthy}
		m.entries[k] = e
	}
	return e
}

// IsHealthy returns true unless the (kind, nodeID) path has been confirmed UNHEALTHY.
// DEGRADED stays routable briefly during confirmation probe; RECOVERING waits for 3s stabilization.
func (m *PathHealthMonitor) IsHealthy(kind NetKind, nodeID string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.isHealthyLocked(kind, nodeID)
}
func (m *PathHealthMonitor) isHealthyLocked(kind NetKind, nodeID string) bool {
	e := m.entries[PathHealthKey{Kind: kind, NodeID: nodeID}]
	if e == nil {
		return true
	}
	return e.state == HealthHealthy || e.state == HealthDegraded
}

func (m *PathHealthMonitor) ReportProxyFailure(
	kind NetKind,
	nodeID string,
	phys PhysicalDialer,
	ob Outbound,
	errMsg string,
	physProvider func(NetKind) (PhysicalDialer, bool),
) {
	m.failure(PathHealthKey{kind, nodeID}, nil, phys, ob, errMsg, physProvider)
}

func (m *PathHealthMonitor) failure(k PathHealthKey, expected *healthEntry, phys PhysicalDialer, ob Outbound, errMsg string, physProvider func(NetKind) (PhysicalDialer, bool)) {
	now := time.Now()
	var ctx context.Context
	shouldProbe := false

	m.mu.Lock()
	if expected != nil && m.entries[k] != expected {
		m.mu.Unlock()
		return
	}
	e := m.getOrCreateLocked(k)
	if m.probeAddressBlocked {
		// Legacy settings may specify a forbidden probe. Preserve the observed
		// failure without authorizing a different probe or a roaming fallback.
		e.lastError = "probe_ipv6_disabled"
		e.dnsStamp = nil
		m.mu.Unlock()
		return
	}
	if e.state != HealthHealthy || e.probing {
		m.mu.Unlock()
		return
	}
	// A normal first reply on a second stream must not erase an earlier abrupt reset.
	streak, last := &e.failStreak, &e.lastFailAt
	if errMsg == "stream_reset" {
		streak, last = &e.resetStreak, &e.lastResetAt
	}
	if now.Sub(*last) > m.failWindow {
		*streak = 0
	}
	(*streak)++
	*last = now
	e.dnsStamp = nil
	e.lastError = errMsg
	if *streak >= 2 {
		e.resetStreak = 0
		e.state = HealthDegraded
		e.probing = true
		ctx, e.confirmCancel = context.WithCancel(context.Background())
		shouldProbe = true
	}
	m.mu.Unlock()

	if shouldProbe {
		go m.runConfirmProbe(ctx, k, phys, ob, physProvider, e)
	}
}

func (m *PathHealthMonitor) runConfirmProbe(ctx context.Context,
	k PathHealthKey,
	phys PhysicalDialer,
	ob Outbound,
	physProvider func(NetKind) (PhysicalDialer, bool),
	expected *healthEntry,
) {
	t0 := time.Now()
	err := ob.Probe(diagPurpose(ctx, "health_confirm", ob), phys)
	rtt := time.Since(t0).Milliseconds()
	nowMs := time.Now().UnixMilli()

	becameUnhealthy := false
	m.mu.Lock()
	e := m.entries[k]
	if e != expected || ctx.Err() != nil {
		m.mu.Unlock()
		return
	}
	e.confirmCancel()
	e.confirmCancel = nil
	e.probing = false
	e.lastCheckedAt = nowMs
	if err == nil || e.lastTraffic.After(t0) {
		e.state = HealthHealthy
		e.failStreak = 0
		if err == nil {
			e.latencyMs = rtt
			e.latencyAt = nowMs
			e.source = "confirm"
		}
		e.lastError = ""
		e.backoffSec = 0
	} else {
		e.failedSince = time.Now()
		e.confirmedAt = e.failedSince
		e.dnsStamp = nil
		e.state = HealthUnhealthy
		e.lastError = err.Error()
		e.backoffSec = 0
		becameUnhealthy = true
		m.queueRecoveryLocked(k, e, ob, physProvider)
	}
	m.mu.Unlock()

	if becameUnhealthy {
		m.changed(k, e, false)
	}
}

func (m *PathHealthMonitor) changed(k PathHealthKey, e *healthEntry, healthy bool) {
	if sess := activeDiag(); sess != nil {
		phase := "unhealthy"
		if healthy {
			phase = "recovered"
		}
		sess.push(diagEvent{Phase: phase, Network: k.Kind, Node: sess.token(k.NodeID)})
	}
	if m.notify != nil {
		m.notify(k, e, healthy)
		return
	}
	cb := m.onBecameUnhealthy
	if healthy {
		cb = m.onRecovered
	}
	if cb != nil {
		cb(k.Kind, k.NodeID)
	}
}

func (m *PathHealthMonitor) recoveryProbe(ctx context.Context, ob Outbound, phys PhysicalDialer) error {
	m.mu.Lock()
	blocked := m.probeAddressBlocked
	m.mu.Unlock()
	if blocked {
		return context.Canceled
	}
	select {
	case <-ctx.Done():
		return ctx.Err()
	case m.recoverySlots <- struct{}{}:
	}
	defer func() { <-m.recoverySlots }()
	if ctx.Err() != nil {
		return ctx.Err()
	}
	return ob.Probe(diagPurpose(ctx, "health_recovery", ob), phys)
}

func (m *PathHealthMonitor) recoveryAttempt(ctx context.Context, k PathHealthKey, ob Outbound,
	physProvider func(NetKind) (PhysicalDialer, bool), expected *healthEntry) bool {
	m.mu.Lock()
	if ctx.Err() != nil || m.entries[k] != expected {
		m.mu.Unlock()
		return false
	}
	if e := m.entries[k]; e != nil && !m.needsRecoveryLocked(k) {
		e.recoverCancel = nil
		e.paused = &pendingRecovery{ob, physProvider}
		m.mu.Unlock()
		return false
	}
	m.mu.Unlock()
	phys, ok := physProvider(k.Kind)
	if !ok || phys.NetHandle() == 0 {
		return true
	}

	t0 := time.Now()
	if err := m.recoveryProbe(ctx, ob, phys); err != nil {
		m.mu.Lock()
		if ctx.Err() != nil || m.entries[k] != expected {
			m.mu.Unlock()
			return false
		}
		if e := m.entries[k]; e != nil {
			e.confirmedAt = time.Now()
			e.lastError = err.Error()
			e.lastCheckedAt = time.Now().UnixMilli()
		}
		m.mu.Unlock()
		return true
	}

	// First probe succeeded -> enter RECOVERING and wait stabilizeDuration before confirming.
	m.mu.Lock()
	if ctx.Err() != nil || m.entries[k] != expected {
		m.mu.Unlock()
		return false
	}
	if e := m.entries[k]; e != nil {
		e.dnsStamp = nil
		e.state = HealthRecovering
		e.latencyMs = time.Since(t0).Milliseconds()
		e.source = "recovery"
		e.latencyAt = time.Now().UnixMilli()
		e.lastError = ""
		e.lastCheckedAt = time.Now().UnixMilli()
	}
	m.mu.Unlock()

	select {
	case <-ctx.Done():
		return false
	case <-time.After(m.stabilizeDuration):
	}

	phys2, ok2 := physProvider(k.Kind)
	if !ok2 || phys2.NetHandle() != phys.NetHandle() || phys2.NetHandle() == 0 {
		m.mu.Lock()
		if ctx.Err() != nil || m.entries[k] != expected {
			m.mu.Unlock()
			return false
		}
		if e := m.entries[k]; e != nil {
			e.dnsStamp = nil
			e.state = HealthUnhealthy
		}
		m.mu.Unlock()
		return true
	}

	t1 := time.Now()
	if err2 := m.recoveryProbe(ctx, ob, phys2); err2 != nil {
		m.mu.Lock()
		if ctx.Err() != nil || m.entries[k] != expected {
			m.mu.Unlock()
			return false
		}
		if e := m.entries[k]; e != nil {
			e.dnsStamp = nil
			e.state = HealthUnhealthy
			e.confirmedAt = time.Now()
			e.lastError = err2.Error()
			e.lastCheckedAt = time.Now().UnixMilli()
		}
		m.mu.Unlock()
		return true
	}

	// Confirmed healthy!
	m.mu.Lock()
	if ctx.Err() != nil || m.entries[k] != expected {
		m.mu.Unlock()
		return false
	}
	if e := m.entries[k]; e != nil {
		e.failedSince = time.Time{}
		e.state = HealthHealthy
		e.failStreak = 0
		e.latencyMs = time.Since(t1).Milliseconds()
		e.source = "recovery"
		e.latencyAt = time.Now().UnixMilli()
		e.lastError = ""
		e.lastCheckedAt = time.Now().UnixMilli()
		e.recoverCancel = nil
	}
	m.mu.Unlock()

	logInfo("Proxy path RECOVERED (stabilized): " + string(k.Kind))
	m.changed(k, expected, true)
	return false
}

// ProbeNow executes an immediate user-triggered health check for a bound (kind, nodeID),
// starting the background recovery loop if the probe fails.
func (m *PathHealthMonitor) ProbeNow(
	kind NetKind,
	nodeID string,
	phys PhysicalDialer,
	ob Outbound,
	physProvider func(NetKind) (PhysicalDialer, bool),
) {
	m.ProbeNode(kind, nodeID, phys, ob, physProvider, true)
}

// ProbeNode executes an immediate health check for (kind, nodeID).
// When startRecoveryOnFail is false (e.g., unbound subscription nodes), failures are recorded
// for UI display without spawning long-lived background recovery timers.
func (m *PathHealthMonitor) ProbeNode(
	kind NetKind,
	nodeID string,
	phys PhysicalDialer,
	ob Outbound,
	physProvider func(NetKind) (PhysicalDialer, bool),
	startRecoveryOnFail bool,
) {
	m.probeContext(context.Background(), kind, nodeID, phys, ob, physProvider, startRecoveryOnFail, true)
}

func (m *PathHealthMonitor) probeContext(ctx context.Context, kind NetKind, nodeID string, phys PhysicalDialer, ob Outbound, physProvider func(NetKind) (PhysicalDialer, bool), startRecoveryOnFail, immediate bool) {
	k := PathHealthKey{Kind: kind, NodeID: nodeID}
	m.mu.Lock()
	if ctx.Err() != nil {
		m.mu.Unlock()
		return
	}
	ipv4Only := m.proxyIPv4Only
	raw, _ := ctx.Value(scopedProbeURL{}).(string)
	if m.probeAddressBlocked || (ipv4Only && ipv6ProbeAddress(raw)) {
		m.mu.Unlock()
		return
	}
	expected := m.getOrCreateLocked(k)
	if expected.familyDown || expected.probing || (expected.recoverCancel != nil && !immediate) {
		m.mu.Unlock()
		return
	}
	expected.catalogOnly = !startRecoveryOnFail
	reconfirm := expected.recoverCancel != nil || expected.paused != nil
	expected.paused = nil
	if expected.recoverCancel != nil {
		expected.recoverCancel()
		expected.recoverCancel = nil
	}
	expected.probing = true
	m.mu.Unlock()
	t0 := time.Now()
	err := ob.Probe(diagPurpose(ctx, "node_probe", ob), phys)
	if err == nil && reconfirm {
		select {
		case <-ctx.Done():
			err = ctx.Err()
		case <-time.After(m.stabilizeDuration):
			if current, ok := physProvider(kind); ok && current.NetHandle() == phys.NetHandle() {
				t0 = time.Now()
				err = ob.Probe(diagPurpose(ctx, "node_probe", ob), current)
			} else {
				err = context.Canceled
			}
		}
	}
	rtt := time.Since(t0).Milliseconds()
	nowMs := time.Now().UnixMilli()
	becameUnhealthy := false
	becameHealthy := false

	m.mu.Lock()
	if m.entries[k] != expected {
		m.mu.Unlock()
		return
	}
	expected.probing = false
	if ctx.Err() != nil && reconfirm && startRecoveryOnFail {
		m.queueRecoveryLocked(k, expected, ob, physProvider)
	}
	if ctx.Err() != nil || (!reconfirm && err != nil && expected.lastTraffic.After(t0)) {
		m.mu.Unlock()
		return
	}
	e := expected
	prevState := e.state
	e.lastCheckedAt = nowMs
	if err == nil {
		e.state = HealthHealthy
		e.failStreak = 0
		e.latencyMs = rtt
		e.latencyAt = nowMs
		e.source = "group"
		if immediate || m.measurementOnly {
			e.source = "manual"
		}
		e.lastError = ""
		if e.recoverCancel != nil {
			e.recoverCancel()
			e.recoverCancel = nil
		}
		if prevState != HealthHealthy {
			becameHealthy = true
		}
	} else {
		e.dnsStamp = nil
		e.state = HealthUnhealthy
		if !reconfirm {
			e.failedSince = time.Now()
		}
		e.confirmedAt = time.Now()
		e.lastError = err.Error()
		e.hasV4 = false
		e.hasV6 = false
		e.exitChecked = false
		if prevState != HealthUnhealthy {
			becameUnhealthy = true
		}
		if startRecoveryOnFail && !m.measurementOnly {
			m.queueRecoveryLocked(k, e, ob, physProvider)
		}
	}
	m.mu.Unlock()

	// For active/bound nodes that pass probe, also inspect true IPv4/IPv6 exit reachability & exit IP.
	if err == nil && startRecoveryOnFail && immediate && ob != defaultDirectOutbound {
		ex := probeProxyExit(ctx, phys, ob, ipv4Only)
		{
			m.mu.Lock()
			if e2 := m.entries[k]; e2 == e && ctx.Err() == nil {
				e2.exitIPv4 = ex.exitIPv4
				e2.exitIPv6 = ex.exitIPv6
				e2.exitLoc = ex.exitLoc
				e2.hasV4 = ex.hasV4
				e2.hasV6 = ex.hasV6
				e2.exitChecked = ex.hasV4 || ex.hasV6
				e2.exitAt = time.Now().UnixMilli()
			}
			m.mu.Unlock()
		}
	}

	if ctx.Err() != nil {
		return
	}
	if startRecoveryOnFail && (becameUnhealthy || becameHealthy) {
		m.changed(k, e, becameHealthy)
	}
}

func (m *PathHealthMonitor) Prune(activeNodeIDs map[string]bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for k, e := range m.entries {
		if !activeNodeIDs[k.NodeID] {
			if e.confirmCancel != nil {
				e.confirmCancel()
			}
			if e.recoverCancel != nil {
				e.recoverCancel()
			}
			delete(m.entries, k)
		}
	}
}

func (m *PathHealthMonitor) StopAll() {
	m.mu.Lock()
	m.groups = nil
	m.pending = nil
	m.armLocked(time.Time{})
	defer m.mu.Unlock()
	for _, e := range m.entries {
		if e.confirmCancel != nil {
			e.confirmCancel()
		}
		if e.recoverCancel != nil {
			e.recoverCancel()
			e.recoverCancel = nil
		}
	}
	m.entries = make(map[PathHealthKey]*healthEntry)
}

func (m *PathHealthMonitor) Snapshots() map[string]ProxyHealthSnapshot {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make(map[string]ProxyHealthSnapshot, len(m.entries))
	for k, e := range m.entries {
		out[k.PathKey()] = ProxyHealthSnapshot{
			PathKey:   k.PathKey(),
			Kind:      string(k.Kind),
			NodeID:    k.NodeID,
			Status:    e.state,
			LatencyMs: e.latencyMs, ProbeSource: e.source, LatencyAt: e.latencyAt,
			LastError:     e.lastError,
			LastCheckedAt: e.lastCheckedAt,
			ExitIPv4:      e.exitIPv4,
			ExitIPv6:      e.exitIPv6,
			ExitLoc:       e.exitLoc,
			HasV4:         e.hasV4,
			HasV6:         e.hasV6,
			ExitChecked:   e.exitChecked, ExitAt: e.exitAt,
		}
	}
	return out
}
