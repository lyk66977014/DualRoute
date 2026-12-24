package main

import (
	"context"
	"encoding/json"
	"io"
	"strings"
	"testing"
	"time"
)

func lifetimeRouter(ids []string, kind NetKind) (*Router, PoliciesEnvelope) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	ref := OutboundRef{Type: OutboundTypeProxy, NodeIDs: ids, Binding: "group:g"}
	rule := AppPolicyRule{Policy: PolicyWifiFirst, WifiOutbound: ref}
	if kind == KindCellular {
		rule = AppPolicyRule{Policy: PolicyCellularFirst, CellularOutbound: ref}
	}
	env := PoliciesEnvelope{FallbackWaitSec: 300, ProxyFeatureEnabled: true, Rules: map[string]AppPolicyRule{"123": rule},
		ProbeEpoch: 10, ProxyNodes: []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: 1234}}}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	return r, env
}

func ageBinding(r *Router) {
	rule := r.rules[123]
	rule.WifiOutbound.boundAt = time.Now().Add(-6 * time.Minute)
	rule.CellularOutbound.boundAt = rule.WifiOutbound.boundAt
	r.rules[123] = rule
}
func TestBoundOutageClock(t *testing.T) {
	for _, k := range []NetKind{KindWifi, KindCellular} {
		for _, ids := range [][]string{nil, {"a"}} {
			r, env := lifetimeRouter(ids, k)
			defer r.health.StopAll()
			e := r.health.getOrCreateLocked(PathHealthKey{k, "a"})
			e.state = HealthUnhealthy
			e.failedSince = time.Now().Add(-8 * time.Minute)
			e.confirmedAt = time.Now()
			if _, d := r.Decide(123, false); d.Allow {
				t.Fatal("fresh binding escaped", d)
			}
			ageBinding(r)
			env.Rules["124"] = env.Rules["123"]
			raw, _ := json.Marshal(env)
			r.UpdatePoliciesJSON(string(raw))
			if _, d := r.Decide(124, false); d.Allow {
				t.Fatal("inherited another UID's outage", d)
			}
			if _, d := r.Decide(123, false); !d.Allow || d.Kind == k {
				t.Fatal("old binding lost eligibility", d)
			}
			rule := env.Rules["123"]
			no := false
			rule.FallbackOnProxyFailure = &no
			env.Rules["123"] = rule
			raw, _ = json.Marshal(env)
			r.UpdatePoliciesJSON(string(raw))
			ageBinding(r)
			if _, d := r.Decide(123, false); d.Allow {
				t.Fatal("fallback forbidden", d)
			}
		}
	}
}
func TestRetireRoutes(t *testing.T) {
	for _, k := range []NetKind{KindWifi, KindCellular} {
		for _, lost := range []bool{false, true} {
			r, _ := lifetimeRouter([]string{"a"}, k)
			defer r.health.StopAll()
			ageBinding(r)
			e := r.health.getOrCreateLocked(PathHealthKey{k, "a"})
			if !lost {
				e.state = HealthRecovering
				e.failedSince = time.Now().Add(-7 * time.Minute)
				e.confirmedAt = time.Now()
			}
			p, d := r.Decide(123, false)
			if !d.Allow || (d.Kind == k) != lost {
				t.Fatal("wrong initial route", d)
			}
			ctx, id, ok := r.BeginFlowDial(context.Background(), 123, p, d, "TCP", "local")
			if !ok {
				t.Fatal("dial rejected")
			}
			_, ok = r.TrackConnIfCurrent(1, 123, d, p, "UDP", "local", io.NopCloser(strings.NewReader("")))
			if !ok {
				t.Fatal("registration rejected")
			}
			if lost {
				ns := dualReadyNetworks()
				if k == KindWifi {
					ns.Wifi = PhysicalNet{}
				} else {
					ns.Cellular = PhysicalNet{}
				}
				r.UpdateNetworks(ns)
			} else {
				e.state = HealthHealthy
				r.disableRecoveryReset = true
				r.ResetConnectionsForNodeRecovery(k, "a")
				if ctx.Err() != nil {
					t.Fatal("reset disabled")
				}
				r.disableRecoveryReset = false
				r.ResetConnectionsForNodeRecovery(k, "a")
			}
			if ctx.Err() == nil || r.TrackedConnCountForStack(1) != 0 {
				t.Fatal("old flow not retired")
			}
			r.EndFlowDial(id)
			if _, _, ok := r.BeginFlowDial(context.Background(), 123, p, d, "TCP", "local"); ok {
				t.Fatal("old decision accepted")
			}
			if _, ok := r.TrackConnIfCurrent(1, 123, d, p, "UDP", "local", io.NopCloser(strings.NewReader(""))); ok {
				t.Fatal("late return accepted")
			}
			if _, next := r.Decide(123, false); !next.Allow || next.Kind == d.Kind {
				t.Fatal("reconnect failed", next)
			}
		}
	}
}
func TestGroupTrafficIsScoped(t *testing.T) {
	r, _ := lifetimeRouter([]string{"a"}, KindWifi)
	_, d := r.Decide(123, false)
	var stats EngineStats
	if err := json.Unmarshal([]byte(r.StatsJSON()), &stats); err != nil || stats.GroupActivity["WIFI:group:g"] != 1 || len(stats.GroupActivity) != 1 {
		t.Fatal("activity", stats.GroupActivity, err, d)
	}
}
