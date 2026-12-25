package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"hash/maphash"
	"net"
	"slices"
	"sync"
	"sync/atomic"
	"time"
)

// Diagnostic build only. No payloads, addresses, arbitrary error strings or node names.
const diagLimit = 8192

type diagEvent struct {
	Source, Target, Slot, Endpoint                        string
	Seq                                                   int
	At                                                    int64
	Flow                                                  uint64
	UID, Policy, Port, Family                             int
	Proto, Phase, Reason, Flag, Peer, Node, DNS, Resolver string
	Network                                               NetKind
	Handle, Generation                                    uint64
	QType                                                 uint16
	RCode                                                 int
	TC                                                    bool
	Up, Down, Ms                                          int64
}
type diagSession struct {
	packets [4]atomic.Int64
	wire    [4]wireStats
	sync.Mutex
	seed               maphash.Seed
	on                 atomic.Bool
	serial             atomic.Uint64
	ring               []diagEvent
	counts             map[string]int
	total, alerts      int
	ack, pending, lost int
	start, end         int64
}

var monitor atomic.Pointer[diagSession]
var commands sync.Mutex

func activeDiag() *diagSession {
	m := monitor.Load()
	if m != nil && m.on.Load() {
		return m
	}
	return nil
}
func (m *diagSession) token(v string) string {
	if v == "" {
		return ""
	}
	return fmt.Sprintf("%016x", maphash.String(m.seed, v))
}
func (m *diagSession) push(e diagEvent) {
	if m == nil || !m.on.Load() {
		return
	}
	m.Lock()
	defer m.Unlock()
	if !m.on.Load() {
		return
	}
	e.At = time.Now().UnixMilli()
	e.Seq = m.total + 1
	if len(m.ring) < diagLimit {
		m.ring = append(m.ring, e)
	} else {
		m.ring[m.total%diagLimit] = e
	}
	m.total++
	m.counts[e.Phase]++
	if e.Flag != "" {
		m.alerts++
	}
}
func diagMark(phase string) { activeDiag().push(diagEvent{Phase: phase}) }

type diagReport struct {
	From, Through, Archived, Lost int
	TunBytes                      [4]int64
	Traffic                       [4]wireReport
	Coverage                      string
	Schema                        int
	Running                       bool
	Start, End                    int64
	Total, Alerts, Dropped        int
	Counts                        map[string]int
	Events                        []diagEvent
}

func diagCommand(cmd int) string {
	commands.Lock()
	m := monitor.Load()
	if cmd == 1 && activeDiag() == nil {
		if m != nil {
			m.Lock()
			m.ring = nil
			m.Unlock()
		}
		m = &diagSession{seed: maphash.MakeSeed(), start: time.Now().UnixMilli(), counts: map[string]int{}}
		m.on.Store(true)
		monitor.Store(m)
	}
	r := diagReport{Schema: 3, Counts: map[string]int{}, Events: []diagEvent{}}
	if m != nil {
		m.Lock()
		// Single writer. Advance only after the document has closed and passed read-back.
		if cmd == 6 && m.pending > m.ack {
			m.lost += max(0, m.pending-m.ack-diagLimit)
			m.ack = m.pending
		}
		if cmd == 2 && m.on.Swap(false) {
			m.end = time.Now().UnixMilli()
		}
		if cmd == 3 && !m.on.Load() {
			monitor.Store(nil)
			m.ring = nil
		} else {
			for i := range m.packets {
				r.TunBytes[i] = m.packets[i].Load()
				r.Coverage = "TUN only: v4 outbound/inbound, v6 outbound/inbound. No evidence for off-VPN, excluded routes, work profile, physical wire or remote egress. Ports are hints. Zero alerts is not proof."
				r.Traffic[i] = m.wire[i].report(cmd == 4 || cmd == 5)
			}
			r.Running = m.on.Load()
			r.Start = m.start
			r.End = m.end
			r.Total = m.total
			r.Alerts = m.alerts
			r.Dropped = m.total - len(m.ring)
			for k, v := range m.counts {
				r.Counts[k] = v
			}
			n := len(m.ring)
			r.Archived = m.ack
			r.Lost = m.lost + max(0, m.total-len(m.ring)-m.ack)
			if cmd == 5 {
				n = min(n, m.total-m.ack)
				m.pending = m.total
			} else if cmd != 4 {
				n = min(n, 12)
			}
			r.Through = m.total
			r.From = m.total - n + 1
			r.Events = make([]diagEvent, n)
			for i := range r.Events {
				r.Events[i] = m.ring[(m.total-n+i)%diagLimit]
			}
		}
		m.Unlock()
	}
	commands.Unlock()
	b, _ := json.Marshal(r)
	return string(b)
}

type diagFlow struct {
	m          *diagSession
	base       diagEvent
	start      time.Time
	up, down   atomic.Int64
	lastSample atomic.Int64
}

func diagCheck(rule AppPolicyRule, ns NetworkState, d RouteDecision, only4 bool, port int, v6 bool) string {
	if !d.Allow {
		return ""
	}
	if rule.Policy == PolicyBlockAll {
		return "blocked_allowed"
	}
	if rule.Policy == PolicyWifiOnly && d.Kind != KindWifi || rule.Policy == PolicyCellularOnly && d.Kind != KindCellular {
		return "strict_network"
	}
	slot, p := rule.WifiOutbound, ns.Wifi
	if d.Kind == KindCellular {
		slot, p = rule.CellularOutbound, ns.Cellular
	}
	if d.Kind == KindOther {
		return "review_other"
	}
	if d.Handle == 0 || d.Handle != p.Handle || d.PhysNet.Handle != p.Handle {
		return "network_handle"
	}
	if d.IsLanBypass {
		return ""
	}
	if !rule.AllowProxyFallback() && (rule.Policy == PolicyWifiFirst && d.Kind == KindCellular && rule.WifiOutbound.Type == OutboundTypeProxy && physHasAnyIP(ns.Wifi) || rule.Policy == PolicyCellularFirst && d.Kind == KindWifi && rule.CellularOutbound.Type == OutboundTypeProxy && physHasAnyIP(ns.Cellular)) {
		return "review_fallback"
	}
	if slot.Type == OutboundTypeProxy {
		if d.NodeID == "" || !slices.Contains(slot.NodeIDs, d.NodeID) || d.OutboundID == OutboundIDDirect {
			return "proxy_mismatch"
		}
		if d.DnsMode != DnsOverProxy {
			return "dns_path"
		}
		if only4 && (port != 53 && v6 || port == 53 && net.ParseIP(d.DnsServer).To4() == nil) {
			return "proxy_ipv6"
		}
	} else if d.NodeID != "" || d.OutboundID != OutboundIDDirect {
		return "direct_mismatch"
	}
	return ""
}
func (m *diagSession) decision(uid, pol int, proto string, ip net.IP, port int, v6 bool, rule AppPolicyRule, ns NetworkState, d RouteDecision, only4 bool) *diagFlow {
	e := diagEvent{Flow: m.serial.Add(1), UID: uid, Policy: pol, Proto: proto, Family: 4, Port: port, Peer: m.token(ip.String()), Node: m.token(d.NodeID), DNS: d.DnsMode, Resolver: m.token(d.DnsServer), Network: d.Kind, Handle: d.Handle, Generation: d.RuleGen}
	if v6 {
		e.Family = 6
	}
	f := &diagFlow{m: m, base: e, start: time.Now()}
	e.Phase = "allow"
	if !d.Allow {
		e.Phase = "deny"
	}
	e.Reason = d.Reason
	e.Flag = diagCheck(rule, ns, d, only4, port, v6)
	m.push(e)
	return f
}

// Preserve just the observation identity. Never inherit dial deadline, cancellation
// or caller-owned values into Xray's long-lived stream.
func diagStreamRoot(parent context.Context) context.Context {
	root := context.Background()
	if v := meta(parent); v != (diagMeta{}) {
		root = withMeta(root, v)
	}
	if f, _ := parent.Value(diagKey{}).(*diagFlow); f != nil {
		return f.ctx(root)
	}
	return root
}
func (f *diagFlow) count(n int64, up bool) {
	if f == nil || !f.m.on.Load() {
		return
	}
	if up {
		f.up.Add(n)
	} else {
		f.down.Add(n)
	}
	now := time.Now().UnixMilli()
	if prev := f.lastSample.Load(); (prev == 0 || now-prev >= 10000) && f.lastSample.CompareAndSwap(prev, now) {
		f.note("activity")
	}
}

type diagKey struct{}

func (f *diagFlow) ctx(c context.Context) context.Context {
	if f == nil {
		return c
	}
	return context.WithValue(c, diagKey{}, f)
}
func diagBind(c context.Context, k NetKind, h uint64, phase, network string, addresses ...string) {
	m := activeDiag()
	if m == nil {
		return
	}
	e := diagEvent{}
	if f, _ := c.Value(diagKey{}).(*diagFlow); f != nil {
		if f.m != m {
			return
		}
		e = f.base
		if e.Network != k || e.Handle != h {
			e.Flag = "bind_mismatch"
		}
	}
	e.Network = k
	e.Handle = h
	e.Phase = phase
	e.Reason = network
	address := ""
	if len(addresses) > 0 {
		address = addresses[0]
	}
	annotateBind(&e, c, m, address)
	m.push(e)
}
func (f *diagFlow) event() diagEvent {
	e := f.base
	e.Ms = time.Since(f.start).Milliseconds()
	e.Up = f.up.Load()
	e.Down = f.down.Load()
	return e
}
func (f *diagFlow) note(phase string) {
	if f != nil {
		e := f.event()
		e.Phase = phase
		f.m.push(e)
	}
}
func (f *diagFlow) dial(err error) {
	if f == nil {
		return
	}
	switch {
	case err == nil:
		f.note("dial_ok")
	case errors.Is(err, context.Canceled):
		f.note("dial_cancel")
	case errors.Is(err, context.DeadlineExceeded):
		f.note("dial_timeout")
	default:
		f.note("dial_error")
	}
}
func (f *diagFlow) dns(q, a []byte, path string) {
	if f == nil {
		return
	}
	e := f.event()
	e.Phase = "dns"
	e.Reason = path
	e.QType, _ = extractDnsFirstQType(q)
	e.RCode = -1
	if len(a) >= 12 {
		e.RCode = int(a[3] & 15)
		e.TC = a[2]&2 != 0
	}
	e.Up = int64(len(q))
	e.Down = int64(len(a))
	f.m.push(e)
}

func diagPacket(p []byte, down bool) {
	m := activeDiag()
	if m == nil || len(p) == 0 {
		return
	}
	i := 0
	switch p[0] >> 4 {
	case 4:
	case 6:
		i = 2
	default:
		return
	}
	if down {
		i++
	}
	m.packets[i].Add(int64(len(p)))
	m.wire[i].observe(p)
}
