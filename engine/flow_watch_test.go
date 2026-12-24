package main

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"sync/atomic"
	"testing"
	"time"
)

type watchProbe struct {
	Outbound
	count atomic.Int32
}

func (ob *watchProbe) Probe(ctx context.Context, phys PhysicalDialer) error {
	ob.count.Add(1)
	return context.DeadlineExceeded
}

func TestObserverLifecycle(t *testing.T) {
	for _, mode := range []string{"silent", "response", "cancel", "early_close", "new_network", "idle", "reset", "eof", "one_reset"} {
		t.Run(mode, func(t *testing.T) {
			r := NewRouter()
			defer r.health.StopAll()
			ns := dualReadyNetworks()
			r.UpdateNetworks(ns)
			p := &loopbackPhysicalDialer{kind: KindWifi, handle: ns.Wifi.Handle, hasV4: true}
			ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
			r.outbounds["node:a"] = ob
			d := RouteDecision{Kind: KindWifi, Handle: p.handle, OutboundID: "node:a", NodeID: "a"}
			provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
			var watches []*flowWatch
			for i := 0; i < 2; i++ {
				w := r.watch(context.Background(), 123, d, p, ob, provider)
				watches = append(watches, w)
				if mode != "idle" {
					w.sentRequest(35 * time.Millisecond)
				}
				switch mode {
				case "reset", "eof", "one_reset":
					w.response()
					err := errors.New("connection reset by peer")
					if mode == "eof" || (mode == "one_reset" && i == 0) {
						err = io.EOF
					}
					w.transportError(err, "read")
					w.transportError(err, "read")
				case "response":
					w.response()
				case "cancel":
					w.close()
				case "early_close":
					w.fail("closed", true)
					w.fail("duplicate", true)
				}
			}
			if mode == "new_network" {
				ns.Wifi.Handle++
				r.UpdateNetworks(ns)
			}
			time.Sleep(100 * time.Millisecond)
			for _, w := range watches {
				w.close()
				if w.timer != nil {
					t.Fatal("retained timer")
				}
			}
			want := int32(0)
			if mode == "silent" || mode == "early_close" || mode == "reset" {
				want = 1
			}
			if ob.count.Load() != want || r.health.IsHealthy(KindWifi, "a") != (want == 0) {
				t.Fatalf("probes=%d want %d", ob.count.Load(), want)
			}
			t.Logf("confirmation probes=%d timers retained=0", want)
		})
	}
}
func TestOutageWaitAndLatestMember(t *testing.T) {
	for _, kind := range []NetKind{KindWifi, KindCellular} {
		r := NewRouter()
		ns := dualReadyNetworks()
		r.UpdateNetworks(ns)
		ref := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a", "b"}}
		rule := AppPolicyRule{Policy: PolicyWifiFirst, WifiOutbound: ref}
		if kind == KindCellular {
			rule = AppPolicyRule{Policy: PolicyCellularFirst, CellularOutbound: ref}
		}
		env := PoliciesEnvelope{FallbackWaitSec: 300, ProxyFeatureEnabled: true, Rules: map[string]AppPolicyRule{"123": rule},
			ProxyNodes: []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: 1234}, {ID: "b", Protocol: "socks5", Host: "127.0.0.1", Port: 1235}}}
		raw, _ := json.Marshal(env)
		r.UpdatePoliciesJSON(string(raw))
		now := time.Now()
		// Model an already bound UID before injecting backdated member failures.
		installed := r.rules[123]
		installed.WifiOutbound.boundAt = now.Add(-11 * time.Minute)
		installed.CellularOutbound.boundAt = now.Add(-11 * time.Minute)
		r.rules[123] = installed
		mark := func(id string, start, checked time.Duration) {
			e := r.health.getOrCreateLocked(PathHealthKey{kind, id})
			e.state = HealthUnhealthy
			e.failedSince = now.Add(start)
			e.confirmedAt = now.Add(checked)
		}
		mark("a", -10*time.Minute, 0)
		if _, d := r.Decide(123, false); d.NodeID != "b" {
			t.Fatal("group did not stay local", d)
		}
		mark("b", -time.Minute, 0)
		if _, d := r.Decide(123, false); d.Allow || d.Reason != "proxy_fallback_wait" {
			t.Fatal("early roam", d)
		}
		mark("b", -6*time.Minute, -2*time.Minute)
		if _, d := r.Decide(123, false); d.Allow {
			t.Fatal("no final failure", d)
		}
		mark("b", -6*time.Minute, 0)
		if _, d := r.Decide(123, false); !d.Allow || d.Kind == kind {
			t.Fatal("expected authorized fallback", d)
		}
		mark("b", -time.Second, 0)
		if kind == KindWifi {
			ns.Wifi = PhysicalNet{}
		} else {
			ns.Cellular = PhysicalNet{}
		}
		r.UpdateNetworks(ns)
		if _, d := r.Decide(123, false); !d.Allow || d.Kind == kind {
			t.Fatal("physical down", d)
		}
	}
}
func TestCatalogMeasurementDoesNotPoisonBinding(t *testing.T) {
	m := NewPathHealthMonitor(nil, nil)
	k := PathHealthKey{KindWifi, "n"}
	m.ProbeNode(k.Kind, k.NodeID, &loopbackPhysicalDialer{kind: k.Kind, handle: 1}, &failingOutbound{id: "n"}, nil, false)
	if m.IsHealthy(k.Kind, k.NodeID) {
		t.Fatal("expected recorded failure")
	}
	configs := map[string]ProxyNodeConfig{"n": {ID: "n"}}
	m.pruneBindings(map[PathHealthKey]bool{k: true}, map[string]bool{"n": true}, configs, configs, false)
	if !m.IsHealthy(k.Kind, k.NodeID) {
		t.Fatal("unbound measurement blocked traffic")
	}
}

// The first response alone cannot authorize a return to the preferred route.
type recoverySequence struct {
	Outbound
	calls chan time.Time
	count atomic.Int32
}

func (o *recoverySequence) Probe(ctx context.Context, p PhysicalDialer) error {
	n := o.count.Add(1)
	o.calls <- time.Now()
	if n == 2 {
		return context.DeadlineExceeded
	}
	return nil
}
func TestRecoveryNeedsTwoStableResponses(t *testing.T) {
	restored := make(chan struct{}, 2)
	m := NewPathHealthMonitor(nil, func(NetKind, string) { restored <- struct{}{} })
	defer m.StopAll()
	m.backoffSteps = []int{0}
	if m.stabilizeDuration != 3*time.Second {
		t.Fatal("expected 3 seconds")
	}
	k := PathHealthKey{KindWifi, "n"}
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: 1}
	ob := &recoverySequence{Outbound: &failingOutbound{id: "n"}, calls: make(chan time.Time, 6)}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	m.entries[k] = &healthEntry{state: HealthUnhealthy, recoverCancel: cancel}
	m.mu.Lock()
	m.scheduleLocked(&scheduledRecovery{ctx: ctx, key: k, ob: ob, entry: m.entries[k], provider: func(NetKind) (PhysicalDialer, bool) { return p, true }})
	m.mu.Unlock()
	var times [4]time.Time
	for i := range times {
		select {
		case times[i] = <-ob.calls:
		case <-time.After(5 * time.Second):
			t.Fatal("no probe", i)
		}
		if i < 3 && m.IsHealthy(k.Kind, k.NodeID) {
			t.Fatal("premature recovery", i)
		}
	}
	select {
	case <-restored:
	case <-time.After(time.Second):
		t.Fatal("did not recover")
	}
	for _, i := range []int{1, 3} {
		elapsed := times[i].Sub(times[i-1])
		if elapsed < 3*time.Second {
			t.Fatal("unstable", elapsed)
		}
		t.Logf("probe pair %d: %s", i/2+1, elapsed)
	}
	if !m.IsHealthy(k.Kind, k.NodeID) || ob.count.Load() != 4 {
		t.Fatal("unexpected recovery")
	}
}
func BenchmarkWatchLifecycle(b *testing.B) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle}
	ob := &failingOutbound{id: "n"}
	r.outbounds["node:n"] = ob
	d := RouteDecision{Kind: KindWifi, Handle: p.handle, NodeID: "n", OutboundID: "node:n"}
	b.ReportAllocs()
	for b.Loop() {
		w := r.watch(context.Background(), 1, d, p, ob, nil)
		w.sentRequest(15 * time.Second)
		w.response()
		w.close()
	}
}
