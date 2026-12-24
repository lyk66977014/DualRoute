package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func dualReadyNetworks() NetworkState {
	return NetworkState{
		Wifi: PhysicalNet{
			Handle: 1001,
			HasV4:  true,
			HasV6:  true,
			Dns:    []string{"223.5.5.5", "2400:3200::1"},
		},
		Cellular: PhysicalNet{
			Handle: 2002,
			HasV4:  true,
			HasV6:  true,
			Dns:    []string{"1.1.1.1", "2606:4700:4700::1111"},
		},
	}
}

func TestPreferredNetworkFailureAndProxyFailureUseDifferentFallbacks(t *testing.T) {
	const uid = 10001
	for _, tc := range []struct {
		name              string
		policy            int
		preferred, backup NetKind
	}{
		{"wifi_only", PolicyWifiOnly, KindWifi, KindCellular},
		{"cellular_only", PolicyCellularOnly, KindCellular, KindWifi},
		{"wifi_first", PolicyWifiFirst, KindWifi, KindCellular},
		{"cellular_first", PolicyCellularFirst, KindCellular, KindWifi},
	} {
		t.Run(tc.name, func(t *testing.T) {
			r := NewRouter()
			nets := dualReadyNetworks()
			nets.Other = PhysicalNet{Handle: 3003, HasV4: true}
			r.UpdateNetworks(nets)
			blockProxyFallback := false
			allowProxyFallback := true
			ref := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a", "b"}}
			direct := OutboundRef{Type: OutboundTypeDirect}
			rule := AppPolicyRule{Policy: tc.policy, WifiOutbound: direct, CellularOutbound: direct}
			setSlot := func(kind NetKind, value OutboundRef) {
				if kind == KindWifi {
					rule.WifiOutbound = value
				} else {
					rule.CellularOutbound = value
				}
			}
			setSlot(tc.preferred, ref)
			env := PoliciesEnvelope{
				ProxyFeatureEnabled: true,
				ProxyNodes: []ProxyNodeConfig{
					{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: 1080},
					{ID: "b", Protocol: "socks5", Host: "127.0.0.1", Port: 1081},
				},
			}
			apply := func() {
				env.Rules = map[string]AppPolicyRule{"10001": rule}
				raw, err := json.Marshal(env)
				if err != nil {
					t.Fatal(err)
				}
				r.UpdatePoliciesJSON(string(raw))
			}
			rule.FallbackOnProxyFailure = &allowProxyFallback
			apply()
			markDown := func(kind NetKind, id string) {
				r.health.mu.Lock()
				r.health.getOrCreateLocked(PathHealthKey{Kind: kind, NodeID: id}).state = HealthUnhealthy
				r.health.mu.Unlock()
			}
			markDown(tc.preferred, "a")
			_, selected := r.Decide(uid, false)
			if !selected.Allow || selected.Kind != tc.preferred || selected.NodeID != "b" {
				t.Fatalf("a healthy same-network candidate must win: %+v", selected)
			}
			markDown(tc.preferred, "b")
			priority := tc.policy == PolicyWifiFirst || tc.policy == PolicyCellularFirst
			_, selected = r.Decide(uid, false)
			if selected.Allow != priority || (priority && selected.Kind != tc.backup) {
				t.Fatalf("unexpected behavior with the preferred proxy down: %+v", selected)
			}
			rule.FallbackOnProxyFailure = &blockProxyFallback
			apply()
			if _, selected = r.Decide(uid, false); selected.Allow {
				t.Fatalf("proxy failure with fallback disabled must block: %+v", selected)
			}
			if tc.preferred == KindWifi {
				nets.Wifi = PhysicalNet{}
			} else {
				nets.Cellular = PhysicalNet{}
			}
			r.UpdateNetworks(nets)
			_, selected = r.Decide(uid, false)
			if selected.Allow != priority || (priority && selected.Kind != tc.backup) {
				t.Fatalf("physical failure must follow the base policy: %+v", selected)
			}
			setSlot(tc.backup, ref)
			apply()
			markDown(tc.backup, "a")
			markDown(tc.backup, "b")
			if _, selected = r.Decide(uid, false); selected.Allow {
				t.Fatalf("backup proxy failure must not escape through Other: %+v", selected)
			}
		})
	}
}

func TestRecoveryResetRequiresSettingAndUsablePreferredEgress(t *testing.T) {
	const uid = 10001
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	apply := func(enabled bool) {
		t.Helper()
		raw, err := json.Marshal(PoliciesEnvelope{
			ResetFallbackOnRecovery: &enabled,
			ProxyFeatureEnabled:     true,
			ProxyNodes:              []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: 1080}},
			Rules: map[string]AppPolicyRule{"10001": {
				Policy: PolicyWifiFirst, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a"}},
			}},
		})
		if err != nil {
			t.Fatal(err)
		}
		r.UpdatePoliciesJSON(string(raw))
	}
	apply(false)
	old := &mockCloser{}
	r.TrackConn(uid, RouteDecision{Kind: KindCellular, RuleGen: r.uidRuleGens[uid]}, PolicyWifiFirst, old)
	if r.ResetConnectionsForNodeRecovery(KindWifi, "a") != 0 ||
		r.ResetFallbackForRecoveredKind(KindWifi) != 0 || old.closed {
		t.Fatal("global setting must preserve fallback connections")
	}
	apply(true)
	r.health.mu.Lock()
	r.health.getOrCreateLocked(PathHealthKey{Kind: KindWifi, NodeID: "a"}).state = HealthUnhealthy
	r.health.mu.Unlock()
	if r.ResetFallbackForRecoveredKind(KindWifi) != 0 || old.closed {
		t.Fatal("physical recovery must preserve fallback while its preferred proxy is unhealthy")
	}
	r.health.mu.Lock()
	r.health.getOrCreateLocked(PathHealthKey{Kind: KindWifi, NodeID: "a"}).state = HealthHealthy
	r.health.mu.Unlock()
	if r.ResetConnectionsForNodeRecovery(KindWifi, "a") != 1 || !old.closed {
		t.Fatal("a usable preferred proxy must trigger reset when enabled")
	}
}

// P1 #1 acceptance: empty PROXY candidate list (last node deleted, empty subscription group, or
// restored rule before nodes imported) must NEVER silently downgrade to DIRECT on the same NIC.
func TestP1_EmptyProxySlot_NeverSilentlyDowngradesToDirect(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	r.UpdatePoliciesJSON(`{
		"lanBypass": true,
		"proxyFeatureEnabled": true,
		"proxyDns": ["1.1.1.1"],
		"proxyNodes": [],
		"rules": {
			"10001": {
				"policy": 1,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10002": {
				"policy": 2,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10003": {
				"policy": 3,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": false
			},
			"10004": {
				"policy": 4,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": false
			},
			"10005": {
				"policy": 3,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10006": {
				"policy": 4,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10007": {
				"policy": 3,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10008": {
				"policy": 1,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10009": {
				"policy": 2,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			}
		}
	}`)

	dst := net.ParseIP("1.1.1.1")

	// 1) WIFI_ONLY + empty PROXY -> MUST BLOCK
	_, d1 := r.DecideForFlow(10001, dst, 443, false)
	if d1.Allow || d1.Reason != "wifi_proxy_unavailable" {
		t.Fatalf("WIFI_ONLY empty PROXY must block with wifi_proxy_unavailable, got %+v", d1)
	}

	// 2) CELLULAR_ONLY + empty PROXY -> MUST BLOCK
	_, d2 := r.DecideForFlow(10002, dst, 443, false)
	if d2.Allow || d2.Reason != "cellular_proxy_unavailable" {
		t.Fatalf("CELLULAR_ONLY empty PROXY must block with cellular_proxy_unavailable, got %+v", d2)
	}

	// 3) WIFI_FIRST + empty PROXY + fallbackOnProxyFailure=false -> MUST BLOCK
	_, d3 := r.DecideForFlow(10003, dst, 443, false)
	if d3.Allow || d3.Reason != "wifi_proxy_failed_no_fallback" {
		t.Fatalf("WIFI_FIRST empty PROXY no-fallback must block, got %+v", d3)
	}

	// 4) CELLULAR_FIRST + empty PROXY + fallbackOnProxyFailure=false -> MUST BLOCK
	_, d4 := r.DecideForFlow(10004, dst, 443, false)
	if d4.Allow || d4.Reason != "cell_proxy_failed_no_fallback" {
		t.Fatalf("CELLULAR_FIRST empty PROXY no-fallback must block, got %+v", d4)
	}

	// 5) WIFI_FIRST + empty PROXY + fallbackOnProxyFailure=true + Cellular DIRECT -> ONLY fallback to Cellular DIRECT
	_, d5 := r.DecideForFlow(10005, dst, 443, false)
	if !d5.Allow || d5.Kind != KindCellular || d5.OutboundID != OutboundIDDirect || d5.Reason != "wifi_first_proxy_fallback_cell" {
		t.Fatalf("WIFI_FIRST empty PROXY with fallback must use Cellular DIRECT, got %+v", d5)
	}

	// 6) CELLULAR_FIRST + empty PROXY + fallbackOnProxyFailure=true + Wi-Fi DIRECT -> ONLY fallback to Wi-Fi DIRECT
	_, d6 := r.DecideForFlow(10006, dst, 443, false)
	if !d6.Allow || d6.Kind != KindWifi || d6.OutboundID != OutboundIDDirect || d6.Reason != "cell_first_proxy_fallback_wifi" {
		t.Fatalf("CELLULAR_FIRST empty PROXY with fallback must use Wi-Fi DIRECT, got %+v", d6)
	}

	// 7) WIFI_FIRST + empty PROXY on BOTH slots + fallbackOnProxyFailure=true -> MUST BLOCK (neither slot downgrades)
	_, d7 := r.DecideForFlow(10007, dst, 443, false)
	if d7.Allow || d7.Reason != "wifi_first_no_network" {
		t.Fatalf("WIFI_FIRST empty PROXY on both slots must fail closed, got %+v", d7)
	}

	// 8) Explicit DIRECT on Wi-Fi and Cellular still works normally
	_, d8 := r.DecideForFlow(10008, dst, 443, false)
	if !d8.Allow || d8.Kind != KindWifi || d8.OutboundID != OutboundIDDirect {
		t.Fatalf("explicit WIFI_ONLY DIRECT must work, got %+v", d8)
	}
	_, d9 := r.DecideForFlow(10009, dst, 443, false)
	if !d9.Allow || d9.Kind != KindCellular || d9.OutboundID != OutboundIDDirect {
		t.Fatalf("explicit CELLULAR_ONLY DIRECT must work, got %+v", d9)
	}
}

type spyDirectOutbound struct {
	tcpDials atomic.Int32
	udpDials atomic.Int32
}

func (s *spyDirectOutbound) ID() string        { return OutboundIDDirect }
func (s *spyDirectOutbound) Protocol() string  { return "direct" }
func (s *spyDirectOutbound) SupportsUDP() bool { return true }
func (s *spyDirectOutbound) Probe(_ context.Context, _ PhysicalDialer) error {
	return nil
}
func (s *spyDirectOutbound) Close() error { return nil }
func (s *spyDirectOutbound) DialTCP(_ context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	s.tcpDials.Add(1)
	return nil, context.DeadlineExceeded
}
func (s *spyDirectOutbound) DialUDP(_ context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	s.udpDials.Add(1)
	return nil, context.DeadlineExceeded
}

type failPhysicalDialer struct {
	dials atomic.Int32
}

func (f *failPhysicalDialer) NetKind() NetKind     { return KindWifi }
func (f *failPhysicalDialer) NetHandle() uint64    { return 1001 }
func (f *failPhysicalDialer) DnsServers() []string { return []string{"223.5.5.5"} }
func (f *failPhysicalDialer) HasV4() bool          { return true }
func (f *failPhysicalDialer) HasV6() bool          { return true }
func (f *failPhysicalDialer) DialContext(_ context.Context, _, _ string) (net.Conn, error) {
	f.dials.Add(1)
	return nil, context.DeadlineExceeded
}
func (f *failPhysicalDialer) ListenPacket(_ context.Context, _ string) (net.PacketConn, error) {
	f.dials.Add(1)
	return nil, context.DeadlineExceeded
}
func (f *failPhysicalDialer) ResolveIP(_ context.Context, _ string, _ bool) ([]net.IP, error) {
	f.dials.Add(1)
	return nil, context.DeadlineExceeded
}

// P1 #2 acceptance: deterministic concurrency regression test where UpdatePoliciesJSON runs strictly
// AFTER DecideForFlow and BEFORE outbound lookup across TCP, normal UDP, and UDP/53 proxy DNS.
// Verifies BOTH proxy deletion ("proxy_outbound_missing") and proxy replacement ("proxy_outbound_replaced")
// produce ZERO direct dials and log a diagnostic DENY event.
func TestP1_HotReloadBetweenDecideAndOutboundLookup_NeverDialsDirect(t *testing.T) {
	origDirect := defaultDirectOutbound
	spy := &spyDirectOutbound{}
	defaultDirectOutbound = spy
	defer func() { defaultDirectOutbound = origDirect }()

	cases := []struct {
		name           string
		reloadNodes    []ProxyNodeConfig
		expectedReason string
	}{
		{
			name:           "proxy_deleted_during_hot_reload",
			reloadNodes:    nil,
			expectedReason: "proxy_outbound_missing",
		},
		{
			name: "proxy_replaced_during_hot_reload",
			reloadNodes: []ProxyNodeConfig{
				{ID: "p1", Name: "P1-new", Protocol: "socks5", Host: "127.0.0.1", Port: 29999, UdpEnabled: true},
			},
			expectedReason: "proxy_outbound_replaced",
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			// Verify explicit OutboundFor semantics directly
			rCheck := NewRouter()
			if ob, ok := rCheck.OutboundFor(OutboundIDDirect); !ok || ob == nil {
				t.Fatalf("explicit direct ID must resolve")
			}
			if ob, ok := rCheck.OutboundFor(""); ok || ob != nil {
				t.Fatalf("empty ID must not resolve to direct")
			}
			if ob, ok := rCheck.OutboundFor("node:nonexistent"); ok || ob != nil {
				t.Fatalf("missing proxy ID must not resolve to direct")
			}

			for _, flowKind := range []string{"TCP", "UDP", "PROXY_DNS"} {
				t.Run(flowKind, func(t *testing.T) {
					beforeTcp := spy.tcpDials.Load()
					beforeUdp := spy.udpDials.Load()

					r := NewRouter()
					r.UpdateNetworks(dualReadyNetworks())
					initialEnv := PoliciesEnvelope{
						LanBypass:           true,
						ProxyFeatureEnabled: true,
						ProxyDns:            []string{"1.1.1.1"},
						ProxyNodes: []ProxyNodeConfig{
							{ID: "p1", Name: "P1", Protocol: "socks5", Host: "127.0.0.1", Port: 19999, UdpEnabled: true},
						},
						Rules: map[string]AppPolicyRule{
							"10050": {
								Policy:       PolicyWifiOnly,
								WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p1"}},
							},
						},
					}
					bInit, _ := json.Marshal(initialEnv)
					r.UpdatePoliciesJSON(string(bInit))

					phys := &failPhysicalDialer{}
					decided := make(chan struct{})
					reloaded := make(chan struct{})
					done := make(chan struct{})

					// Goroutine A: decide first, pause until concurrent reload finishes, then perform
					// the exact TCP / UDP / UDP-53 Proxy DNS outbound lookup & dispatch.
					go func() {
						defer close(done)
						var dstIP string
						var dstPort int
						var protoLabel string
						switch flowKind {
						case "TCP":
							dstIP, dstPort, protoLabel = "93.184.216.34", 443, "TCP"
						case "UDP":
							dstIP, dstPort, protoLabel = "93.184.216.34", 443, "UDP"
						case "PROXY_DNS":
							dstIP, dstPort, protoLabel = "198.18.0.2", 53, "DNS"
						}
						policy, dec := r.DecideForFlow(10050, net.ParseIP(dstIP), dstPort, false)
						if !dec.Allow || dec.OutboundID != "node:p1" || dec.OutboundGen == 0 {
							t.Errorf("expected allowed proxy decision for %s, got %+v", flowKind, dec)
							close(decided)
							return
						}
						close(decided)
						<-reloaded

						targetAddr := net.JoinHostPort(dstIP, "443")
						if flowKind == "PROXY_DNS" {
							targetAddr = net.JoinHostPort(dec.DnsServer, "53")
						}
						ob, ok := r.ResolveFlowOutbound(protoLabel, 10050, policy, dec, targetAddr)
						if ok && ob != nil {
							switch flowKind {
							case "TCP":
								_, _ = ob.DialTCP(context.Background(), phys, TargetAddr{IP: net.ParseIP(dstIP), Port: 443})
							case "UDP":
								_, _ = ob.DialUDP(context.Background(), phys, TargetAddr{IP: net.ParseIP(dstIP), Port: 443})
							case "PROXY_DNS":
								_, _ = exchangeDnsOverProxyTCP(context.Background(), ob, phys, dec.DnsServer, []byte{0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0})
							}
						}
					}()

					// Goroutine B: deterministic hot-reload strictly between DecideForFlow and outbound lookup.
					<-decided
					reloadEnv := initialEnv
					reloadEnv.ProxyNodes = tc.reloadNodes
					bReload, _ := json.Marshal(reloadEnv)
					r.UpdatePoliciesJSON(string(bReload))
					close(reloaded)
					<-done

					if spy.tcpDials.Load() != beforeTcp || spy.udpDials.Load() != beforeUdp || phys.dials.Load() != 0 {
						t.Fatalf("%s leaked direct dial! tcp=%d->%d udp=%d->%d phys=%d",
							flowKind, beforeTcp, spy.tcpDials.Load(), beforeUdp, spy.udpDials.Load(), phys.dials.Load())
					}

					var snap EngineStats
					if err := json.Unmarshal([]byte(r.StatsJSON()), &snap); err != nil {
						t.Fatalf("StatsJSON parse failed: %v", err)
					}
					foundDeny := false
					for _, ev := range snap.RecentEvents {
						if ev.Result == "DENY" && ev.Reason == tc.expectedReason {
							foundDeny = true
							break
						}
					}
					if !foundDeny {
						t.Fatalf("expected DENY event with reason=%s for %s, got events=%+v",
							tc.expectedReason, flowKind, snap.RecentEvents)
					}
				})
			}
		})
	}
}

func TestP1_HandoverClosesOnlySupersededStackConnectionsAndUnblocksIdleRelays(t *testing.T) {
	r := NewRouter()
	dec := RouteDecision{
		Allow:      true,
		Kind:       KindWifi,
		Handle:     101,
		OutboundID: OutboundIDDirect,
		PathKey:    "WIFI:direct",
	}

	// Simulate 5 repeated TUN handover cycles with idle blocked relay goroutines on each old stack.
	var prevStackID uint64
	var prevUnblocked chan struct{}

	for cycle := 1; cycle <= 5; cycle++ {
		curStackID := uint64(cycle)
		c1, c2 := net.Pipe()
		unblocked := make(chan struct{})

		connID := r.TrackConnForStack(curStackID, 10000+cycle, dec, PolicyWifiOnly, c1)

		// Idle TCP relay goroutine blocked on Read()
		go func(conn net.Conn, id uint64, done chan struct{}) {
			defer close(done)
			defer r.UntrackConn(id)
			defer c2.Close()
			buf := make([]byte, 64)
			_, _ = conn.Read(buf)
		}(c1, connID, unblocked)

		if r.TrackedConnCountForStack(curStackID) != 1 {
			t.Fatalf("cycle %d: expected 1 tracked conn on new stack %d", cycle, curStackID)
		}

		// Handover completes: supersede previous stack ONLY.
		if prevStackID != 0 {
			closed := r.CloseConnsForStack(prevStackID)
			if closed != 1 {
				t.Fatalf("cycle %d: expected CloseConnsForStack(%d)=1, got %d", cycle, prevStackID, closed)
			}
			select {
			case <-prevUnblocked:
			case <-time.After(1 * time.Second):
				t.Fatalf("cycle %d: idle relay goroutine on superseded stack %d remained blocked!", cycle, prevStackID)
			}
			if rem := r.TrackedConnCountForStack(prevStackID); rem != 0 {
				t.Fatalf("cycle %d: expected 0 tracked conns on old stack %d, got %d", cycle, prevStackID, rem)
			}
			// Replacement stack's connection MUST remain completely untouched.
			if curRem := r.TrackedConnCountForStack(curStackID); curRem != 1 {
				t.Fatalf("cycle %d: replacement stack %d connection was unexpectedly closed!", cycle, curStackID)
			}
		}

		prevStackID = curStackID
		prevUnblocked = unblocked
	}

	// Final cleanup of the last active stack.
	if closed := r.CloseConnsForStack(prevStackID); closed != 1 {
		t.Fatalf("final cleanup: expected 1 closed, got %d", closed)
	}
	select {
	case <-prevUnblocked:
	case <-time.After(1 * time.Second):
		t.Fatalf("final stack idle relay goroutine remained blocked")
	}
}

type trackingPipeConn struct {
	net.Conn
	closed atomic.Bool
	writes atomic.Int64
}

func (c *trackingPipeConn) Write(p []byte) (int, error) {
	c.writes.Add(1)
	return c.Conn.Write(p)
}

func (c *trackingPipeConn) Close() error {
	c.closed.Store(true)
	return c.Conn.Close()
}

func TestP1_UidRuleGenCancelsInFlightDialsAndClosesLateReturns(t *testing.T) {
	const (
		targetUID    = 10050
		unrelatedUID = 10099
	)

	makeEnv := func(targetPolicy int) string {
		env := PoliciesEnvelope{
			LanBypass:           false,
			ProxyFeatureEnabled: false,
			Rules: map[string]AppPolicyRule{
				"10050": {
					Policy:           targetPolicy,
					WifiOutbound:     OutboundRef{Type: OutboundTypeDirect},
					CellularOutbound: OutboundRef{Type: OutboundTypeDirect},
				},
				"10099": {
					Policy:           PolicyWifiOnly,
					WifiOutbound:     OutboundRef{Type: OutboundTypeDirect},
					CellularOutbound: OutboundRef{Type: OutboundTypeDirect},
				},
			},
		}
		b, _ := json.Marshal(env)
		return string(b)
	}

	flowTypes := []struct {
		name  string
		proto string
		dstIP string
		port  int
	}{
		{name: "TCP", proto: "TCP", dstIP: "1.1.1.1", port: 443},
		{name: "UDP", proto: "UDP", dstIP: "1.1.1.1", port: 443},
		{name: "DNS", proto: "DNS", dstIP: "198.18.0.2", port: 53},
	}

	// Timing 1: Old decision made (explicit DIRECT), then BLOCK_ALL applied BEFORE dial starts (same allowlist).
	for _, ft := range flowTypes {
		t.Run("BeforeDial_"+ft.name, func(t *testing.T) {
			r := NewRouter()
			r.UpdateNetworks(dualReadyNetworks())
			r.UpdatePoliciesJSON(makeEnv(PolicyWifiOnly))

			// Register an active connection + in-flight dial for unrelated UID 10099.
			unrelPol, unrelDec := r.DecideForFlow(unrelatedUID, net.ParseIP("8.8.8.8"), 443, false)
			uClient, uPeer := net.Pipe()
			defer uPeer.Close()
			unrelConn := &trackingPipeConn{Conn: uClient}
			defer unrelConn.Close()
			unrelConnID, tracked := r.TrackConnIfCurrent(1, unrelatedUID, unrelDec, unrelPol, "TCP", "8.8.8.8:443", unrelConn)
			if !tracked {
				t.Fatalf("expected unrelated UID connection to track")
			}
			defer r.UntrackConn(unrelConnID)
			unrelDialCtx, unrelDialID, ok := r.BeginFlowDial(context.Background(), unrelatedUID, unrelPol, unrelDec, "TCP", "8.8.8.8:443")
			if !ok {
				t.Fatalf("expected unrelated UID dial to begin")
			}
			defer r.EndFlowDial(unrelDialID)

			// Target UID gets explicit DIRECT decision BEFORE rule changes.
			pol, dec := r.DecideForFlow(targetUID, net.ParseIP(ft.dstIP), ft.port, false)
			if !dec.Allow || dec.OutboundID != OutboundIDDirect {
				t.Fatalf("expected initial DIRECT allow for %s, got %+v", ft.name, dec)
			}

			// Apply BLOCK_ALL to targetUID (allowlist unchanged: both 10050 and 10099 remain in Rules).
			r.UpdatePoliciesJSON(makeEnv(PolicyBlockAll))

			// Old decision MUST NOT resolve outbound or begin a new dial (even for explicit DIRECT!).
			targetAddr := net.JoinHostPort(ft.dstIP, "443")
			if ft.port == 53 {
				targetAddr = net.JoinHostPort(dec.DnsServer, "53")
			}
			if ob, ok := r.ResolveFlowOutbound(ft.proto, targetUID, pol, dec, targetAddr); ok || ob != nil {
				t.Fatalf("%s: stale DIRECT decision resolved outbound after BLOCK_ALL!", ft.name)
			}
			if _, _, ok := r.BeginFlowDial(context.Background(), targetUID, pol, dec, ft.proto, targetAddr); ok {
				t.Fatalf("%s: stale DIRECT decision was allowed to BeginFlowDial after BLOCK_ALL!", ft.name)
			}

			// Unrelated UID 10099 MUST remain completely unaffected!
			if unrelConn.closed.Load() {
				t.Fatalf("%s: unrelated UID active connection was unexpectedly closed", ft.name)
			}
			if unrelDialCtx.Err() != nil {
				t.Fatalf("%s: unrelated UID in-flight dial was unexpectedly cancelled", ft.name)
			}
		})
	}

	// Timing 2: Dial already started, BLOCK_ALL applied BEFORE connection is registered;
	// verify dial context is cancelled promptly AND a late-returning connection is closed without forwarding.
	for _, ft := range flowTypes {
		t.Run("InFlightDialAndLateReturn_"+ft.name, func(t *testing.T) {
			r := NewRouter()
			r.UpdateNetworks(dualReadyNetworks())
			r.UpdatePoliciesJSON(makeEnv(PolicyWifiOnly))

			// Unrelated UID active connection & in-flight dial.
			unrelPol, unrelDec := r.DecideForFlow(unrelatedUID, net.ParseIP("8.8.8.8"), 443, false)
			uClient, uPeer := net.Pipe()
			defer uPeer.Close()
			unrelConn := &trackingPipeConn{Conn: uClient}
			defer unrelConn.Close()
			unrelConnID, tracked := r.TrackConnIfCurrent(1, unrelatedUID, unrelDec, unrelPol, "TCP", "8.8.8.8:443", unrelConn)
			if !tracked {
				t.Fatalf("expected unrelated UID connection to track")
			}
			defer r.UntrackConn(unrelConnID)
			unrelDialCtx, unrelDialID, ok := r.BeginFlowDial(context.Background(), unrelatedUID, unrelPol, unrelDec, "TCP", "8.8.8.8:443")
			if !ok {
				t.Fatalf("expected unrelated UID dial to begin")
			}
			defer r.EndFlowDial(unrelDialID)

			pol, dec := r.DecideForFlow(targetUID, net.ParseIP(ft.dstIP), ft.port, false)
			targetAddr := net.JoinHostPort(ft.dstIP, "443")
			if ft.port == 53 {
				targetAddr = net.JoinHostPort(dec.DnsServer, "53")
			}
			if ob, ok := r.ResolveFlowOutbound(ft.proto, targetUID, pol, dec, targetAddr); !ok || ob == nil {
				t.Fatalf("%s: expected initial outbound resolve", ft.name)
			}

			dialStarted := make(chan struct{})
			dialCtxCancelled := make(chan struct{})
			flowDone := make(chan struct{})

			rawLate, latePeer := net.Pipe()
			defer latePeer.Close()
			lateConn := &trackingPipeConn{Conn: rawLate}

			go func() {
				defer close(flowDone)
				dialCtx, dialID, ok := r.BeginFlowDial(context.Background(), targetUID, pol, dec, ft.proto, targetAddr)
				if !ok {
					return
				}
				close(dialStarted)

				// Controllable mock dialer: waits for cancellation when BLOCK_ALL lands,
				// then simulates a late-returning socket that raced with cancel.
				select {
				case <-dialCtx.Done():
					close(dialCtxCancelled)
				case <-time.After(2 * time.Second):
				}
				r.EndFlowDial(dialID)

				// Attempt to register the late-returning socket after dial returned.
				connID, ok := r.TrackConnIfCurrent(1, targetUID, dec, pol, ft.proto, targetAddr, lateConn)
				if ok {
					defer r.UntrackConn(connID)
					_, _ = lateConn.Write([]byte("MUST_NEVER_FORWARD"))
				}
			}()

			<-dialStarted
			// Apply BLOCK_ALL while dial is strictly in flight!
			r.UpdatePoliciesJSON(makeEnv(PolicyBlockAll))

			select {
			case <-dialCtxCancelled:
			case <-time.After(1 * time.Second):
				t.Fatalf("%s: in-flight dialCtx was NOT cancelled when BLOCK_ALL applied", ft.name)
			}
			<-flowDone

			if !lateConn.closed.Load() {
				t.Fatalf("%s: late-returning connection was NOT closed by TrackConnIfCurrent", ft.name)
			}
			if lateConn.writes.Load() != 0 {
				t.Fatalf("%s: late-returning connection forwarded %d writes after BLOCK_ALL", ft.name, lateConn.writes.Load())
			}
			// Verify unrelated UID 10099 stayed completely undisturbed.
			if unrelConn.closed.Load() {
				t.Fatalf("%s: unrelated UID active connection was unexpectedly closed", ft.name)
			}
			if unrelDialCtx.Err() != nil {
				t.Fatalf("%s: unrelated UID in-flight dial was unexpectedly cancelled", ft.name)
			}
		})
	}

	// Timing 2 (Proxy DNS over TCP): verify exchangeDnsOverProxyTCPTracked registers the socket
	// against UID RuleGen BEFORE writing the first DNS frame and covers:
	//   (a) dial returns late after rule update -> TrackConnIfCurrent closes socket immediately, 0 writes;
	//   (b) dial already succeeded & socket registered, paused before first DNS frame write ->
	//       UpdatePoliciesJSON synchronously closes socket before returning, 0 writes on old outbound,
	//       new request uses new rule, unrelated UID stays completely undisturbed.
	t.Run("InFlightDialAndLateReturn_ProxyDNS", func(t *testing.T) {
		r := NewRouter()
		r.UpdateNetworks(dualReadyNetworks())
		r.UpdatePoliciesJSON(makeEnv(PolicyWifiOnly))

		// Unrelated UID active connection & in-flight dial.
		unrelPol, unrelDec := r.DecideForFlow(unrelatedUID, net.ParseIP("8.8.8.8"), 443, false)
		uClient, uPeer := net.Pipe()
		defer uPeer.Close()
		unrelConn := &trackingPipeConn{Conn: uClient}
		defer unrelConn.Close()
		unrelConnID, tracked := r.TrackConnIfCurrent(1, unrelatedUID, unrelDec, unrelPol, "TCP", "8.8.8.8:443", unrelConn)
		if !tracked {
			t.Fatalf("expected unrelated UID connection to track")
		}
		defer r.UntrackConn(unrelConnID)

		pol, dec := r.DecideForFlow(targetUID, net.ParseIP("198.18.0.2"), 53, false)
		dialStarted := make(chan struct{})
		rawLate, latePeer := net.Pipe()
		defer latePeer.Close()
		lateConn := &trackingPipeConn{Conn: rawLate}

		lateOutbound := &mockBlockingLateDialOutbound{
			id:          "node:late-dns",
			dialStarted: dialStarted,
			lateConn:    lateConn,
		}

		done := make(chan error, 1)
		go func() {
			dialCtx, dialID, ok := r.BeginFlowDial(context.Background(), targetUID, pol, dec, "DNS", "1.1.1.1:53")
			if !ok {
				done <- nil
				return
			}
			_, err := exchangeDnsOverProxyTCPTracked(dialCtx, r, 1, targetUID, pol, dec, lateOutbound, nil, "1.1.1.1", []byte{0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0}, nil)
			r.EndFlowDial(dialID)
			done <- err
		}()

		<-dialStarted
		r.UpdatePoliciesJSON(makeEnv(PolicyBlockAll))

		err := <-done
		if !errors.Is(err, ErrDnsFlowStale) {
			t.Fatalf("expected ErrDnsFlowStale after late dial, got %v", err)
		}
		if !lateConn.closed.Load() {
			t.Fatalf("late proxy DNS TCP socket was NOT closed")
		}
		if lateConn.writes.Load() != 0 {
			t.Fatalf("late proxy DNS TCP socket received %d writes after BLOCK_ALL", lateConn.writes.Load())
		}
		if unrelConn.closed.Load() {
			t.Fatalf("unrelated UID active connection was unexpectedly closed")
		}
		// New request for targetUID MUST follow new rule (BLOCK_ALL).
		_, newDec := r.DecideForFlow(targetUID, net.ParseIP("198.18.0.2"), 53, false)
		if newDec.Allow {
			t.Fatalf("expected new DNS request for targetUID to follow BLOCK_ALL, got %+v", newDec)
		}
	})

	t.Run("DialSucceededBeforeFirstDnsFrameWrite_ProxyDNS", func(t *testing.T) {
		r := NewRouter()
		r.UpdateNetworks(dualReadyNetworks())

		makeProxyDnsEnv := func(targetPolicy int, targetNodeID string) string {
			wifiRef := OutboundRef{Type: OutboundTypeDirect}
			if targetNodeID != "" {
				wifiRef = OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{targetNodeID}}
			}
			env := PoliciesEnvelope{
				LanBypass:           false,
				ProxyFeatureEnabled: true,
				ProxyDns:            []string{"1.1.1.1"},
				ProxyNodes: []ProxyNodeConfig{
					{ID: "old-p", Protocol: "socks5", Host: "127.0.0.1", Port: 19001},
					{ID: "new-p", Protocol: "socks5", Host: "127.0.0.1", Port: 19002},
				},
				Rules: map[string]AppPolicyRule{
					"10050": {
						Policy:           targetPolicy,
						WifiOutbound:     wifiRef,
						CellularOutbound: OutboundRef{Type: OutboundTypeDirect},
					},
					"10099": {
						Policy:           PolicyWifiOnly,
						WifiOutbound:     OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"old-p"}},
						CellularOutbound: OutboundRef{Type: OutboundTypeDirect},
					},
				},
			}
			b, _ := json.Marshal(env)
			return string(b)
		}

		r.UpdatePoliciesJSON(makeProxyDnsEnv(PolicyWifiOnly, "old-p"))

		// Unrelated UID 10099 has an active tracked proxy DNS socket that must stay open.
		uPol, uDec := r.DecideForFlow(unrelatedUID, net.ParseIP("198.18.0.2"), 53, false)
		uRaw, uPeer := net.Pipe()
		defer uPeer.Close()
		uConn := &trackingPipeConn{Conn: uRaw}
		defer uConn.Close()
		uConnID, tracked := r.TrackConnIfCurrent(1, unrelatedUID, uDec, uPol, "DNS", "1.1.1.1:53", uConn)
		if !tracked {
			t.Fatalf("expected unrelated UID proxy DNS conn to track")
		}
		defer r.UntrackConn(uConnID)

		// Target UID 10050 gets old proxy DNS decision (node:old-p).
		pol, dec := r.DecideForFlow(targetUID, net.ParseIP("198.18.0.2"), 53, false)
		if !dec.Allow || dec.DnsMode != DnsOverProxy || dec.OutboundID != "node:old-p" {
			t.Fatalf("expected initial proxy DNS decision on node:old-p, got %+v", dec)
		}

		oldRaw, oldPeer := net.Pipe()
		defer oldPeer.Close()
		oldConn := &trackingPipeConn{Conn: oldRaw}
		oldOutbound := &mockImmediateDialOutbound{id: "node:old-p", conn: oldConn}

		registeredBeforeWrite := make(chan struct{})
		releaseBeforeWrite := make(chan struct{})
		done := make(chan error, 1)

		go func() {
			dialCtx, dialID, ok := r.BeginFlowDial(context.Background(), targetUID, pol, dec, "DNS", "1.1.1.1:53")
			if !ok {
				done <- errors.New("BeginFlowDial failed unexpectedly")
				return
			}
			_, err := exchangeDnsOverProxyTCPTracked(
				dialCtx, r, 1, targetUID, pol, dec, oldOutbound, nil, "1.1.1.1",
				[]byte{0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0},
				func() {
					close(registeredBeforeWrite)
					<-releaseBeforeWrite
				},
			)
			r.EndFlowDial(dialID)
			done <- err
		}()

		// Wait until DialTCP succeeded AND TrackConnIfCurrent registered oldConn, BEFORE first DNS frame write.
		<-registeredBeforeWrite

		// Apply new rule for targetUID (switch from node:old-p -> node:new-p, same allowlist!).
		r.UpdatePoliciesJSON(makeProxyDnsEnv(PolicyWifiOnly, "new-p"))

		// Synchronously after UpdatePoliciesJSON returns, oldConn MUST ALREADY be closed!
		if !oldConn.closed.Load() {
			t.Fatalf("registered proxy DNS socket was NOT closed synchronously by UpdatePoliciesJSON")
		}

		close(releaseBeforeWrite)
		err := <-done
		if !errors.Is(err, ErrDnsFlowStale) {
			t.Fatalf("expected ErrDnsFlowStale when rule changed before first DNS frame write, got %v", err)
		}
		if oldConn.writes.Load() != 0 {
			t.Fatalf("old proxy DNS outbound received %d writes after rule switch!", oldConn.writes.Load())
		}

		// Verify a new DNS request for targetUID immediately uses the NEW rule (node:new-p) and succeeds!
		newPol, newDec := r.DecideForFlow(targetUID, net.ParseIP("198.18.0.2"), 53, false)
		if !newDec.Allow || newDec.OutboundID != "node:new-p" || newDec.RuleGen == dec.RuleGen {
			t.Fatalf("expected new DNS request to use node:new-p with bumped RuleGen, got %+v", newDec)
		}
		newClient, newServer := net.Pipe()
		defer newServer.Close()
		newConn := &trackingPipeConn{Conn: newClient}
		go func() {
			// Echo minimal RFC 1035 TCP DNS response back on newServer.
			var hdr [2]byte
			if _, rerr := newServer.Read(hdr[:]); rerr != nil {
				return
			}
			qlen := int(binary.BigEndian.Uint16(hdr[:]))
			qbuf := make([]byte, qlen)
			_, _ = newServer.Read(qbuf)
			resp := make([]byte, 2+12)
			binary.BigEndian.PutUint16(resp[:2], 12)
			copy(resp[2:], qbuf[:12])
			_, _ = newServer.Write(resp)
		}()
		newOutbound := &mockImmediateDialOutbound{id: "node:new-p", conn: newConn}
		newDialCtx, newDialID, ok := r.BeginFlowDial(context.Background(), targetUID, newPol, newDec, "DNS", "1.1.1.1:53")
		if !ok {
			t.Fatalf("expected new DNS request BeginFlowDial to succeed")
		}
		resp, nerr := exchangeDnsOverProxyTCPTracked(newDialCtx, r, 1, targetUID, newPol, newDec, newOutbound, nil, "1.1.1.1", []byte{0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0}, nil)
		r.EndFlowDial(newDialID)
		if nerr != nil || len(resp) != 12 {
			t.Fatalf("expected new DNS request on node:new-p to succeed, got respLen=%d err=%v", len(resp), nerr)
		}
		if newConn.writes.Load() != 1 {
			t.Fatalf("expected 1 DNS frame write on new outbound, got %d", newConn.writes.Load())
		}

		// Verify unrelated UID 10099 stayed completely undisturbed!
		if uConn.closed.Load() {
			t.Fatalf("unrelated UID proxy DNS socket was unexpectedly closed")
		}
	})
}

type mockImmediateDialOutbound struct {
	id   string
	conn net.Conn
}

func (m *mockImmediateDialOutbound) ID() string                                  { return m.id }
func (m *mockImmediateDialOutbound) Protocol() string                            { return "mock" }
func (m *mockImmediateDialOutbound) SupportsUDP() bool                           { return false }
func (m *mockImmediateDialOutbound) Probe(context.Context, PhysicalDialer) error { return nil }
func (m *mockImmediateDialOutbound) Close() error                                { return nil }
func (m *mockImmediateDialOutbound) DialTCP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return m.conn, nil
}
func (m *mockImmediateDialOutbound) DialUDP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return nil, ErrUdpUnsupported
}

type dialLayerRecord struct {
	OutboundID string
	PhysKind   NetKind
	PhysHandle uint64
	Network    string
	Addr       string
}

type recordingPhysicalDialer struct {
	kind    NetKind
	netInfo PhysicalNet
	bindErr error
	mu      *sync.Mutex
	records *[]dialLayerRecord
}

func (d *recordingPhysicalDialer) NetKind() NetKind     { return d.kind }
func (d *recordingPhysicalDialer) NetHandle() uint64    { return d.netInfo.Handle }
func (d *recordingPhysicalDialer) DnsServers() []string { return d.netInfo.Dns }
func (d *recordingPhysicalDialer) HasV4() bool          { return d.netInfo.HasV4 }
func (d *recordingPhysicalDialer) HasV6() bool          { return d.netInfo.HasV6 }
func (d *recordingPhysicalDialer) DialContext(_ context.Context, network, addr string) (net.Conn, error) {
	d.mu.Lock()
	*d.records = append(*d.records, dialLayerRecord{
		OutboundID: OutboundIDDirect,
		PhysKind:   d.kind,
		PhysHandle: d.netInfo.Handle,
		Network:    network,
		Addr:       addr,
	})
	d.mu.Unlock()
	if d.bindErr != nil {
		return nil, d.bindErr
	}
	c1, c2 := net.Pipe()
	_ = c2.Close()
	return c1, nil
}
func (d *recordingPhysicalDialer) ListenPacket(context.Context, string) (net.PacketConn, error) {
	return nil, errors.New("unused in test")
}
func (d *recordingPhysicalDialer) ResolveIP(context.Context, string, bool) ([]net.IP, error) {
	return []net.IP{net.ParseIP("1.1.1.1")}, nil
}

type recordingProxyOutbound struct {
	id         string
	proxyAddr  string
	mu         *sync.Mutex
	proxyDials *[]dialLayerRecord
}

func (p *recordingProxyOutbound) ID() string                                  { return p.id }
func (p *recordingProxyOutbound) Protocol() string                            { return "mock-proxy" }
func (p *recordingProxyOutbound) SupportsUDP() bool                           { return true }
func (p *recordingProxyOutbound) Probe(context.Context, PhysicalDialer) error { return nil }
func (p *recordingProxyOutbound) Close() error                                { return nil }
func (p *recordingProxyOutbound) DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	p.mu.Lock()
	*p.proxyDials = append(*p.proxyDials, dialLayerRecord{
		OutboundID: p.id,
		PhysKind:   phys.NetKind(),
		PhysHandle: phys.NetHandle(),
		Network:    "tcp4",
		Addr:       target.AddrString(),
	})
	p.mu.Unlock()
	// Delegate underlying proxy server connection strictly through the injected PhysicalDialer.
	return phys.DialContext(ctx, "tcp4", p.proxyAddr)
}
func (p *recordingProxyOutbound) DialUDP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	return p.DialTCP(ctx, phys, target)
}

// Dual-network decision + dial-layer acceptance matrix:
//   - Simultaneously ready Cellular (2002) and Wi-Fi (1001)
//   - Same UID toggled back and forth between CELLULAR_FIRST and WIFI_FIRST (DIRECT / PROXY per NIC)
//   - Verifies exact NetHandle, NetKind, and OutboundID delivered to the dial layer
//   - Verifies authorized fallback when Cellular is not ready, bind-network failure isolation,
//     and zero same-NIC silent direct downgrade when Wi-Fi proxy is unavailable.
func TestP1_DualNetworkOutboundAndPhysicalDialerMatrix(t *testing.T) {
	const testUID = 10080
	const wifiHandle uint64 = 1001
	const cellHandle uint64 = 2002

	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())

	var recMu sync.Mutex
	var physRecords []dialLayerRecord
	var proxyRecords []dialLayerRecord

	injectMockProxies := func() {
		r.mu.Lock()
		r.outbounds["node:wifi-p1"] = &recordingProxyOutbound{
			id: "node:wifi-p1", proxyAddr: "203.0.113.10:443", mu: &recMu, proxyDials: &proxyRecords,
		}
		r.outboundGens["node:wifi-p1"] = 101
		r.outbounds["node:cell-p1"] = &recordingProxyOutbound{
			id: "node:cell-p1", proxyAddr: "203.0.113.20:443", mu: &recMu, proxyDials: &proxyRecords,
		}
		r.outboundGens["node:cell-p1"] = 102
		r.mu.Unlock()
	}

	applyRule := func(policy int, wifiRef, cellRef OutboundRef, fallbackOnProxyFailure bool, includeProxyNodes bool) {
		nodes := []ProxyNodeConfig{}
		if includeProxyNodes {
			nodes = []ProxyNodeConfig{
				{ID: "wifi-p1", Protocol: "socks5", Host: "203.0.113.10", Port: 443},
				{ID: "cell-p1", Protocol: "socks5", Host: "203.0.113.20", Port: 443},
			}
		}
		env := PoliciesEnvelope{
			LanBypass:           false,
			ProxyFeatureEnabled: true,
			ProxyDns:            []string{"1.1.1.1"},
			ProxyNodes:          nodes,
			Rules: map[string]AppPolicyRule{
				"10080": {
					Policy:                 policy,
					WifiOutbound:           wifiRef,
					CellularOutbound:       cellRef,
					FallbackOnProxyFailure: &fallbackOnProxyFailure,
				},
			},
		}
		b, _ := json.Marshal(env)
		r.UpdatePoliciesJSON(string(b))
		if includeProxyNodes {
			injectMockProxies()
		}
	}

	dialFlow := func(bindErrByHandle map[uint64]error) (RouteDecision, string, uint64, error) {
		target := TargetAddr{IP: net.ParseIP("1.1.1.1"), Port: 443, IsV6: false}
		pol, dec := r.DecideForFlow(testUID, target.IP, int(target.Port), false)
		if !dec.Allow {
			return dec, "", 0, errors.New("denied:" + dec.Reason)
		}
		ob, ok := r.ResolveFlowOutbound("TCP", testUID, pol, dec, target.AddrString())
		if !ok {
			return dec, "", 0, errors.New("outbound_resolve_denied")
		}
		phys := &recordingPhysicalDialer{
			kind:    dec.Kind,
			netInfo: dec.PhysNet,
			bindErr: bindErrByHandle[dec.PhysNet.Handle],
			mu:      &recMu,
			records: &physRecords,
		}
		dialCtx, dialID, ok := r.BeginFlowDial(context.Background(), testUID, pol, dec, "TCP", target.AddrString())
		if !ok {
			return dec, ob.ID(), phys.NetHandle(), errors.New("begin_dial_denied")
		}
		conn, err := ob.DialTCP(dialCtx, phys, target)
		r.EndFlowDial(dialID)
		if conn != nil {
			_ = conn.Close()
		}
		return dec, ob.ID(), phys.NetHandle(), err
	}

	wifiProxy := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"wifi-p1"}}
	cellProxy := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"cell-p1"}}
	directRef := OutboundRef{Type: OutboundTypeDirect}

	// 1. Toggle same UID back-and-forth: CELLULAR_FIRST (cell=DIRECT) <-> WIFI_FIRST (wifi=PROXY) <-> CELLULAR_FIRST <-> WIFI_FIRST (wifi=DIRECT).
	applyRule(PolicyCellularFirst, wifiProxy, directRef, true, true)
	_, obID, handle, err := dialFlow(nil)
	if err != nil || obID != OutboundIDDirect || handle != cellHandle {
		t.Fatalf("Round 1 (CELLULAR_FIRST, cell=DIRECT): expected direct on cell=%d, got ob=%s handle=%d err=%v", cellHandle, obID, handle, err)
	}

	applyRule(PolicyWifiFirst, wifiProxy, directRef, true, true)
	_, obID, handle, err = dialFlow(nil)
	if err != nil || obID != "node:wifi-p1" || handle != wifiHandle {
		t.Fatalf("Round 2 (WIFI_FIRST, wifi=PROXY): expected node:wifi-p1 on wifi=%d, got ob=%s handle=%d err=%v", wifiHandle, obID, handle, err)
	}
	if len(proxyRecords) == 0 || proxyRecords[len(proxyRecords)-1].PhysHandle != wifiHandle || proxyRecords[len(proxyRecords)-1].OutboundID != "node:wifi-p1" {
		t.Fatalf("Round 2: proxy outbound did not dial through wifi handle %d: %+v", wifiHandle, proxyRecords)
	}

	applyRule(PolicyCellularFirst, wifiProxy, directRef, true, true)
	_, obID, handle, err = dialFlow(nil)
	if err != nil || obID != OutboundIDDirect || handle != cellHandle {
		t.Fatalf("Round 3 (back to CELLULAR_FIRST): expected direct on cell=%d, got ob=%s handle=%d err=%v", cellHandle, obID, handle, err)
	}

	applyRule(PolicyWifiFirst, directRef, cellProxy, true, true)
	_, obID, handle, err = dialFlow(nil)
	if err != nil || obID != OutboundIDDirect || handle != wifiHandle {
		t.Fatalf("Round 4 (WIFI_FIRST, wifi=DIRECT): expected direct on wifi=%d, got ob=%s handle=%d err=%v", wifiHandle, obID, handle, err)
	}

	// 2. Cellular NOT ready -> CELLULAR_FIRST falls back to Wi-Fi with Wi-Fi's configured PROXY outbound (not direct!);
	//    CELLULAR_ONLY is strictly denied with zero dials.
	wifiOnlyNet := dualReadyNetworks()
	wifiOnlyNet.Cellular = PhysicalNet{}
	r.UpdateNetworks(wifiOnlyNet)

	applyRule(PolicyCellularFirst, wifiProxy, directRef, true, true)
	_, obID, handle, err = dialFlow(nil)
	if err != nil || obID != "node:wifi-p1" || handle != wifiHandle {
		t.Fatalf("Cellular unavailable fallback (CELLULAR_FIRST): expected node:wifi-p1 on wifi=%d, got ob=%s handle=%d err=%v", wifiHandle, obID, handle, err)
	}

	beforeCount := len(physRecords)
	applyRule(PolicyCellularOnly, wifiProxy, directRef, true, true)
	dec, _, _, err := dialFlow(nil)
	if dec.Allow || err == nil || len(physRecords) != beforeCount {
		t.Fatalf("Cellular unavailable (CELLULAR_ONLY): expected strict deny with 0 dials, got allow=%v err=%v", dec.Allow, err)
	}

	// 3. Bind-network failure on Cellular: must return bind error and NEVER silently dial Wi-Fi handle!
	r.UpdateNetworks(dualReadyNetworks())
	applyRule(PolicyCellularFirst, wifiProxy, directRef, true, true)
	bindErr := errors.New("android_setsocknetwork failed: EPERM")
	startIdx := len(physRecords)
	_, obID, handle, err = dialFlow(map[uint64]error{cellHandle: bindErr})
	if !errors.Is(err, bindErr) || handle != cellHandle || obID != OutboundIDDirect {
		t.Fatalf("Bind failure test: expected bindErr on cell=%d, got ob=%s handle=%d err=%v", cellHandle, obID, handle, err)
	}
	for _, rec := range physRecords[startIdx:] {
		if rec.PhysHandle == wifiHandle {
			t.Fatalf("Bind failure on cellular leaked a dial onto Wi-Fi handle %d: %+v", wifiHandle, rec)
		}
	}

	// 4. Wi-Fi proxy unavailable -> NEVER silently downgrade to Wi-Fi DIRECT!
	//    4a) WIFI_FIRST with fallbackOnProxyFailure=false & proxy UNHEALTHY -> strict DENY (0 Wi-Fi direct dials).
	r.health.mu.Lock()
	r.health.getOrCreateLocked(PathHealthKey{Kind: KindWifi, NodeID: "wifi-p1"}).state = HealthUnhealthy
	r.health.mu.Unlock()
	if r.health.IsHealthy(KindWifi, "wifi-p1") {
		t.Fatalf("expected wifi-p1 to be UNHEALTHY")
	}
	applyRule(PolicyWifiFirst, wifiProxy, directRef, false, true)
	startIdx = len(physRecords)
	dec, _, _, err = dialFlow(nil)
	if dec.Allow || err == nil || len(physRecords) != startIdx {
		t.Fatalf("Wi-Fi proxy unavailable (fallback=false): expected strict deny with 0 dials, got dec=%+v err=%v", dec, err)
	}

	//    4b) WIFI_FIRST with fallbackOnProxyFailure=true & Cellular ready -> authorized fallback to Cellular DIRECT ONLY (0 Wi-Fi direct dials!).
	applyRule(PolicyWifiFirst, wifiProxy, directRef, true, true)
	startIdx = len(physRecords)
	dec, obID, handle, err = dialFlow(nil)
	if err != nil || !dec.Allow || handle != cellHandle || obID != OutboundIDDirect {
		t.Fatalf("Wi-Fi proxy unavailable (fallback=true, cell ready): expected fallback to cell=%d direct, got ob=%s handle=%d err=%v", cellHandle, obID, handle, err)
	}
	for _, rec := range physRecords[startIdx:] {
		if rec.PhysHandle == wifiHandle {
			t.Fatalf("Wi-Fi proxy unavailable illegally downgraded to Wi-Fi handle %d: %+v", wifiHandle, rec)
		}
	}

	//    4c) WIFI_FIRST with fallbackOnProxyFailure=true & Cellular NOT ready & Wi-Fi proxy unavailable -> strict DENY (0 Wi-Fi direct dials!).
	r.UpdateNetworks(wifiOnlyNet)
	startIdx = len(physRecords)
	dec, _, _, err = dialFlow(nil)
	if dec.Allow || err == nil || len(physRecords) != startIdx {
		t.Fatalf("Wi-Fi proxy unavailable + no cellular: expected strict deny (never Wi-Fi DIRECT), got dec=%+v err=%v", dec, err)
	}
}

type mockBlockingLateDialOutbound struct {
	id          string
	dialStarted chan struct{}
	lateConn    net.Conn
}

func (m *mockBlockingLateDialOutbound) ID() string                                  { return m.id }
func (m *mockBlockingLateDialOutbound) Protocol() string                            { return "mock" }
func (m *mockBlockingLateDialOutbound) SupportsUDP() bool                           { return false }
func (m *mockBlockingLateDialOutbound) Probe(context.Context, PhysicalDialer) error { return nil }
func (m *mockBlockingLateDialOutbound) Close() error                                { return nil }
func (m *mockBlockingLateDialOutbound) DialTCP(ctx context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	close(m.dialStarted)
	<-ctx.Done()
	// Simulate a transport that raced with ctx cancellation and still returned an open socket.
	return m.lateConn, nil
}
func (m *mockBlockingLateDialOutbound) DialUDP(_ context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	return nil, ErrUdpUnsupported
}
