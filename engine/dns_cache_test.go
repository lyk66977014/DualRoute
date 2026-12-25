package main

import (
	"context"
	"fmt"
	"net"
	"sync/atomic"
	"testing"
	"time"

	"github.com/miekg/dns"
)

func cacheReply(q []byte, ttl uint32) []byte {
	var request, reply dns.Msg
	if request.Unpack(q) != nil {
		panic("invalid test query")
	}
	reply.SetReply(&request)
	reply.Compress = true
	reply.Answer = []dns.RR{&dns.A{Hdr: dns.RR_Header{Name: request.Question[0].Name, Rrtype: dns.TypeA, Class: dns.ClassINET, Ttl: ttl}, A: net.IPv4(192, 0, 2, 11)}}
	b, err := reply.Pack()
	if err != nil {
		panic(err)
	}
	return b
}

func TestDNSCacheExpiryAndEligibility(t *testing.T) {
	var m proxyDNSCache
	defer m.stop()
	q := flightQuery(1)
	k := flightKey(1, 2, RouteDecision{}, q)
	token := new(byte)
	good := cacheReply(q, 90)
	for _, mode := range []string{"zero", "truncated", "error", "extra", "wrong", "empty", "invalid", "edns", "signed", "alias"} {
		var msg dns.Msg
		msg.Unpack(good)
		query := q
		switch mode {
		case "zero":
			msg.Answer[0].Header().Ttl = 0
		case "truncated":
			msg.Truncated = true
		case "error":
			msg.Rcode = dns.RcodeServerFailure
		case "extra":
			msg.SetEdns0(1232, false)
		case "wrong":
			msg.Id++
		case "empty":
			msg.Answer = nil
		case "invalid":
			msg.Answer[0].Header().Name = "wrong.test."
		case "edns":
			var in dns.Msg
			in.Unpack(q)
			in.SetEdns0(1232, false)
			query, _ = in.Pack()
		case "signed":
			msg.AuthenticatedData = true
		case "alias":
			msg.Answer[0] = &dns.CNAME{Hdr: dns.RR_Header{Name: "same.test.", Rrtype: dns.TypeCNAME, Class: 1, Ttl: 20}, Target: "other.test."}
		}
		b, err := msg.Pack()
		if err != nil {
			t.Fatal(err)
		}
		m.put(k, token, query, b)
		if len(m.entries) != 0 {
			t.Fatal("cached", mode)
		}
	}
	m.put(k, token, q, good)
	v := m.entries[k]
	if left := time.Until(v.until); left > 30*time.Second || left < 29*time.Second {
		t.Fatal(left)
	}
	v.until = time.Now().Add(5 * time.Second)
	m.entries[k] = v
	b := m.get(k, token)
	var answer dns.Msg
	if len(b) != len(good) || answer.Unpack(b) != nil || answer.Answer[0].Header().Ttl > 5 || m.entries[k].until != v.until {
		t.Fatal("compression or expiry")
	}
	b[0]++
	if m.get(k, token)[0] != good[0] {
		t.Fatal("shared memory")
	}
	v.until = time.Now().Add(-time.Second)
	m.entries[k] = v
	if m.get(k, token) != nil || m.used != 0 || m.fifo.Len() != 0 {
		t.Fatal("expired")
	}
}

func TestDNSCacheFailureAndFallback(t *testing.T) {
	for _, kind := range []NetKind{KindWifi, KindCellular} {
		for _, permit := range []bool{true, false} {
			r, env := lifetimeRouter([]string{"a"}, kind)
			defer r.health.StopAll()
			rule := env.Rules["123"]
			rule.FallbackOnProxyFailure = &permit
			env.Rules["123"] = rule
			applyAudit(r, env)
			p, d := r.DecideForFlow(123, net.ParseIP("198.18.0.2"), 53, false)
			if !d.Allow || d.Kind != kind || d.NodeID != "a" {
				t.Fatal(d)
			}
			var m proxyDNSCache
			var g dnsFlights
			defer m.stop()
			defer g.stop()
			count := 0
			ask := func(id int) ([]byte, bool) {
				return m.exchange(context.Background(), r, &g, 123, p, d, flightQuery(id), func(_ context.Context, q []byte) []byte { count++; return cacheReply(q, 20) })
			}
			if a, hit := ask(1); hit || a == nil {
				t.Fatal("cold")
			}
			key := PathHealthKey{kind, "a"}
			h := r.health
			h.mu.Lock()
			e := h.entries[key]
			e.lastError = "sentinel"
			e.lastCheckedAt = 42
			last := e.lastTraffic
			h.mu.Unlock()
			if a, hit := ask(2); !hit || a[1] != 2 || count != 1 || e.lastTraffic != last || e.lastError != "sentinel" || e.lastCheckedAt != 42 {
				t.Fatal("false health")
			}
			h.ReportProxyFailure(kind, "a", nil, nil, "transport", nil)
			if _, hit := ask(3); hit || e.failStreak != 1 {
				t.Fatal("first failure hidden")
			}
			h.mu.Lock()
			e.failStreak = 0
			h.mu.Unlock()
			if _, hit := ask(4); hit {
				t.Fatal("old token reused")
			}
			if _, hit := ask(5); !hit {
				t.Fatal("missing new entry")
			}
			h.mu.Lock()
			e.state = HealthUnhealthy
			e.failedSince = time.Now()
			e.confirmedAt = e.failedSince
			h.mu.Unlock()
			h.changed(key, e, false)
			if a, _ := ask(6); a != nil || count != 3 {
				t.Fatal("retired path")
			}
			if _, next := r.Decide(123, false); next.Allow {
				t.Fatal("early fallback", next)
			}
			r.mu.Lock()
			ageBinding(r)
			h.mu.Lock()
			e.failedSince = time.Now().Add(-6 * time.Minute)
			h.mu.Unlock()
			r.mu.Unlock()
			if _, next := r.Decide(123, false); next.Allow != permit || next.Allow && next.Kind == kind {
				t.Fatal("fallback policy", permit, next)
			}
		}
	}
}

func TestDNSCacheStopDuringFetch(t *testing.T) {
	r, _ := lifetimeRouter([]string{"a"}, KindWifi)
	defer r.health.StopAll()
	p, d := r.DecideForFlow(123, net.ParseIP("198.18.0.2"), 53, false)
	var m proxyDNSCache
	var g dnsFlights
	ready := make(chan struct{})
	release := make(chan struct{})
	done := make(chan []byte, 1)
	go func() {
		a, _ := m.exchange(context.Background(), r, &g, 123, p, d, flightQuery(77), func(_ context.Context, q []byte) []byte { close(ready); <-release; return cacheReply(q, 25) })
		done <- a
	}()
	select {
	case <-ready:
	case <-time.After(2 * time.Second):
		t.Fatal("no fetch")
	}
	g.stop()
	m.stop()
	close(release)
	if <-done != nil || m.entries != nil || m.used != 0 || m.fifo.Len() != 0 {
		t.Fatal("late reply after stop")
	}
}

func cacheQuestion(id int, name string, typ uint16) []byte {
	var msg dns.Msg
	msg.SetQuestion(name, typ)
	msg.Id = uint16(id)
	b, _ := msg.Pack()
	return b
}
func TestDNSCacheBounds(t *testing.T) {
	var m proxyDNSCache
	s := new(byte)
	d := RouteDecision{}
	for i := 0; i < 1200; i++ {
		q := cacheQuestion(i, fmt.Sprintf("q%d.test.", i), 1)
		k := flightKey(1, 2, d, q)
		a := cacheReply(q, 100)
		m.put(k, s, q, a)
		var msg dns.Msg
		if msg.Unpack(m.get(k, s)) != nil || msg.Answer[0].Header().Ttl > 30 {
			t.Fatal("ttl")
		}
	}
	if len(m.entries) != 512 || m.used > 1<<20 {
		t.Fatal("bounds")
	}
	t.Log("entries", len(m.entries), "estimate", m.used)
	m.stop()
	if len(m.entries) != 0 || m.used != 0 {
		t.Fatal("not cleared")
	}
}
func TestDNSCacheIsolation(t *testing.T) {
	q := cacheQuestion(1, "split.test.", 1)
	d := RouteDecision{revoked: new(atomic.Bool)}
	var m proxyDNSCache
	defer m.stop()
	s := new(byte)
	base := flightKey(1, 2, d, q)
	a := cacheReply(q, 30)
	m.put(base, s, q, a)
	for _, k := range []dnsFlightKey{flightKey(2, 2, d, q), flightKey(1, 1, d, q), flightKey(1, 2, d, cacheQuestion(1, "split.test.", 28))} {
		if m.get(k, s) != nil {
			t.Fatal("split")
		}
	}
	for i := 0; i < 8; i++ {
		x := d
		switch i {
		case 0:
			x.Handle++
		case 1:
			x.Kind = KindCellular
		case 2:
			x.DnsServer = "192.0.2.2"
		case 3:
			x.RuleGen++
		case 4:
			x.NodeID = "z"
		case 5:
			x.OutboundGen++
		case 6:
			x.ProxyIPv4Only = true
		case 7:
			x.revoked = new(atomic.Bool)
		}
		if m.get(flightKey(1, 2, x, q), s) != nil {
			t.Fatal("cross hit", i)
		}
	}
	if m.get(base, s) == nil {
		t.Fatal("miss")
	}
	d.revoked.Store(true)
	if m.get(base, s) != nil {
		t.Fatal("stale")
	}
	if m.fifo.Len() != 0 {
		t.Fatal("queue retained")
	}
}

func TestDNSCacheAfterOneReset(t *testing.T) {
	r, _ := lifetimeRouter([]string{"a"}, KindWifi)
	defer r.health.StopAll()
	_, d := r.DecideForFlow(123, net.ParseIP("198.18.0.2"), 53, false)
	first := r.dnsToken(123, d)
	if first == nil {
		t.Fatal("missing initial token")
	}
	h := r.health
	h.ReportProxyFailure(d.Kind, d.NodeID, nil, nil, "stream_reset", nil)
	if r.dnsToken(123, d) != nil {
		t.Fatal("hit in observation window")
	}
	h.mu.Lock()
	e := h.entries[PathHealthKey{d.Kind, d.NodeID}]
	e.lastResetAt = time.Now().Add(-h.failWindow - time.Second)
	h.mu.Unlock()
	second := r.dnsToken(123, d)
	if second == nil || second == first || e.resetStreak != 1 {
		t.Fatal("stale result or modified reset history")
	}
}

func TestDNSCacheByteLimitAndFIFO(t *testing.T) {
	var m proxyDNSCache
	defer m.stop()
	s := new(byte)
	q := flightQuery(1)
	var msg dns.Msg
	if msg.Unpack(cacheReply(q, 15)) != nil {
		t.Fatal("fixture")
	}
	msg.Compress = true
	for len(msg.Answer) < 200 {
		msg.Answer = append(msg.Answer, msg.Answer[0])
	}
	a, err := msg.Pack()
	if err != nil {
		t.Fatal(err)
	}
	for uid := 1; uid <= 512; uid++ {
		m.put(flightKey(uid, 1, RouteDecision{}, q), s, q, a)
	}
	if m.used > dnsBudget || len(m.entries) >= 512 || len(m.entries) == 0 || m.fifo.Len() != len(m.entries) {
		t.Fatal("budget or list")
	}
	if m.get(flightKey(1, 1, RouteDecision{}, q), s) != nil || m.get(flightKey(512, 1, RouteDecision{}, q), s) == nil {
		t.Fatal("FIFO")
	}
}
