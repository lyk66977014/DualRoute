package main

import (
	"context"
	"errors"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func auditRef(ids ...string) OutboundRef { return OutboundRef{Type: OutboundTypeProxy, NodeIDs: ids} }
func auditEnv(rule AppPolicyRule) PoliciesEnvelope {
	return PoliciesEnvelope{ProxyFeatureEnabled: true, ProxyIPv4Only: true, FallbackWaitSec: 300, ProxyNodes: []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "192.0.2.5", Port: 1080}, {ID: "b", Protocol: "socks5", Host: "2001:db8::1", Port: 1080}}, Rules: map[string]AppPolicyRule{"123": rule}}
}
func TestFullThird(t *testing.T) {
	for _, pol := range []int{PolicyWifiFirst, PolicyCellularFirst, PolicyWifiOnly, PolicyCellularOnly, PolicyBlockAll} {
		r := NewRouter()
		r.UpdateNetworks(NetworkState{Other: PhysicalNet{Handle: 3003, HasV4: true, HasV6: true}})
		applyAudit(r, auditEnv(AppPolicyRule{Policy: pol, WifiOutbound: auditRef("a"), CellularOutbound: auditRef("a")}))
		for _, v6 := range []bool{false, true} {
			_, d := r.Decide(123, v6)
			t.Log(pol, v6, d.Allow, d.Kind, d.Reason)
			if d.Allow && d.Kind == KindOther {
				t.Error("OTHER direct with both proxy slots down")
			}
		}
		r.health.StopAll()
	}
}
func TestFullMixed(t *testing.T) {
	for _, ids := range [][]string{{"a"}, {"a", "b"}, {"b", "a"}} {
		r := NewRouter()
		r.UpdateNetworks(dualReadyNetworks())
		allow := true
		applyAudit(r, auditEnv(AppPolicyRule{Policy: PolicyWifiFirst, WifiOutbound: auditRef(ids...), FallbackOnProxyFailure: &allow}))
		ageBinding(r)
		for _, id := range ids {
			if id == "b" {
				if r.health.entries[PathHealthKey{KindWifi, id}] != nil {
					t.Fatal("skipped member marked unhealthy")
				}
				continue
			}
			e := r.health.getOrCreateLocked(PathHealthKey{KindWifi, id})
			e.state = HealthUnhealthy
			e.failedSince = time.Now().Add(-9 * time.Minute)
			e.confirmedAt = time.Now()
		}
		_, d := r.Decide(123, false)
		t.Log(ids, d.Allow, d.Reason)
		if !d.Allow || d.Kind != KindCellular {
			t.Error("permitted failover did not occur")
		}
		r.health.StopAll()
	}
}
func TestFullDNS(t *testing.T) {
	for _, proxied := range []bool{false, true} {
		r := NewRouter()
		ns := dualReadyNetworks()
		ns.Wifi.ExplicitDNS = true
		ns.Cellular.ExplicitDNS = true
		ns.Wifi.Dns = []string{"192.0.2.53"}
		r.UpdateNetworks(ns)
		rule := AppPolicyRule{Policy: PolicyWifiOnly}
		if proxied {
			rule.WifiOutbound = auditRef("a")
		}
		env := auditEnv(rule)
		env.ProxyIPv4Only = false
		env.ExplicitProxyDNS = true
		env.ProxyDns = ns.Wifi.Dns
		applyAudit(r, env)
		for _, dest := range []string{"198.18.0.2", "fd6e:6d65:7267::2"} {
			ip := net.ParseIP(dest)
			_, d := r.DecideForFlow(123, ip, 53, ip.To4() == nil)
			t.Log(proxied, dest, d.Kind, d.DnsServer)
			if d.Allow && d.DnsServer != "192.0.2.53" {
				t.Error("unconfigured resolver")
			}
		}
		r.health.StopAll()
	}
}
func TestFullMatrix(t *testing.T) {
	n := 0
	for _, pol := range []int{PolicyWifiOnly, PolicyCellularOnly, PolicyBlockAll, PolicyWifiFirst, PolicyCellularFirst, PolicySystemDefault} {
		for mask := 0; mask < 8; mask++ {
			r := NewRouter()
			rule := AppPolicyRule{Policy: pol}
			if mask&1 != 0 {
				rule.WifiOutbound = auditRef("a")
			}
			if mask&2 != 0 {
				rule.CellularOutbound = auditRef("a")
			}
			env := auditEnv(rule)
			env.ProxyIPv4Only = mask&4 != 0
			applyAudit(r, env)
			for state := 0; state < 16; state++ {
				ns := dualReadyNetworks()
				ns.Wifi.HasV4 = state&1 != 0
				ns.Wifi.HasV6 = state&2 != 0
				ns.Cellular.HasV4 = state&4 != 0
				ns.Cellular.HasV6 = state&8 != 0
				if state&3 == 0 {
					ns.Wifi = PhysicalNet{}
				}
				if state&12 == 0 {
					ns.Cellular = PhysicalNet{}
				}
				r.UpdateNetworks(ns)
				for _, v6 := range []bool{false, true} {
					for _, port := range []int{53, 443, 853} {
						dst := net.ParseIP("192.0.2.4")
						if v6 {
							dst = net.ParseIP("2001:db8::4")
						}
						_, d := r.DecideForFlow(123, dst, port, v6)
						n++
						if !d.Allow {
							continue
						}
						if pol == PolicyBlockAll || pol == PolicyWifiOnly && d.Kind != KindWifi || pol == PolicyCellularOnly && d.Kind != KindCellular {
							t.Fatal(pol, mask, state, d)
						}
						if d.NodeID != "" && env.ProxyIPv4Only && (d.PhysNet.HasV6 || v6 && port != 53) {
							t.Fatal("family", d)
						}
						if d.NodeID == "" && pol != PolicySystemDefault && (d.Kind == KindWifi && mask&1 != 0 || d.Kind == KindCellular && mask&2 != 0) {
							t.Fatal("downgrade", d)
						}
					}
				}
			}
			r.health.StopAll()
		}
	}
	t.Log("decisions", n)
}

func TestFullDeniedLastExit(t *testing.T) {
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	applyAudit(r, auditEnv(AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: auditRef("a")}))
	_, d := r.DecideForFlow(123, net.ParseIP("2001:db8::33"), 443, true)
	st := r.uidStats[123]
	t.Log(d.Allow, d.Reason, st.LastExit, st.BlockedFlows)
	if !d.Allow && st.LastExit != "" || st.BlockedFlows != 1 || d.Allow {
		t.Error("first rejected request announces an egress")
	}
}

func TestFullDirectAndProxyDNS(t *testing.T) {
	for _, mobile := range []bool{false, true} {
		for _, proxy := range []bool{false, true} {
			for _, only4 := range []bool{false, true} {
				for _, custom := range []string{"192.0.2.53", "2001:db8::53"} {
					ns := dualReadyNetworks()
					ns.Wifi.ExplicitDNS = true
					ns.Cellular.ExplicitDNS = true
					ns.Wifi.Dns = []string{custom}
					ns.Cellular.Dns = []string{custom}
					r := NewRouter()
					r.UpdateNetworks(ns)
					rule := AppPolicyRule{Policy: PolicyWifiOnly}
					if mobile {
						rule.Policy = PolicyCellularOnly
					}
					if proxy {
						rule.CellularOutbound = auditRef("a")
						rule.WifiOutbound = auditRef("a")
					}
					env := auditEnv(rule)
					env.ProxyIPv4Only = only4
					env.ExplicitProxyDNS = true
					env.ProxyDns = []string{custom}
					applyAudit(r, env)
					for _, dest := range []string{"198.18.0.2", "fd6e:6d65:7267::2"} {
						ip := net.ParseIP(dest)
						_, d := r.DecideForFlow(123, ip, 53, ip.To4() == nil)
						if d.Allow == (proxy && only4 && net.ParseIP(custom).To4() == nil) {
							t.Fatal("wrong explicit DNS eligibility", custom, d)
						}
						if d.Allow && d.DnsServer != custom {
							t.Errorf("mobile=%v proxy=%v only4=%v custom=%s dst=%s actual=%s", mobile, proxy, only4, custom, dest, d.DnsServer)
						}
						if proxy && only4 && d.Allow && net.ParseIP(d.DnsServer).To4() == nil {
							t.Fatal("IPv6 proxy DNS")
						}
					}
					r.health.StopAll()
				}
			}
		}
	}
}

type closerSpy struct {
	closed atomic.Bool
}

func (c *closerSpy) Close() error {
	c.closed.Store(true)
	return nil
}

func TestExitSkipsStandbyCellular(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	defer r.health.StopAll()

	var mu sync.Mutex
	dialedKinds := map[NetKind]int{}
	r.recheckFactory = func(kind NetKind, p PhysicalNet) PhysicalDialer {
		mu.Lock()
		dialedKinds[kind]++
		mu.Unlock()
		return &loopbackPhysicalDialer{kind: kind, hasV4: p.HasV4, hasV6: p.HasV6}
	}

	applyAudit(r, PoliciesEnvelope{
		ProxyFeatureEnabled: true,
		ProxyIPv4Only:       true,
		ProxyNodes: []ProxyNodeConfig{
			{ID: "wifiNode", Host: "192.0.2.1", Port: 443, Protocol: "socks5"},
			{ID: "cellBackupNode", Host: "192.0.2.2", Port: 443, Protocol: "socks5"},
		},
		Rules: map[string]AppPolicyRule{
			"1001": {
				Policy:           PolicyWifiFirst,
				WifiOutbound:     OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"wifiNode"}},
				CellularOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"cellBackupNode"}},
			},
		},
	})
	wifiOb := &familyTraceRecorder{}
	cellOb := &familyTraceRecorder{}
	r.mu.Lock()
	r.outbounds["node:wifiNode"] = wifiOb
	r.outbounds["node:cellBackupNode"] = cellOb
	r.mu.Unlock()

	r.running.Store(true)
	defer func() { r.running.Store(false); r.syncExits() }()
	r.syncExits()

	deadline := time.Now().Add(500 * time.Millisecond)
	for time.Now().Before(deadline) {
		if wifiOb.v4.Load() > 0 {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	mu.Lock()
	cCount := dialedKinds[KindCellular]
	wCount := dialedKinds[KindWifi]
	mu.Unlock()
	t.Logf("INDEP1_SYNCEXITS_BACKUP_CELL: wifiFactory=%d cellFactory=%d wifiDials=%d cellBackupDials=%d",
		wCount, cCount, wifiOb.v4.Load(), cellOb.v4.Load())
	if cCount != 0 || cellOb.v4.Load() != 0 || wifiOb.v4.Load() == 0 {
		t.Fatalf("unexpected backup probe or missing primary")
	}
}

func TestKeepIPv4DomainConnection(t *testing.T) {
	r := NewRouter()
	ns := dualReadyNetworks() // Wifi Handle=1001, HasV4=true, HasV6=true
	r.UpdateNetworks(ns)
	defer r.health.StopAll()

	applyAudit(r, PoliciesEnvelope{
		ProxyFeatureEnabled: true,
		ProxyIPv4Only:       true,
		ProxyNodes:          []ProxyNodeConfig{{ID: "dom", Host: "proxy.example", Port: 443, Protocol: "socks5"}},
		Rules: map[string]AppPolicyRule{
			"1001": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"dom"}}},
		},
	})
	pol, dec := r.DecideForFlow(1001, net.ParseIP("198.51.100.1"), 443, false)
	if !dec.Allow {
		t.Fatalf("expected allow, got %+v", dec)
	}
	spy := &closerSpy{}
	cid, ok := r.TrackConnIfCurrent(1, 1001, dec, pol, "TCP", "198.51.100.1:443", spy)
	if !ok {
		t.Fatal("failed to track conn")
	}
	defer r.UntrackConn(cid)

	// Wi-Fi loses IPv6 on the SAME handle while IPv4 stays 100% up!
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)

	t.Logf("INDEP2_V4ONLY_PROXY_CLOSED_ON_V6_LOSS=%v", spy.closed.Load())
	if spy.closed.Load() {
		t.Fatalf("IPv4 proxy connection closed on unrelated IPv6 loss")
	}
}

func TestExplicitDNSFailureIsScopedToDNS(t *testing.T) {
	for _, proxy := range []bool{false, true} {
		r := NewRouter()
		ns := dualReadyNetworks()
		ns.Wifi.Dns = nil
		ns.Wifi.ExplicitDNS = true
		r.UpdateNetworks(ns)
		rule := AppPolicyRule{Policy: PolicyWifiOnly}
		if proxy {
			rule.WifiOutbound = auditRef("a")
		}
		env := auditEnv(rule)
		env.ExplicitProxyDNS = true
		applyAudit(r, env)
		_, dns := r.DecideForFlow(123, net.ParseIP("198.18.0.2"), 53, false)
		_, web := r.DecideForFlow(123, net.ParseIP("192.0.2.2"), 443, false)
		if dns.Allow || !web.Allow {
			t.Fatal(dns, web)
		}
		r.health.StopAll()
	}
}
func TestReplyAccountingAndSessionBoundary(t *testing.T) {
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	applyAudit(r, auditEnv(AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: auditRef("a")}))
	r.resetSession(9)
	_, d := r.decidePacket(9, "UDP", 123, net.ParseIP("192.0.2.1"), 443, false)
	r.transfer(123, d, 8, false)
	st := r.uidStats[123]
	if !d.Allow || st.WifiBytes != 8 || st.LastExit != "" {
		t.Fatal(d, st)
	}
	r.transfer(123, d, 12, true)
	r.transfer(123, d, 10, false)
	r.block(123, d, "proxy_udp_unsupported_fail_closed")
	if st.LastExit != "WIFI_PROXY" || st.LastExitAt == 0 || st.WifiBytes != 30 || st.LastBlockPort != 443 || st.LastBlockProto != "UDP" || st.BlockedFlows != 1 || st.LastBlockAt == 0 {
		t.Fatal(st)
	}
	r.decidePacket(9, "TCP", 123, net.ParseIP("2001:db8::7"), 8443, true)
	if !st.LastBlockIsV6 || st.LastBlockPort != 8443 || st.BlockedFlows != 2 || st.LastExit != "WIFI_PROXY" {
		t.Fatal(st)
	}
	applyAudit(r, auditEnv(AppPolicyRule{Policy: PolicyCellularOnly}))
	r.transfer(123, d, 11, true)
	if r.uidStats[123] != nil {
		t.Fatal("stale UID stats")
	}
	_, d = r.decidePacket(9, "TCP", 123, net.ParseIP("192.0.2.2"), 443, false)
	r.transfer(123, d, 15, true)
	r.resetSession(10)
	r.transfer(123, d, 11, true)
	r.block(123, d, "stale")
	if len(r.uidStats) != 0 || r.cellularBytes.Load() != 0 || r.blockedFlows.Load() != 0 {
		t.Fatal("stale stack stats")
	}
}
func TestRestrictedGroupWillNotRoam(t *testing.T) {
	for _, pol := range []int{PolicyWifiFirst, PolicyCellularFirst} {
		r := NewRouter()
		r.UpdateNetworks(dualReadyNetworks())
		rule := AppPolicyRule{Policy: pol}
		if pol == PolicyWifiFirst {
			rule.WifiOutbound = auditRef("b")
		} else {
			rule.CellularOutbound = auditRef("b")
		}
		applyAudit(r, auditEnv(rule))
		ageBinding(r)
		if _, d := r.Decide(123, false); d.Allow {
			t.Fatal(d)
		}
		r.health.StopAll()
	}
}
func TestIncompatibleLegacyProbe(t *testing.T) {
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	env := auditEnv(AppPolicyRule{Policy: PolicyWifiFirst, WifiOutbound: auditRef("a")})
	env.ProbeURL = "https://[2001:db8::1]/"
	applyAudit(r, env)
	for range 3 {
		r.health.ReportProxyFailure(KindWifi, "a", &loopbackPhysicalDialer{kind: KindWifi, hasV4: true}, r.outbounds["node:a"], "proxy_transport", nil)
	}
	entry := r.health.entries[PathHealthKey{KindWifi, "a"}]
	if entry == nil || entry.probing || entry.lastError != "probe_ipv6_disabled" || !entry.confirmedAt.IsZero() {
		t.Fatal(entry)
	}
}

type mixedRecoveryProbe struct {
	id         string
	probeCount atomic.Int32
	failProbe  atomic.Bool
}

func (o *mixedRecoveryProbe) ID() string        { return "node:" + o.id }
func (o *mixedRecoveryProbe) Protocol() string  { return "socks5" }
func (o *mixedRecoveryProbe) SupportsUDP() bool { return true }
func (o *mixedRecoveryProbe) DialTCP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return nil, errors.New("unused")
}
func (o *mixedRecoveryProbe) DialUDP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return nil, errors.New("unused")
}
func (o *mixedRecoveryProbe) Probe(context.Context, PhysicalDialer) error {
	o.probeCount.Add(1)
	if o.failProbe.Load() {
		return errors.New("simulated proxy outage")
	}
	return nil
}
func (o *mixedRecoveryProbe) Close() error { return nil }

func TestMixedBoundGroupRecovery(t *testing.T) {
	cases := []struct {
		name      string
		autoGroup bool
		nodeIDs   []string
	}{
		{name: "URLTest_v4_then_v6", autoGroup: true, nodeIDs: []string{"v4", "v6"}},
		{name: "URLTest_v6_then_v4", autoGroup: true, nodeIDs: []string{"v6", "v4"}},
		{name: "Failover_v6_then_v4", autoGroup: false, nodeIDs: []string{"v6", "v4"}},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			r := NewRouter()
			defer r.health.StopAll()
			// Speed up monitor timers for deterministic verification.
			r.health.backoffSteps = []int{1}
			r.health.stabilizeDuration = 10 * time.Millisecond

			r.UpdateNetworks(dualReadyNetworks())
			allow := true
			env := PoliciesEnvelope{
				ProxyFeatureEnabled: true,
				ProxyIPv4Only:       true,
				FallbackWaitSec:     300,
				ProxyNodes: []ProxyNodeConfig{
					{ID: "v4", Protocol: "socks5", Host: "192.0.2.10", Port: 1080},
					{ID: "v6", Protocol: "socks5", Host: "2001:db8::10", Port: 1080},
				},
				Rules: map[string]AppPolicyRule{
					"123": {
						Policy: PolicyWifiFirst,
						WifiOutbound: OutboundRef{
							Type:      OutboundTypeProxy,
							NodeIDs:   tc.nodeIDs,
							Binding:   "group:mixed1",
							AutoGroup: tc.autoGroup,
						},
						CellularOutbound:       OutboundRef{Type: OutboundTypeDirect},
						FallbackOnProxyFailure: &allow,
					},
				},
			}
			applyAudit(r, env)
			ageBinding(r)

			v4Ob := &mixedRecoveryProbe{id: "v4"}
			v4Ob.failProbe.Store(true)
			r.mu.Lock()
			r.outbounds["node:v4"] = v4Ob
			r.mu.Unlock()

			// Generate initial traffic so the group is actively demanded (not idle).
			_, initDec := r.DecideForFlow(123, net.ParseIP("198.51.100.1"), 443, false)
			if !initDec.Allow || initDec.NodeID != "v4" {
				t.Fatalf("expected initial route via v4, got %+v", initDec)
			}

			phys := &loopbackPhysicalDialer{kind: KindWifi, handle: 1001, hasV4: true, hasV6: true}
			provider := func(k NetKind) (PhysicalDialer, bool) { return phys, true }

			// Two passive failures trigger real confirm probe -> v4 transitions to UNHEALTHY.
			r.health.ReportProxyFailure(KindWifi, "v4", phys, v4Ob, "proxy_transport", provider)
			r.health.ReportProxyFailure(KindWifi, "v4", phys, v4Ob, "proxy_transport", provider)

			deadline := time.Now().Add(2 * time.Second)
			for time.Now().Before(deadline) {
				r.health.mu.Lock()
				e := r.health.entries[PathHealthKey{KindWifi, "v4"}]
				unhealthy := e != nil && e.state == HealthUnhealthy
				r.health.mu.Unlock()
				if unhealthy {
					break
				}
				time.Sleep(5 * time.Millisecond)
			}

			// Simulate continuous app traffic after outage (calls noteDemand) and age failedSince past fallbackWait.
			r.health.mu.Lock()
			e := r.health.entries[PathHealthKey{KindWifi, "v4"}]
			if e == nil || e.state != HealthUnhealthy {
				r.health.mu.Unlock()
				t.Fatalf("expected v4 UNHEALTHY, got %+v", e)
			}
			e.failedSince = time.Now().Add(-10 * time.Minute)
			e.confirmedAt = e.failedSince

			queued := e.paused == nil && e.recoverCancel != nil
			r.health.mu.Unlock()
			if !queued {
				t.Fatal("eligible member not scheduled for recovery")
			}
			ip := net.ParseIP("198.51.100.2")
			await := func(recovered bool) {
				t.Helper()
				end := time.Now().Add(5 * time.Second)
				for {
					_, d := r.DecideForFlow(123, ip, 443, false)
					r.health.mu.Lock()
					state := e.state
					r.health.mu.Unlock()
					if recovered && state == HealthHealthy && d.Allow && d.Kind == KindWifi && d.NodeID == "v4" {
						return
					}
					if !recovered && d.Allow && d.Kind == KindCellular && v4Ob.probeCount.Load() >= 2 {
						return
					}
					if time.Now().After(end) {
						t.Fatalf("want recovered=%v, state=%v probes=%d decision=%+v", recovered, state, v4Ob.probeCount.Load(), d)
					}
					time.Sleep(10 * time.Millisecond)
				}
			}
			await(false)
			v4Ob.failProbe.Store(false)
			await(true)
		})
	}
}
