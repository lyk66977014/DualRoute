package main

import (
	"context"
	"encoding/binary"
	"github.com/miekg/dns"
	"sync/atomic"
	"testing"
	"time"
)

func flightQuery(id int) []byte {
	var m dns.Msg
	m.SetQuestion("same.test.", dns.TypeA)
	m.Id = uint16(id)
	q, _ := m.Pack()
	return q
}
func awaitFlight(t *testing.T, g *dnsFlights, n int) {
	t.Helper()
	until := time.Now().Add(2 * time.Second)
	for time.Now().Before(until) {
		g.mu.Lock()
		w := 0
		for _, f := range g.active {
			w += f.waiters
		}
		g.mu.Unlock()
		if w == n {
			return
		}
		time.Sleep(time.Millisecond)
	}
	t.Fatal("unexpected number of waiters", n)
}
func TestDNSFlightIndependentWaiters(t *testing.T) {
	var g dnsFlights
	defer g.stop()
	var calls atomic.Int32
	gate := make(chan struct{})
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	fetch := func(c context.Context, q []byte) []byte {
		calls.Add(1)
		select {
		case <-c.Done():
			return nil
		case <-gate:
		}
		q[2] |= 128
		return q
	}
	ask := func(c context.Context, i int) []byte {
		return g.exchange(c, 1, 2, RouteDecision{}, flightQuery(i), fetch)
	}
	first := make(chan []byte, 1)
	go func() { first <- ask(ctx, 1) }()
	awaitFlight(t, &g, 1)
	results := make(chan []byte, 7)
	for i := 2; i <= 8; i++ {
		go func(id int) { results <- ask(context.Background(), id) }(i)
	}
	awaitFlight(t, &g, 8)
	cancel()
	if <-first != nil {
		t.Fatal("cancelled caller received reply")
	}
	close(gate)
	seen := map[uint16]bool{}
	for i := 0; i < 7; i++ {
		a := <-results
		if len(a) < 12 {
			t.Fatal("lost answer")
		}
		id := binary.BigEndian.Uint16(a)
		if id < 2 || id > 8 || seen[id] {
			t.Fatal(id)
		}
		seen[id] = true
	}
	if calls.Load() != 1 || ask(context.Background(), 9) == nil || calls.Load() != 2 {
		t.Fatal("unexpected sharing", calls.Load())
	}
}
func TestDNSFlightStopAndRevoke(t *testing.T) {
	for _, how := range []string{"stop", "cancel", "revoke"} {
		var g dnsFlights
		var revoked atomic.Bool
		ctx, cancel := context.WithCancel(context.Background())
		start, finish := make(chan struct{}), make(chan struct{})
		done := make(chan []byte, 1)
		release := make(chan struct{})
		go func() {
			done <- g.exchange(ctx, 1, 2, RouteDecision{revoked: &revoked}, flightQuery(7), func(c context.Context, q []byte) []byte {
				close(start)
				defer close(finish)
				select {
				case <-c.Done():
				case <-release:
				}
				q[2] |= 128
				return q
			})
		}()
		<-start
		switch how {
		case "stop":
			g.stop()
		case "cancel":
			cancel()
		case "revoke":
			revoked.Store(true)
			close(release)
		}
		select {
		case <-finish:
		case <-time.After(time.Second):
			t.Fatal(how)
		}
		if <-done != nil {
			t.Fatal(how)
		}
		cancel()
		awaitFlight(t, &g, 0)
	}
}
func TestDNSFlightBoundaries(t *testing.T) {
	q := flightQuery(1)
	base := flightKey(1, 2, RouteDecision{}, q)
	for _, d := range []RouteDecision{{Handle: 42}, {Kind: KindWifi}, {NodeID: "n"}, {OutboundID: "x"}, {RuleGen: 1}, {OutboundGen: 1}, {ProxyIPv4Only: true}, {DnsServer: "192.0.2.53"}, {revoked: new(atomic.Bool)}} {
		if flightKey(1, 2, d, q) == base {
			t.Fatalf("missing dimension %+v", d)
		}
	}
	if flightKey(2, 2, RouteDecision{}, q) == base || flightKey(1, 3, RouteDecision{}, q) == base {
		t.Fatal("UID/policy")
	}
	var m dns.Msg
	m.SetQuestion("same.test.", dns.TypeHTTPS)
	h, _ := m.Pack()
	m.SetQuestion("same.test.", dns.TypeA)
	m.SetEdns0(1232, true)
	e, _ := m.Pack()
	if plainAddressQuery(h) || plainAddressQuery(e) || !plainAddressQuery(q) {
		t.Fatal("eligibility")
	}
	a := flightQuery(1)
	a[2] |= 128
	a[13] = 'X'
	if echoedAddressQuestion(q, a) {
		t.Fatal("wrong question")
	}
}
