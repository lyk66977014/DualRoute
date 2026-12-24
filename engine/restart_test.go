package main

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"testing"
	"time"
)

func TestRestartHandshakeCancellation(t *testing.T) {
	for _, mode := range []string{"socks5", "udp", "http"} {
		t.Run(mode, func(t *testing.T) {
			l, err := net.Listen("tcp4", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer l.Close()
			r, _ := lifetimeRouter([]string{"a"}, KindWifi)
			cfg := ProxyNodeConfig{ID: "a", Host: "127.0.0.1", Port: l.Addr().(*net.TCPAddr).Port, UdpEnabled: true}
			var ob Outbound = NewSocks5Outbound(cfg)
			if mode == "http" {
				ob = NewHttpConnectOutbound(cfg)
			}
			p, d := r.Decide(123, false)
			c, id, ok := r.beginStackDial(8, context.Background(), 123, p, d, "TCP", "local")
			if !ok {
				t.Fatal("initial dial rejected")
			}
			defer r.EndFlowDial(id)
			done := make(chan error, 1)
			go func() {
				phys := &loopbackPhysicalDialer{kind: KindWifi, handle: d.Handle, hasV4: true}
				target := TargetAddr{IP: net.IPv4(192, 0, 2, 12), Port: 443}
				dial := ob.DialTCP
				if mode == "udp" {
					dial = ob.DialUDP
				}
				conn, err := dial(c, phys, target)
				if conn != nil {
					conn.Close()
				}
				done <- err
			}()
			l.(*net.TCPListener).SetDeadline(time.Now().Add(2 * time.Second))
			conn, err := l.Accept()
			if err != nil {
				t.Fatal(err)
			}
			defer conn.Close()
			conn.SetDeadline(time.Now().Add(2 * time.Second))
			if _, err = io.ReadFull(conn, make([]byte, 3)); err != nil {
				t.Fatal(err)
			}
			if mode == "udp" {
				r.ResetByPath(d.PathKey)
			} else {
				r.CloseConnsForStack(8)
			}
			if c.Err() == nil {
				t.Fatal("old handshake not canceled")
			}
			select {
			case err := <-done:
				if err == nil {
					t.Fatal("handshake succeeded after cancellation")
				}
			case <-time.After(time.Second):
				t.Fatal("blocked handshake")
			}
			if mode != "http" {
				conn.Write([]byte{5, 0})
				if n, _ := conn.Read(make([]byte, 10)); n != 0 {
					t.Fatal("post-cancel SOCKS command", n)
				}
			}
		})
	}
}

func TestRestartRetiredStack(t *testing.T) {
	r, _ := lifetimeRouter([]string{"a"}, KindWifi)
	p, d := r.Decide(123, false)
	_, id, ok := r.beginStackDial(8, context.Background(), 123, p, d, "TCP", "local")
	if !ok {
		t.Fatal("dial rejected")
	}
	r.EndFlowDial(id)
	r.CloseConnsForStack(8)
	if _, _, ok := r.beginStackDial(8, context.Background(), 123, p, d, "TCP", "local"); ok {
		t.Fatal("old stack dialed")
	}
	old := &mockCloser{}
	if _, ok := r.TrackConnIfCurrent(8, 123, d, p, "TCP", "local", old); ok || !old.closed {
		t.Fatal("late registration")
	}
	fresh := &mockCloser{}
	if _, ok := r.TrackConnIfCurrent(9, 123, d, p, "TCP", "local", fresh); !ok || fresh.closed {
		t.Fatal("new stack disturbed")
	}
	r.CloseAllConns()
}
func TestRestartSameRulesInvalidateOldWork(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	p, d := r.Decide(123, false)
	old := &mockCloser{}
	r.TrackConnIfCurrent(1, 123, d, p, "TCP", "local", old)
	ctx, _, _ := r.beginStackDial(1, context.Background(), 123, p, d, "UDP", "local")
	r.CloseConnsForStack(1)
	r.CloseAllConns()
	r.UpdatePoliciesJSON("{}")
	env.ProbeEpoch++
	env.FallbackWaitSec = 600
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	if !old.closed || ctx.Err() == nil || r.decisionCurrent(123, d) || r.health.fallbackWait != 10*time.Minute {
		t.Fatal("old state survived reload")
	}
}
func TestRestartIllegalFallback(t *testing.T) {
	for _, kind := range []NetKind{KindWifi, KindCellular} {
		for _, allow := range []bool{true, false} {
			for _, reset := range []bool{true, false} {
				r, env := lifetimeRouter(nil, kind)
				rule := env.Rules["123"]
				rule.FallbackOnProxyFailure = &allow
				env.Rules["123"] = rule
				env.ResetFallbackOnRecovery = &reset
				raw, _ := json.Marshal(env)
				r.UpdatePoliciesJSON(string(raw))
				ns := dualReadyNetworks()
				if kind == KindWifi {
					ns.Wifi = PhysicalNet{}
				} else {
					ns.Cellular = PhysicalNet{}
				}
				r.UpdateNetworks(ns)
				p, d := r.Decide(123, false)
				if !d.Allow || d.Kind == kind {
					t.Fatal("missing physical fallback")
				}
				old := &mockCloser{}
				r.TrackConnIfCurrent(1, 123, d, p, "TCP", "local", old)
				r.UpdateNetworks(dualReadyNetworks())
				r.ResetFallbackForRecoveredKind(kind)
				if _, next := r.Decide(123, false); next.Allow || !old.closed || r.decisionCurrent(123, d) {
					t.Fatal("illegal fallback survived", kind, allow, reset, next)
				}
			}
		}
	}
}
func TestRestartFamilyLoss(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	env.Rules["456"] = AppPolicyRule{Policy: PolicyWifiOnly}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	p, d := r.Decide(456, true)
	_, v4 := r.Decide(456, false)
	_, proxy := r.Decide(123, true)
	old := &mockCloser{}
	r.TrackConnIfCurrent(1, 456, d, p, "TCP", "local", old)
	ctx, _, _ := r.beginStackDial(1, context.Background(), 456, p, d, "UDP", "local")
	ns := dualReadyNetworks()
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)
	if !old.closed || ctx.Err() == nil || r.decisionCurrent(456, d) || !r.decisionCurrent(456, v4) || !r.decisionCurrent(123, proxy) {
		t.Fatal("incorrect family retirement")
	}
}

func TestRestartDormantGroup(t *testing.T) {
	r, env := lifetimeRouter([]string{"a", "b"}, KindWifi)
	cfg := env.ProxyNodes[0]
	cfg.ID = "b"
	env.ProxyNodes = append(env.ProxyNodes, cfg)
	rule := env.Rules["123"]
	rule.WifiOutbound.AutoGroup = true
	env.Rules["123"] = rule
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	m := r.health
	defer m.StopAll()
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle, hasV4: true}
	provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
	ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
	fail := func(id string) { m.probeContext(context.Background(), KindWifi, id, p, ob, provider, true, false) }
	fail("a")
	e := m.entries[PathHealthKey{KindWifi, "a"}]
	if e.paused == nil || e.recoverCancel != nil {
		t.Fatal("idle group launched recovery")
	}
	if _, d := r.Decide(123, false); d.NodeID != "b" || e.recoverCancel != nil {
		t.Fatal("healthy alternative must defer failed member")
	}
	fail("b")
	if _, d := r.Decide(123, false); d.Allow {
		t.Fatal("fallback too early")
	}
	m.mu.Lock()
	active := m.entries[PathHealthKey{KindWifi, "b"}].recoverCancel != nil && e.recoverCancel != nil
	m.mu.Unlock()
	if !active {
		t.Fatal("no recovery for active outage")
	}
}

func TestRestartManualGroupSleepWake(t *testing.T) {
	r, _ := lifetimeRouter([]string{"a"}, KindWifi)
	m := r.health
	defer m.StopAll()
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle, hasV4: true}
	provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
	ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
	m.probeContext(context.Background(), KindWifi, "a", p, ob, provider, true, false)
	k := PathHealthKey{KindWifi, "a"}
	e := m.entries[k]
	if e.paused == nil || e.recoverCancel != nil {
		t.Fatal("inactive member kept a timer")
	}
	_, d := r.Decide(123, false)
	m.mu.Lock()
	active := e.recoverCancel != nil && e.paused == nil
	g := r.rules[123].WifiOutbound.demand
	g.last.Store(time.Now().Unix() - groupIdleSeconds - 1)
	expired := !m.needsRecoveryLocked(k)
	m.mu.Unlock()
	if d.Allow || !active || !expired {
		t.Fatal("blocked demand or idle timeout mishandled")
	}
}
func TestRestartSingleBindingWinsOverIdleGroup(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	m := r.health
	defer m.StopAll()
	env.Rules["456"] = AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a"}, Binding: "a"}}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	m.mu.Lock()
	needed := m.needsRecoveryLocked(PathHealthKey{KindWifi, "a"})
	m.mu.Unlock()
	if !needed {
		t.Fatal("group paused an independent single node")
	}
}
