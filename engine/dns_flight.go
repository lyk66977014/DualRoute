package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"sync"
	"sync/atomic"
)

// One table per TUN. The ticket also changes when a path is retired without
// changing the UID rule (e.g. losing and regaining the same network).
type dnsFlightKey struct {
	routeKey
	ticket           *atomic.Bool
	outboundGen      uint64
	outbound, server string
	policy           int
	ipv4Only         bool
	wire             string
}

func flightKey(uid, policy int, d RouteDecision, q []byte) dnsFlightKey {
	return dnsFlightKey{d.key(uid), d.revoked, d.OutboundGen, d.OutboundID, d.DnsServer, policy, d.ProxyIPv4Only, string(q[2:])}
}

// Only uncompressed, single IN A/AAAA questions with optional RD. Leave EDNS,
// signed messages, case variants and other query semantics independent.
func plainAddressQuery(q []byte) bool {
	if len(q) < 17 || len(q) > 271 || q[2]&^byte(1) != 0 || q[3] != 0 ||
		binary.BigEndian.Uint64(q[4:12]) != 1<<48 {
		return false
	}
	for i := 12; i < len(q)-4; {
		n := int(q[i])
		i++
		if n > 63 {
			return false
		}
		if n == 0 {
			if i+4 != len(q) || binary.BigEndian.Uint16(q[i+2:]) != 1 {
				return false
			}
			typ := binary.BigEndian.Uint16(q[i:])
			return typ == dnsTypeA || typ == dnsTypeAAAA
		}
		i += n
	}
	return false
}

// Require the echoed question, not just the 16-bit transaction ID, before
// distributing a response. Case is insignificant in DNS ASCII labels.
func echoedAddressQuestion(q, a []byte) bool {
	if len(a) < len(q) || a[2]&0xf8 != 0x80 || binary.BigEndian.Uint16(a[4:6]) != 1 || !bytes.Equal(q[:2], a[:2]) {
		return false
	}
	for i, x := range q[12:] {
		y := a[i+12]
		if x != y && !(x^y == 32 && x|32 >= 'a' && x|32 <= 'z') {
			return false
		}
	}
	return true
}

type dnsFlight struct {
	done    chan struct{}
	cancel  context.CancelFunc
	waiters int
	answer  []byte
}
type dnsFlights struct {
	mu      sync.Mutex
	active  map[dnsFlightKey]*dnsFlight
	stopped bool
}

func (g *dnsFlights) stop() {
	g.mu.Lock()
	g.stopped = true
	active := g.active
	g.active = nil
	g.mu.Unlock()
	for _, f := range active {
		f.cancel()
	}
}

type dnsExchange func(context.Context, []byte) []byte

// Caller checks authorization before joining and again before emitting a
// reply. Each waiter owns its response buffer and cancellation independently.
func (g *dnsFlights) exchange(ctx context.Context, uid, policy int, d RouteDecision, q []byte, fetch dnsExchange) []byte {
	if ctx.Err() != nil || d.expired() {
		return nil
	}
	if !plainAddressQuery(q) {
		return fetch(ctx, q)
	}
	k := flightKey(uid, policy, d, q)
	g.mu.Lock()
	if g.stopped || ctx.Err() != nil || d.expired() {
		g.mu.Unlock()
		return nil
	}
	f := g.active[k]
	if f == nil {
		if g.active == nil {
			g.active = make(map[dnsFlightKey]*dnsFlight)
		}
		// The upstream exchange owns the timeout so health checks see timeouts. Do not retain its
		// pooled query buffer when that caller leaves early.
		work, cancel := context.WithCancel(context.WithoutCancel(ctx))
		f = &dnsFlight{done: make(chan struct{}), cancel: cancel}
		g.active[k] = f
		wire := bytes.Clone(q)
		go func() {
			defer cancel()
			a := fetch(work, wire)
			g.mu.Lock()
			if g.active[k] == f {
				delete(g.active, k)
				if work.Err() == nil && !d.expired() && echoedAddressQuestion(wire, a) {
					f.answer = a
				}
			}
			close(f.done)
			g.mu.Unlock()
		}()
	}
	f.waiters++
	g.mu.Unlock()
	select {
	case <-ctx.Done():
	case <-f.done:
	}
	g.mu.Lock()
	f.waiters--
	last := f.waiters == 0
	if last && g.active[k] == f {
		delete(g.active, k)
	}
	a, stopped := f.answer, g.stopped
	g.mu.Unlock()
	if last {
		f.cancel()
	}
	if stopped || ctx.Err() != nil || d.expired() || len(a) == 0 {
		return nil
	}
	reply := bytes.Clone(a)
	copy(reply[:2], q[:2])
	return reply
}
