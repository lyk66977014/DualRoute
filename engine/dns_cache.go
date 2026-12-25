package main

import (
	"container/list"
	"context"
	"sync"
	"time"

	"github.com/miekg/dns"
)

type cachedDNSAnswer struct {
	order *list.Element
	wire  []byte
	stamp *byte
	until time.Time
	cost  int
}

// One FIFO per TUN. Expired records become unusable without scheduling timers.
// The byte limit includes an estimate of key, map and queue overhead.
const (
	dnsEntryLimit = 512
	dnsBudget     = 1 << 20
)

type proxyDNSCache struct {
	mu      sync.Mutex
	stopped bool
	entries map[dnsFlightKey]cachedDNSAnswer
	used    int
	fifo    list.List
}

// Do not hold cache locks while taking router or health locks. Use the same
// router -> health order as flowWatch. Never renew health from a cached answer.
func (r *Router) dnsToken(uid int, d RouteDecision) *byte {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if r.uidRuleGens[uid] != d.RuleGen || d.expired() || r.outboundGens[d.OutboundID] != d.OutboundGen {
		return nil
	}
	m := r.health
	m.mu.Lock()
	defer m.mu.Unlock()
	e := m.getOrCreateLocked(PathHealthKey{d.Kind, d.NodeID})
	// A lone stream reset stays recorded until another reset arrives. Respect
	// the monitor's observation window without altering either failure counter.
	recentReset := e.resetStreak != 0 && time.Since(e.lastResetAt) <= m.failWindow
	if e.state != HealthHealthy || e.probing || (e.failStreak != 0 && time.Since(e.lastFailAt) <= m.failWindow) || recentReset || e.familyDown || m.probeAddressBlocked {
		return nil
	}
	if e.dnsStamp == nil {
		e.dnsStamp = new(byte)
	}
	return e.dnsStamp
}
func (m *proxyDNSCache) stop() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.stopped = true
	m.entries = nil
	m.fifo.Init()
	m.used = 0
}
func (m *proxyDNSCache) drop(k dnsFlightKey) {
	if v, ok := m.entries[k]; ok {
		m.fifo.Remove(v.order)
		m.used -= v.cost
		delete(m.entries, k)
	}
}
func (m *proxyDNSCache) get(k dnsFlightKey, s *byte) []byte {
	m.mu.Lock()
	v, ok := m.entries[k]
	if !ok {
		m.mu.Unlock()
		return nil
	}
	left := time.Until(v.until)
	if left <= 0 || s == nil || v.stamp != s || k.ticket != nil && k.ticket.Load() {
		m.drop(k)
		m.mu.Unlock()
		return nil
	}
	m.mu.Unlock()
	// Preserve wire compression and the exact reply length on a hit.
	return clampDnsResponseTTL(v.wire, uint32(left/time.Second))
}
func (m *proxyDNSCache) put(k dnsFlightKey, s *byte, q, a []byte) {
	if s == nil || !plainAddressQuery(q) || len(a) > 4096 || !echoedAddressQuestion(q, a) {
		return
	}
	var msg dns.Msg
	if msg.Unpack(a) != nil || msg.Truncated || msg.Rcode != 0 || len(msg.Answer) == 0 || len(msg.Ns)+len(msg.Extra) > 0 || msg.AuthenticatedData {
		return
	}
	ttl := proxyDnsMaxTTL
	p := msg.Question[0]
	for _, rr := range msg.Answer {
		h := rr.Header()
		if h.Class != 1 || h.Name != p.Name || h.Rrtype != p.Qtype || (h.Rrtype == dns.TypeA && h.Rdlength != 4) || (h.Rrtype == dns.TypeAAAA && h.Rdlength != 16) {
			return
		}
		if h.Ttl < ttl {
			ttl = h.Ttl
		}
	}
	if ttl == 0 {
		return
	}
	cost := len(k.wire) + len(a) + len(k.outbound) + len(k.server) + len(k.node) + len(k.path) + 512
	if cost > dnsBudget {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.stopped || k.ticket != nil && k.ticket.Load() {
		return
	}
	if m.entries == nil {
		m.entries = make(map[dnsFlightKey]cachedDNSAnswer)
	}
	if old, ok := m.entries[k]; ok && old.stamp == s && time.Now().Before(old.until) {
		return
	}
	m.drop(k)
	for len(m.entries) >= dnsEntryLimit || m.used+cost > dnsBudget {
		m.drop(m.fifo.Front().Value.(dnsFlightKey))
	}
	m.entries[k] = cachedDNSAnswer{m.fifo.PushBack(k), append([]byte(nil), a...), s, time.Now().Add(time.Duration(ttl) * time.Second), cost}
	m.used += cost
}

// Only the actual upstream fetch observes transport success or failure.
// Both hits and network replies still pass the session's final route check.
func (m *proxyDNSCache) exchange(ctx context.Context, r *Router, g *dnsFlights, uid, p int, d RouteDecision, q []byte, fetch dnsExchange) ([]byte, bool) {
	if ctx.Err() != nil || !d.Allow || d.DnsMode != DnsOverProxy || !r.decisionCurrent(uid, d) {
		return nil, false
	}
	if !plainAddressQuery(q) || d.NodeID == "" || d.revoked == nil {
		return g.exchange(ctx, uid, p, d, q, fetch), false
	}
	k := flightKey(uid, p, d, q)
	token := r.dnsToken(uid, d)
	if token == nil {
		return g.exchange(ctx, uid, p, d, q, fetch), false
	}
	if a := m.get(k, token); len(a) > 1 && token == r.dnsToken(uid, d) && ctx.Err() == nil {
		copy(a[:2], q[:2])
		return a, true
	}
	answer := g.exchange(ctx, uid, p, d, q, func(work context.Context, b []byte) []byte {
		a := fetch(work, b)
		if len(a) > 0 && work.Err() == nil && token == r.dnsToken(uid, d) {
			m.put(k, token, b, a)
		}
		return a
	})
	return answer, false
}
