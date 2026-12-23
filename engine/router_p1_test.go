package main

import (
	"context"
	"encoding/json"
	"net"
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

	// Timing 2 (Proxy DNS over TCP): verify exchangeDnsOverProxyTCP closes a late-returning socket
	// with zero bytes written when BLOCK_ALL cancels dialCtx during DialTCP.
	t.Run("InFlightDialAndLateReturn_ProxyDNS", func(t *testing.T) {
		r := NewRouter()
		r.UpdateNetworks(dualReadyNetworks())
		r.UpdatePoliciesJSON(makeEnv(PolicyWifiOnly))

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
			_, err := exchangeDnsOverProxyTCP(dialCtx, lateOutbound, nil, "1.1.1.1", []byte{0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0})
			r.EndFlowDial(dialID)
			done <- err
		}()

		<-dialStarted
		r.UpdatePoliciesJSON(makeEnv(PolicyBlockAll))

		err := <-done
		if err == nil {
			t.Fatalf("expected exchangeDnsOverProxyTCP to fail after BLOCK_ALL cancellation")
		}
		if !lateConn.closed.Load() {
			t.Fatalf("late proxy DNS TCP socket was NOT closed")
		}
		if lateConn.writes.Load() != 0 {
			t.Fatalf("late proxy DNS TCP socket received %d writes after BLOCK_ALL", lateConn.writes.Load())
		}
	})
}

type mockBlockingLateDialOutbound struct {
	id          string
	dialStarted chan struct{}
	lateConn    net.Conn
}

func (m *mockBlockingLateDialOutbound) ID() string                              { return m.id }
func (m *mockBlockingLateDialOutbound) Protocol() string                        { return "mock" }
func (m *mockBlockingLateDialOutbound) SupportsUDP() bool                       { return false }
func (m *mockBlockingLateDialOutbound) Probe(context.Context, PhysicalDialer) error { return nil }
func (m *mockBlockingLateDialOutbound) Close() error                            { return nil }
func (m *mockBlockingLateDialOutbound) DialTCP(ctx context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	close(m.dialStarted)
	<-ctx.Done()
	// Simulate a transport that raced with ctx cancellation and still returned an open socket.
	return m.lateConn, nil
}
func (m *mockBlockingLateDialOutbound) DialUDP(_ context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	return nil, ErrUdpUnsupported
}
