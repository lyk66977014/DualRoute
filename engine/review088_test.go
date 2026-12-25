package main

import (
	"context"
	"encoding/json"
	"github.com/miekg/dns"
	"net"
	"testing"
)

func TestRegisteredFallbackDuringRecheck(t *testing.T) {
	for _, kind := range []NetKind{KindWifi, KindCellular} {
		for _, allow := range []bool{false, true} {
			for _, reset := range []bool{false, true} {
				r, env := lifetimeRouter([]string{"a"}, kind)
				defer r.health.StopAll()
				r.recheckFactory = func(k NetKind, p PhysicalNet) PhysicalDialer { return &noopPhysDialer{kind: k, handle: p.Handle} }
				rule := env.Rules["123"]
				rule.FallbackOnProxyFailure = &allow
				env.Rules["123"] = rule
				env.ResetFallbackOnRecovery = &reset
				applyAudit(r, env)
				ns := dualReadyNetworks()
				if kind == KindWifi {
					ns.Wifi = PhysicalNet{}
				} else {
					ns.Cellular = PhysicalNet{}
				}
				r.UpdateNetworks(ns)
				p, d := r.Decide(123, false)
				old := &mockCloser{}
				if !d.Allow || d.Kind == kind {
					t.Fatal(d)
				}
				r.TrackConnIfCurrent(1, 123, d, p, "TCP", "test", old)
				ctx, _, _ := r.beginStackDial(1, context.Background(), 123, p, d, "UDP", "test")
				r.UpdateNetworks(dualReadyNetworks())
				r.ResetFallbackForRecoveredKind(kind)
				if _, next := r.Decide(123, false); next.Allow || old.closed == allow || ctx.Err() == nil || r.decisionCurrent(123, d) {
					t.Fatal(kind, allow, reset, next, old.closed)
				}
				r.health.mu.Lock()
				r.health.entries[PathHealthKey{kind, "a"}].state = HealthHealthy
				r.health.mu.Unlock()
				r.ResetFallbackForRecoveredKind(kind)
				if old.closed != (reset || !allow) {
					t.Fatal("reset preference", kind, allow, reset)
				}
			}
		}
	}
}
func TestGainOnlyAndLANResolver(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	defer r.health.StopAll()
	env.ProxyNodes[0].Host = "proxy.example"
	env.LanBypass = true
	env.Rules["234"] = AppPolicyRule{Policy: PolicyCellularFirst}
	ns := dualReadyNetworks()
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)
	applyAudit(r, env)
	r.recheckFactory = func(k NetKind, p PhysicalNet) PhysicalDialer { return &noopPhysDialer{kind: k, handle: p.Handle} }
	_, before := r.Decide(123, false)
	ns.Wifi.HasV6 = true
	r.UpdateNetworks(ns)
	if _, after := r.Decide(123, false); !before.Allow || !after.Allow || !r.decisionCurrent(123, before) {
		t.Fatal(before, after)
	}
	for _, port := range []int{53, 853, 80} {
		for _, uid := range []int{123, 234} {
			_, d := r.DecideForFlow(uid, net.ParseIP("192.168.1.1"), port, false)
			if !d.Allow || d.IsLanBypass != (port == 80) || port != 80 && (uid == 123 && d.NodeID != "a" || uid == 234 && d.Kind != KindCellular) {
				t.Fatal(port, uid, d)
			}
		}
	}
}
func TestMeasurementNeverMutatesLiveHealth(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	defer r.health.StopAll()
	p, d := r.Decide(123, false)
	old := &mockCloser{}
	r.TrackConnIfCurrent(1, 123, d, p, "TCP", "test", old)
	r.probeCatalog(catalogProbe{Manual: true, Epoch: env.ProbeEpoch, Nodes: env.ProxyNodes}, func(k NetKind, p PhysicalNet) PhysicalDialer { return &noopPhysDialer{kind: k, handle: p.Handle} })
	if len(r.manualResults) == 0 || old.closed || !r.health.IsHealthy(KindWifi, "a") || !r.decisionCurrent(123, d) {
		t.Fatal("manual measurement affected routing")
	}
}
func TestUDPSizePerClient(t *testing.T) {
	for _, size := range []uint16{0, 512, 1232, 4096} {
		var q, a dns.Msg
		q.SetQuestion("large.example.", dns.TypeA)
		if size > 0 {
			q.SetEdns0(size, false)
		}
		a.SetReply(&q)
		for i := 0; i < 25; i++ {
			a.Answer = append(a.Answer, &dns.A{Hdr: dns.RR_Header{Name: q.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: 24}, A: net.IPv4(192, 0, 2, 1)})
		}
		query, _ := q.Pack()
		answer, _ := a.Pack()
		var reply dns.Msg
		if err := reply.Unpack(fitUDPResponse(query, answer)); err != nil || reply.Truncated != (size < 1000) || reply.Id != q.Id || reply.Question[0] != q.Question[0] {
			t.Fatal(size, err, len(answer))
		}
	}
}

func TestStatsJSONSupplementary(t *testing.T) {
	const raw = "节点🇬🇧🔐"
	b, _ := json.Marshal(raw)
	s := jniSafeJSON(string(b))
	var back string
	if s == string(b) || json.Unmarshal([]byte(s), &back) != nil || back != raw {
		t.Fatal("JNI text corruption")
	}
}
