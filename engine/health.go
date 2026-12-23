package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/http"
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
	ExitChecked   bool   `json:"exitChecked"`
}

type healthEntry struct {
	state         string
	failStreak    int
	lastFailAt    time.Time
	latencyMs     int64
	lastError     string
	lastCheckedAt int64
	exitIPv4      string
	exitIPv6      string
	exitLoc       string
	hasV4         bool
	hasV6         bool
	exitChecked   bool
	backoffSec    int
	probing       bool
	recoverCancel context.CancelFunc
}

type proxyExitInfo struct {
	exitIPv4 string
	exitIPv6 string
	exitLoc  string
	hasV4    bool
	hasV6    bool
}

func fetchCloudflareTraceViaOutbound(ctx context.Context, phys PhysicalDialer, ob Outbound, isV6 bool) (string, string, bool) {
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
	if ip == "" {
		return "", "", false
	}
	return ip, loc, true
}

func probeProxyDualStackExit(ctx context.Context, phys PhysicalDialer, ob Outbound) proxyExitInfo {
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
	mu                sync.Mutex
	entries           map[PathHealthKey]*healthEntry
	failWindow        time.Duration
	stabilizeDuration time.Duration
	backoffSteps      []int
	onBecameUnhealthy func(kind NetKind, nodeID string)
	onRecovered       func(kind NetKind, nodeID string)
}

func NewPathHealthMonitor(
	onBecameUnhealthy func(kind NetKind, nodeID string),
	onRecovered func(kind NetKind, nodeID string),
) *PathHealthMonitor {
	return &PathHealthMonitor{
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
	e := m.entries[PathHealthKey{Kind: kind, NodeID: nodeID}]
	if e == nil {
		return true
	}
	return e.state == HealthHealthy || e.state == HealthDegraded
}

func (m *PathHealthMonitor) ReportSuccess(kind NetKind, nodeID string, rttMs int64) {
	k := PathHealthKey{Kind: kind, NodeID: nodeID}
	m.mu.Lock()
	e := m.getOrCreateLocked(k)
	if e.state == HealthHealthy || e.state == HealthDegraded {
		e.state = HealthHealthy
		e.failStreak = 0
		e.lastError = ""
		if rttMs >= 0 {
			e.latencyMs = rttMs
		}
		e.lastCheckedAt = time.Now().UnixMilli()
	}
	m.mu.Unlock()
}

func (m *PathHealthMonitor) ReportProxyFailure(
	kind NetKind,
	nodeID string,
	phys PhysicalDialer,
	ob Outbound,
	errMsg string,
	physProvider func(NetKind) (PhysicalDialer, bool),
) {
	k := PathHealthKey{Kind: kind, NodeID: nodeID}
	now := time.Now()
	shouldProbe := false

	m.mu.Lock()
	e := m.getOrCreateLocked(k)
	if now.Sub(e.lastFailAt) > m.failWindow {
		e.failStreak = 0
	}
	e.failStreak++
	e.lastFailAt = now
	e.lastError = errMsg
	if e.state == HealthHealthy && e.failStreak >= 2 && !e.probing {
		e.state = HealthDegraded
		e.probing = true
		shouldProbe = true
	}
	m.mu.Unlock()

	if shouldProbe {
		go m.runConfirmProbe(k, phys, ob, physProvider)
	}
}

func (m *PathHealthMonitor) runConfirmProbe(
	k PathHealthKey,
	phys PhysicalDialer,
	ob Outbound,
	physProvider func(NetKind) (PhysicalDialer, bool),
) {
	t0 := time.Now()
	err := ob.Probe(context.Background(), phys)
	rtt := time.Since(t0).Milliseconds()
	nowMs := time.Now().UnixMilli()

	becameUnhealthy := false
	m.mu.Lock()
	e := m.getOrCreateLocked(k)
	e.probing = false
	e.lastCheckedAt = nowMs
	if err == nil {
		e.state = HealthHealthy
		e.failStreak = 0
		e.latencyMs = rtt
		e.lastError = ""
		e.backoffSec = 0
	} else {
		e.state = HealthUnhealthy
		e.lastError = err.Error()
		e.backoffSec = 0
		becameUnhealthy = true
		if e.recoverCancel == nil {
			ctx, cancel := context.WithCancel(context.Background())
			e.recoverCancel = cancel
			go m.recoveryLoop(ctx, k, ob, physProvider)
		}
	}
	m.mu.Unlock()

	if becameUnhealthy && m.onBecameUnhealthy != nil {
		logWarn("Proxy path UNHEALTHY: " + k.PathKey() + " err=" + err.Error())
		m.onBecameUnhealthy(k.Kind, k.NodeID)
	}
}

func (m *PathHealthMonitor) recoveryLoop(
	ctx context.Context,
	k PathHealthKey,
	ob Outbound,
	physProvider func(NetKind) (PhysicalDialer, bool),
) {
	step := 0
	for {
		waitSec := m.backoffSteps[step]
		if step < len(m.backoffSteps)-1 {
			step++
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(time.Duration(waitSec) * time.Second):
		}

		phys, ok := physProvider(k.Kind)
		if !ok || phys.NetHandle() == 0 {
			continue
		}

		t0 := time.Now()
		if err := ob.Probe(ctx, phys); err != nil {
			m.mu.Lock()
			if e := m.entries[k]; e != nil {
				e.lastError = err.Error()
				e.lastCheckedAt = time.Now().UnixMilli()
			}
			m.mu.Unlock()
			continue
		}

		// First probe succeeded -> enter RECOVERING and wait stabilizeDuration before confirming.
		m.mu.Lock()
		if e := m.entries[k]; e != nil {
			e.state = HealthRecovering
			e.latencyMs = time.Since(t0).Milliseconds()
			e.lastError = ""
			e.lastCheckedAt = time.Now().UnixMilli()
		}
		m.mu.Unlock()

		select {
		case <-ctx.Done():
			return
		case <-time.After(m.stabilizeDuration):
		}

		phys2, ok2 := physProvider(k.Kind)
		if !ok2 || phys2.NetHandle() == 0 {
			m.mu.Lock()
			if e := m.entries[k]; e != nil {
				e.state = HealthUnhealthy
			}
			m.mu.Unlock()
			continue
		}

		t1 := time.Now()
		if err2 := ob.Probe(ctx, phys2); err2 != nil {
			m.mu.Lock()
			if e := m.entries[k]; e != nil {
				e.state = HealthUnhealthy
				e.lastError = err2.Error()
				e.lastCheckedAt = time.Now().UnixMilli()
			}
			m.mu.Unlock()
			continue
		}

		// Confirmed healthy!
		m.mu.Lock()
		if e := m.entries[k]; e != nil {
			e.state = HealthHealthy
			e.failStreak = 0
			e.latencyMs = time.Since(t1).Milliseconds()
			e.lastError = ""
			e.lastCheckedAt = time.Now().UnixMilli()
			e.recoverCancel = nil
		}
		m.mu.Unlock()

		logInfo("Proxy path RECOVERED (stabilized): " + k.PathKey())
		if m.onRecovered != nil {
			m.onRecovered(k.Kind, k.NodeID)
		}
		return
	}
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
	k := PathHealthKey{Kind: kind, NodeID: nodeID}
	t0 := time.Now()
	err := ob.Probe(context.Background(), phys)
	rtt := time.Since(t0).Milliseconds()
	nowMs := time.Now().UnixMilli()

	becameUnhealthy := false
	becameHealthy := false

	m.mu.Lock()
	e := m.getOrCreateLocked(k)
	prevState := e.state
	e.lastCheckedAt = nowMs
	if err == nil {
		e.state = HealthHealthy
		e.failStreak = 0
		e.latencyMs = rtt
		e.lastError = ""
		if e.recoverCancel != nil {
			e.recoverCancel()
			e.recoverCancel = nil
		}
		if prevState != HealthHealthy {
			becameHealthy = true
		}
	} else {
		e.state = HealthUnhealthy
		e.lastError = err.Error()
		e.hasV4 = false
		e.hasV6 = false
		e.exitChecked = false
		if prevState != HealthUnhealthy {
			becameUnhealthy = true
		}
		if startRecoveryOnFail && e.recoverCancel == nil {
			ctx, cancel := context.WithCancel(context.Background())
			e.recoverCancel = cancel
			go m.recoveryLoop(ctx, k, ob, physProvider)
		}
	}
	m.mu.Unlock()

	// For active/bound nodes that pass probe, also inspect true IPv4/IPv6 exit reachability & exit IP.
	if err == nil && startRecoveryOnFail {
		ex := probeProxyDualStackExit(context.Background(), phys, ob)
		if ex.hasV4 || ex.hasV6 {
			m.mu.Lock()
			if e2 := m.entries[k]; e2 != nil {
				e2.exitIPv4 = ex.exitIPv4
				e2.exitIPv6 = ex.exitIPv6
				e2.exitLoc = ex.exitLoc
				e2.hasV4 = ex.hasV4
				e2.hasV6 = ex.hasV6
				e2.exitChecked = true
			}
			m.mu.Unlock()
		}
	}

	if startRecoveryOnFail && becameUnhealthy && m.onBecameUnhealthy != nil {
		m.onBecameUnhealthy(k.Kind, k.NodeID)
	}
	if startRecoveryOnFail && becameHealthy && m.onRecovered != nil {
		m.onRecovered(k.Kind, k.NodeID)
	}
}

func (m *PathHealthMonitor) Prune(activeNodeIDs map[string]bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for k, e := range m.entries {
		if !activeNodeIDs[k.NodeID] {
			if e.recoverCancel != nil {
				e.recoverCancel()
			}
			delete(m.entries, k)
		}
	}
}

func (m *PathHealthMonitor) StopAll() {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, e := range m.entries {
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
			PathKey:       k.PathKey(),
			Kind:          string(k.Kind),
			NodeID:        k.NodeID,
			Status:        e.state,
			LatencyMs:     e.latencyMs,
			LastError:     e.lastError,
			LastCheckedAt: e.lastCheckedAt,
			ExitIPv4:      e.exitIPv4,
			ExitIPv6:      e.exitIPv6,
			ExitLoc:       e.exitLoc,
			HasV4:         e.hasV4,
			HasV6:         e.hasV6,
			ExitChecked:   e.exitChecked,
		}
	}
	return out
}
