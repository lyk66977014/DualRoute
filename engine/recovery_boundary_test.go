package main

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"
)

func applyAudit(r *Router, env PoliciesEnvelope) {
	b, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(b))
}
func TestReviewDelayedNotice(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	oldNotify := r.health.notify
	arrived, deliver, finished := make(chan struct{}), make(chan struct{}), make(chan struct{})
	r.health.notify = func(k PathHealthKey, entry *healthEntry, healthy bool) {
		close(arrived)
		<-deliver
		oldNotify(k, entry, healthy)
		close(finished)
	}
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle, hasV4: true}
	ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
	provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
	for i := 0; i < 2; i++ {
		r.health.failure(PathHealthKey{KindWifi, "a"}, nil, p, ob, "test", provider)
	}
	<-arrived
	r.CloseConnsForStack(1)
	r.CloseAllConns()
	r.health.StopAll()
	r.UpdatePoliciesJSON("{}")
	env.ProbeEpoch++
	applyAudit(r, env)
	policy, d := r.Decide(123, false)
	c := &mockCloser{}
	if _, ok := r.TrackConnIfCurrent(2, 123, d, policy, "TCP", "test", c); !ok {
		t.Fatal("new registration failed")
	}
	close(deliver)
	<-finished
	if c.closed {
		t.Fatalf("new connection closed by old notice=%v new healthy=%v", c.closed, r.health.IsHealthy(KindWifi, "a"))
	}
	r.CloseAllConns()
}
func TestReviewReturn(t *testing.T) {
	for _, reset := range []bool{false, true} {
		r, env := lifetimeRouter([]string{"a"}, KindWifi)
		r.recheckFactory = func(kind NetKind, p PhysicalNet) PhysicalDialer {
			return &loopbackPhysicalDialer{kind: kind, handle: p.Handle, hasV4: true}
		}
		no := false
		rule := env.Rules["123"]
		rule.WifiOutbound.Binding = "a"
		rule.FallbackOnProxyFailure = &no
		env.Rules["123"] = rule
		env.ResetFallbackOnRecovery = &reset
		applyAudit(r, env)
		p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle, hasV4: true}
		ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
		provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
		r.health.probeContext(context.Background(), KindWifi, "a", p, ob, provider, true, false)
		if _, d := r.Decide(123, false); d.Allow {
			t.Fatal("not initially blocked")
		}
		ns := dualReadyNetworks()
		ns.Wifi = PhysicalNet{}
		r.UpdateNetworks(ns)
		pol, d := r.Decide(123, false)
		c := &mockCloser{}
		if !d.Allow || d.Kind != KindCellular {
			t.Fatal("cellular fallback missing")
		}
		r.TrackConnIfCurrent(1, 123, d, pol, "TCP", "test", c)
		r.UpdateNetworks(dualReadyNetworks())
		r.ResetFallbackForRecoveredKind(KindWifi)
		_, next := r.Decide(123, false)
		if !c.closed || next.Allow {
			t.Fatalf("autoReturn=%v prior known failure, probes since return=%d judgedHealthy=%v old cellular retained=%v new decision=%s", reset, ob.count.Load()-1, r.health.IsHealthy(KindWifi, "a"), !c.closed, next.Reason)
		}
		r.health.probeContext(context.Background(), KindWifi, "a", p, ob, provider, true, false)
		if !c.closed {
			t.Fatalf("after reconfirmation old cellular retained=%v", !c.closed)
		}
		r.health.StopAll()
		r.CloseAllConns()
	}
}
func TestReviewLiteral(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	env.ProxyNodes[0].Host = "2001:db8::123"
	applyAudit(r, env)
	policy, d := r.Decide(123, false)
	c := &mockCloser{}
	r.TrackConnIfCurrent(1, 123, d, policy, "TCP", "test", c)
	ctx, id, _ := r.beginStackDial(1, context.Background(), 123, policy, d, "TCP", "test")
	ns := dualReadyNetworks()
	ns.Wifi.HasV6 = false
	r.UpdateNetworks(ns)
	_, next := r.Decide(123, false)
	if ctx.Err() == nil || !c.closed || next.Allow {
		t.Fatalf("IPv6-only proxy peer, IPv4 client, IPv6 lost: dial canceled=%v existing closed=%v new allowed=%v", ctx.Err() != nil, c.closed, next.Allow)
	}
	r.EndFlowDial(id)
	r.CloseAllConns()
}

type auditAuthConn struct {
	net.Conn
	cancel context.CancelFunc
	once   sync.Once
}

func (c *auditAuthConn) Read(b []byte) (int, error) {
	n, e := c.Conn.Read(b)
	if n == 2 && b[0] == 5 {
		c.once.Do(c.cancel)
	}
	return n, e
}

type auditDialer struct {
	*loopbackPhysicalDialer
	cancel context.CancelFunc
}

func (p *auditDialer) DialContext(ctx context.Context, n, a string) (net.Conn, error) {
	c, e := p.loopbackPhysicalDialer.DialContext(ctx, n, a)
	if e != nil {
		return nil, e
	}
	return &auditAuthConn{Conn: c, cancel: p.cancel}, nil
}
func TestReviewAuth(t *testing.T) {
	defer runtime.GOMAXPROCS(runtime.GOMAXPROCS(1))
	count := 0
	for i := 0; i < 10; i++ {
		l, err := net.Listen("tcp4", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		cfg := ProxyNodeConfig{Host: "127.0.0.1", Port: l.Addr().(*net.TCPAddr).Port, Username: "demo", Password: "demo"}
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		phys := &auditDialer{&loopbackPhysicalDialer{kind: KindWifi, handle: 1, hasV4: true}, cancel}
		done := make(chan error, 1)
		go func() {
			_, err := NewSocks5Outbound(cfg).DialTCP(ctx, phys, TargetAddr{IP: net.IPv4(192, 0, 2, 11), Port: 443})
			done <- err
		}()
		l.(*net.TCPListener).SetDeadline(time.Now().Add(time.Second))
		conn, err := l.Accept()
		if err != nil {
			t.Fatal(err)
		}
		conn.SetDeadline(time.Now().Add(time.Second))
		if _, err = io.ReadFull(conn, make([]byte, 4)); err != nil {
			t.Fatal(err)
		}
		conn.Write([]byte{5, 2})
		n, _ := io.ReadFull(conn, make([]byte, 11))
		if n == 11 && ctx.Err() != nil {
			count++
		}
		conn.Close()
		l.Close()
		<-done
		cancel()
	}
	if count != 0 {
		t.Fatalf("cancellation at method selection: auth frames received after cancel %d/10", count)
	}
}
func TestReviewIdleResumption(t *testing.T) {
	r, env := lifetimeRouter([]string{"a"}, KindWifi)
	rule := env.Rules["123"]
	rule.WifiOutbound.AutoGroup = true
	env.Rules["123"] = rule
	applyAudit(r, env)
	m := r.health
	defer m.StopAll()
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle, hasV4: true}
	ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
	provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
	m.probeContext(context.Background(), KindWifi, "a", p, ob, provider, true, false)
	rule = r.rules[123]
	rule.WifiOutbound.boundAt = time.Now().Add(-2 * time.Hour)
	r.rules[123] = rule
	e := m.entries[PathHealthKey{KindWifi, "a"}]
	if e.paused == nil {
		t.Fatal("group is not idle")
	}
	e.failedSince = time.Now().Add(-90 * time.Minute)
	e.confirmedAt = time.Now().Add(-time.Hour)
	prev := ob.count.Load()
	_, d := r.Decide(123, false)
	if d.Allow {
		t.Fatalf("idle 1h first request: allow=%v kind=%s checksBeforeDecision=%d", d.Allow, d.Kind, ob.count.Load()-prev)
	}
}
func TestReviewGroupSize(t *testing.T) {
	ids := make([]string, 100)
	for i := range ids {
		ids[i] = string(rune('A' + i))
	}
	r, env := lifetimeRouter(ids, KindWifi)
	env.ProxyNodes = nil
	for _, id := range ids {
		env.ProxyNodes = append(env.ProxyNodes, ProxyNodeConfig{ID: id, Protocol: "socks5", Host: "127.0.0.1", Port: 1234})
	}
	rule := env.Rules["123"]
	rule.WifiOutbound.AutoGroup = true
	env.Rules["123"] = rule
	applyAudit(r, env)
	m := r.health
	defer m.StopAll()
	p := &loopbackPhysicalDialer{kind: KindWifi, handle: r.nets.Wifi.Handle, hasV4: true}
	ob := &watchProbe{Outbound: &failingOutbound{id: "a"}}
	provider := func(NetKind) (PhysicalDialer, bool) { return p, true }
	for _, id := range ids {
		m.probeContext(context.Background(), KindWifi, id, p, ob, provider, true, false)
	}
	_, d := r.Decide(123, false)
	m.mu.Lock()
	defer m.mu.Unlock()
	active := 0
	for _, e := range m.entries {
		if e.recoverCancel != nil {
			active++
		}
	}
	if d.Allow || m.busy > 6 || len(m.pending) != 100 || m.timer == nil {
		t.Fatalf("all failed, first request allow=%v queued checks=%d concurrency=%d", d.Allow, active, cap(m.recoverySlots))
	}
}
func TestReviewHttp(t *testing.T) {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	cfg := ProxyNodeConfig{Protocol: "http", Security: "tls", Host: "127.0.0.1", Port: l.Addr().(*net.TCPAddr).Port, Username: "demo", Password: "demo"}
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	phys := &loopbackPhysicalDialer{kind: KindWifi, handle: 1, hasV4: true}
	done := make(chan error, 1)
	go func() {
		_, err := buildOutboundFromConfig(cfg).DialTCP(ctx, phys, TargetAddr{IP: net.IPv4(192, 0, 2, 11), Port: 443})
		done <- err
	}()
	l.(*net.TCPListener).SetDeadline(time.Now().Add(time.Second))
	c, e := l.Accept()
	if e != nil {
		t.Fatal(e)
	}
	c.SetDeadline(time.Now().Add(time.Second))
	buf := make([]byte, 1024)
	n, _ := c.Read(buf)
	if n < 1 || buf[0] != 22 || strings.Contains(string(buf[:n]), "Proxy-Authorization") {
		t.Fatalf("plain CONNECT=%v plain auth header=%v", strings.HasPrefix(string(buf[:n]), "CONNECT "), strings.Contains(string(buf[:n]), "Proxy-Authorization: Basic "))
	}
	c.Close()
	<-done
}
