package main

import (
	"context"
	"testing"
	"time"
)

func familyRouter(t *testing.T, kind NetKind, host string) (*Router, PoliciesEnvelope) {
	t.Helper()
	r, env := lifetimeRouter([]string{"a"}, kind)
	r.recheckFactory = func(kind NetKind, p PhysicalNet) PhysicalDialer {
		return &loopbackPhysicalDialer{kind: kind, handle: p.Handle, hasV4: p.HasV4}
	}
	env.ProxyNodes[0].Host = host
	applyAudit(r, env)
	ageBinding(r)
	t.Cleanup(func() { r.health.StopAll(); r.CloseAllConns() })
	return r, env
}

func TestPeerFamilyLossClock(t *testing.T) {
	for _, kind := range []NetKind{KindWifi, KindCellular} {
		for _, v6 := range []bool{true, false} {
			host := "192.0.2.1"
			if v6 {
				host = "[2001:db8::1]"
			}
			r, env := familyRouter(t, kind, host)
			if _, d := r.Decide(123, false); !d.Allow || d.Kind != kind {
				t.Fatal("initial", d)
			}
			ns := dualReadyNetworks()
			p := &ns.Wifi
			if kind == KindCellular {
				p = &ns.Cellular
			}
			if v6 {
				p.HasV6 = false
			} else {
				p.HasV4 = false
			}
			start := time.Now()
			r.UpdateNetworks(ns)
			if _, d := r.Decide(123, false); d.Allow || d.Reason != "proxy_fallback_wait" {
				t.Fatal("premature fallback", kind, v6, d)
			}
			key := PathHealthKey{kind, "a"}
			entry := r.health.entries[key]
			if entry == nil || !entry.familyDown || entry.failedSince.Before(start) || entry.recoverCancel != nil {
				t.Fatal("missing loss timestamp or impossible probe")
			}
			entry.failedSince = time.Now().Add(-6 * time.Minute)
			r.UpdateNetworks(ns)
			if _, d := r.Decide(123, false); !d.Allow || d.Kind == kind {
				t.Fatal("fallback after full wait", kind, v6, d)
			}
			env.Rules["124"] = env.Rules["123"]
			applyAudit(r, env)
			if _, d := r.Decide(124, false); d.Allow {
				t.Fatal("fresh UID inherited outage")
			}
			if _, d := r.Decide(123, false); !d.Allow || d.Kind == kind {
				t.Fatal("old outage forgotten", d)
			}
			r.UpdateNetworks(dualReadyNetworks())
			if _, d := r.Decide(123, false); d.Allow {
				t.Fatal("reused stale outage after return")
			}
			if r.health.entries[key] == entry || r.health.IsHealthy(kind, "a") {
				t.Fatal("unverified return")
			}
		}
	}
}

func TestPeerFamilyUnrelatedChangePreservesFlow(t *testing.T) {
	for _, kind := range []NetKind{KindWifi, KindCellular} {
		for _, v6 := range []bool{true, false} {
			host := "192.0.2.1"
			if v6 {
				host = "2001:db8::1"
			}
			r, _ := familyRouter(t, kind, host)
			key := PathHealthKey{kind, "a"}
			e := r.health.getOrCreateLocked(key)
			e.state = HealthHealthy
			policy, d := r.Decide(123, !v6)
			c := &mockCloser{}
			if _, ok := r.TrackConnIfCurrent(1, 123, d, policy, "TCP", "test", c); !ok {
				t.Fatal("track")
			}
			ctx, id, ok := r.BeginFlowDial(context.Background(), 123, policy, d, "TCP", "test")
			if !ok {
				t.Fatal("dial")
			}
			ns := dualReadyNetworks()
			p := &ns.Wifi
			if kind == KindCellular {
				p = &ns.Cellular
			}
			if v6 {
				p.HasV4 = false
			} else {
				p.HasV6 = false
			}
			for _, change := range []NetworkState{ns, dualReadyNetworks()} {
				r.UpdateNetworks(change)
				_, next := r.Decide(123, !v6)
				if ctx.Err() != nil || c.closed || !next.Allow || next.Kind != kind || next.NodeID != "a" || r.health.entries[key] != e || e.recoverCancel != nil {
					t.Fatal("unrelated family disrupted proxy", kind, v6, next)
				}
			}
			r.EndFlowDial(id)
		}
	}
}

func TestPeerFamilyGroupAndStrict(t *testing.T) {
	r, env := familyRouter(t, KindWifi, "2001:db8::1")
	rule := env.Rules["123"]
	rule.WifiOutbound.NodeIDs = []string{"a", "b"}
	rule.WifiOutbound.AutoGroup = true
	env.Rules["123"] = rule
	env.ProxyNodes = append(env.ProxyNodes, ProxyNodeConfig{ID: "b", Protocol: "socks5", Host: "192.0.2.1", Port: 1234})
	applyAudit(r, env)
	ageBinding(r)
	ns := dualReadyNetworks()
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)
	if _, d := r.Decide(123, false); !d.Allow || d.NodeID != "b" {
		t.Fatal("usable sibling ignored", d)
	}
	m := r.health
	k := PathHealthKey{KindWifi, "b"}
	e := m.getOrCreateLocked(k)
	e.state = HealthUnhealthy
	e.failedSince = time.Now().Add(-time.Hour)
	e.confirmedAt = time.Now()
	if !m.needsRecoveryLocked(k) {
		t.Fatal("absent family suppressed sibling recovery")
	}
	if _, d := r.Decide(123, false); d.Allow {
		t.Fatal("must wait from last usable member loss")
	}
	m.entries[PathHealthKey{KindWifi, "a"}].failedSince = time.Now().Add(-6 * time.Minute)
	if _, d := r.Decide(123, false); !d.Allow || d.Kind != KindCellular {
		t.Fatal("confirmed outage", d)
	}
	no := false
	rule.FallbackOnProxyFailure = &no
	rule.WifiOutbound.NodeIDs = []string{"a"}
	for _, policy := range []int{PolicyWifiFirst, PolicyWifiOnly} {
		rule.Policy = policy
		env.Rules["123"] = rule
		applyAudit(r, env)
		ageBinding(r)
		if _, d := r.Decide(123, false); d.Allow {
			t.Fatal("forbidden fallback", d)
		}
	}
}

func TestPeerFamilyPhysicalLossAndReturn(t *testing.T) {
	r, _ := familyRouter(t, KindWifi, "2001:db8::a")
	ns := dualReadyNetworks()
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)
	key := PathHealthKey{KindWifi, "a"}
	r.health.entries[key].failedSince = time.Now().Add(-time.Hour)
	ns.Wifi.HasV4 = false
	r.UpdateNetworks(ns)
	if _, d := r.Decide(123, false); !d.Allow || d.Kind != KindCellular {
		t.Fatal("physical link loss must follow base policy", d)
	}
	ns.Wifi.HasV4 = true
	r.UpdateNetworks(ns)
	if _, d := r.Decide(123, false); d.Allow || d.Reason != "proxy_fallback_wait" {
		t.Fatal("reused pre-disconnect failure", d)
	}
}

func TestPeerFamilyPreservesPriorFailure(t *testing.T) {
	r, _ := familyRouter(t, KindWifi, "192.0.2.1")
	k := PathHealthKey{KindWifi, "a"}
	e := r.health.getOrCreateLocked(k)
	e.state = HealthUnhealthy
	e.failedSince = time.Now().Add(-time.Hour)
	e.confirmedAt = time.Now()
	ns := dualReadyNetworks()
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)
	if _, d := r.Decide(123, false); !d.Allow || d.Kind != KindCellular || r.health.entries[k] != e {
		t.Fatal("unrelated change erased previous confirmed failure", d)
	}
}
