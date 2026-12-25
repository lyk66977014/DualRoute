//go:build android

package main

// Adapted from independent Gemini audit fixtures; assert the corrected behavior.

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/miekg/dns"
)

func TestAuditAndroid_ProxyIPv6Enabled_TCPDNS_AppliesTTLClampAndCache(t *testing.T) {
	proxyA := startAuditSocks5(t, "192.0.2.11", 0)
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	env := PoliciesEnvelope{
		ProxyIPv4Only:       false, // User enabled Proxy IPv6!
		ProxyFeatureEnabled: true,
		ProxyDns:            []string{"192.0.2.53"},
		ProxyNodes:          []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: proxyA.port}},
		Rules: map[string]AppPolicyRule{
			"10001": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a"}}},
		},
	}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	r.mu.Lock()
	r.outbounds["node:a"] = auditLocalSocks{r.outbounds["node:a"]}
	r.mu.Unlock()

	pol, dec := r.DecideForFlow(10001, net.ParseIP("198.18.0.2"), 53, false)
	if !dec.Allow || dec.ProxyIPv4Only {
		t.Fatalf("expected ProxyIPv4Only=false allow, got %+v", dec)
	}
	ts := &TunStack{router: r, stackID: nextTunStackID.Add(1)}
	a, b := net.Pipe()
	defer b.Close()
	_ = b.SetDeadline(time.Now().Add(3 * time.Second))
	go ts.handleTCP(context.Background(), a, 10001, pol, dec, "198.18.0.2", 53, false)

	q := makeAuditDNSQuery(77, "tcpv6on.test.", dns.TypeA, false, false)
	if err := binary.Write(b, binary.BigEndian, uint16(len(q))); err != nil {
		t.Fatal(err)
	}
	if _, err := b.Write(q); err != nil {
		t.Fatal(err)
	}
	var sz uint16
	if err := binary.Read(b, binary.BigEndian, &sz); err != nil {
		t.Fatal(err)
	}
	respWire := make([]byte, sz)
	if _, err := io.ReadFull(b, respWire); err != nil {
		t.Fatal(err)
	}
	var m dns.Msg
	if err := m.Unpack(respWire); err != nil || len(m.Answer) == 0 {
		t.Fatalf("bad reply: err=%v", err)
	}
	gotTTL := m.Answer[0].Header().Ttl
	t.Logf("ProxyIPv6Enabled TCP/53 returned TTL=%d (upstream=60, proxyDnsMaxTTL=30), cache_entries=%d", gotTTL, len(ts.dnsCache.entries))
	if gotTTL > 30 || len(ts.dnsCache.entries) == 0 {
		t.Fatalf("Regression: When ProxyIPv6 is enabled, TCP/53 DNS bypasses serveProxyDNSTCP so TTL (%d) is NOT clamped to 30s and cache is NOT populated!", gotTTL)
	}
}

// 2. Audit UDP/53 large response (>512 bytes, ~700 bytes) over proxy TCP/53 -> UDP datagram back to TUN
func TestAuditAndroid_LargeDNSResponseOverUDP(t *testing.T) {
	proxyA := startAuditSocks5(t, "192.0.2.11", 0)
	proxyA.bigAnswer.Store(true)
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	env := PoliciesEnvelope{
		ProxyIPv4Only:       true,
		ProxyFeatureEnabled: true,
		ProxyDns:            []string{"192.0.2.53"},
		ProxyNodes:          []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: proxyA.port}},
		Rules: map[string]AppPolicyRule{
			"10080": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a"}}},
		},
	}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	r.mu.Lock()
	r.outbounds["node:a"] = auditLocalSocks{r.outbounds["node:a"]}
	r.mu.Unlock()

	fd, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_DGRAM, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer syscall.Close(fd[1])
	_ = syscall.SetNonblock(fd[0], true)
	ts, err := StartTunStack(r, fd[0], 1500)
	if err != nil {
		t.Fatal(err)
	}
	defer ts.Stop()
	_ = syscall.SetsockoptTimeval(fd[1], syscall.SOL_SOCKET, syscall.SO_RCVTIMEO, &syscall.Timeval{Sec: 2})

	ts.ownerLookup = func(int, string, int, string, int) int { return 10080 }

	// Send non-EDNS0 UDP/53 query (RFC 1035 client expects <= 512 bytes or TC=1!)
	q := makeAuditDNSQuery(99, "big.test.", dns.TypeA, false, false)
	pkt := makeIPv4UDPPacket("198.18.0.1", 45123, "198.18.0.2", 53, q)
	if _, err := syscall.Write(fd[1], pkt); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 2048)
	n, err := syscall.Read(fd[1], buf)
	if err != nil {
		t.Fatalf("no UDP reply: %v", err)
	}
	dnsLen := n - 28
	var resp dns.Msg
	_ = resp.Unpack(buf[28:n])
	t.Logf("Non-EDNS0 UDP/53 query received %d-byte DNS UDP payload (answers=%d, TC=%v)", dnsLen, len(resp.Answer), resp.Truncated)
	if dnsLen > 512 || !resp.Truncated {
		t.Fatalf("Regression: Proxy TCP/53 returned %d-byte DNS reply over UDP to non-EDNS0 client without TC truncation (exceeds RFC 1035 512B UDP limit)!", dnsLen)
	}
}

func TestOwnerLookupEachNewUDPFlow(t *testing.T) {
	uid := 123
	ts := &TunStack{ownerLookup: func(int, string, int, string, int) int { return uid }}
	for _, uid = range []int{123, 234, -1} {
		if ts.lookupUid(17, "198.18.0.1", 44444, "192.0.2.1", 443) != uid {
			t.Fatal("reused uid")
		}
	}
}
func TestAuditAndroid_AnswerDNSServfailPreservesConfirmProbe(t *testing.T) {
	proxyA := startAuditSocks5(t, "192.0.2.11", 0)
	proxyA.dnsRcode.Store(dns.RcodeServerFailure)
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())

	probeStarted := make(chan struct{}, 1)
	probeCanceled := make(chan struct{}, 1)
	env := PoliciesEnvelope{
		ProxyIPv4Only:       true,
		ProxyFeatureEnabled: true,
		ProxyDns:            []string{"192.0.2.53"},
		ProxyNodes:          []ProxyNodeConfig{{ID: "a", Protocol: "socks5", Host: "127.0.0.1", Port: proxyA.port}},
		Rules: map[string]AppPolicyRule{
			"10001": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a"}}},
		},
	}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	r.mu.Lock()
	baseOb := auditLocalSocks{r.outbounds["node:a"]}
	wrappedOb := &auditProbeHookOutbound{
		Outbound: baseOb,
		onProbe: func(ctx context.Context) error {
			select {
			case probeStarted <- struct{}{}:
			default:
			}
			<-ctx.Done()
			select {
			case probeCanceled <- struct{}{}:
			default:
			}
			return ctx.Err()
		},
	}
	r.outbounds["node:a"] = wrappedOb
	r.mu.Unlock()

	phys := &loopbackPhysicalDialer{kind: KindWifi, handle: 100, hasV4: true}
	pol, dec := r.DecideForFlow(10001, net.ParseIP("198.18.0.2"), 53, false)
	r.health.ReportProxyFailure(KindWifi, "a", phys, wrappedOb, "proxy_transport", func(NetKind) (PhysicalDialer, bool) { return phys, true })
	r.health.ReportProxyFailure(KindWifi, "a", phys, wrappedOb, "proxy_transport", func(NetKind) (PhysicalDialer, bool) { return phys, true })
	select {
	case <-probeStarted:
	case <-time.After(2 * time.Second):
		t.Fatal("confirm probe never started")
	}

	ts := &TunStack{router: r, stackID: nextTunStackID.Add(1)}
	for _, code := range []int{dns.RcodeServerFailure, dns.RcodeRefused, dns.RcodeFormatError} {
		proxyA.dnsRcode.Store(int32(code))
		q := makeAuditDNSQuery(55, "servfail.test.", dns.TypeA, false, false)
		resp := ts.answerDNS(context.Background(), 10001, pol, dec, q)
		var msg dns.Msg
		if msg.Unpack(resp) != nil || msg.Rcode != code {
			t.Fatal("rcode not preserved", code)
		}
	}
	select {
	case <-probeCanceled:
		t.Fatal("SERVFAIL canceled active confirmation")
	case <-time.After(100 * time.Millisecond):
	}
}

type auditProbeHookOutbound struct {
	Outbound
	onProbe func(context.Context) error
}

func (a *auditProbeHookOutbound) Probe(ctx context.Context, _ PhysicalDialer) error {
	return a.onProbe(ctx)
}

type auditLocalSocks struct{ Outbound }

func (l auditLocalSocks) DialTCP(c context.Context, p PhysicalDialer, target TargetAddr) (net.Conn, error) {
	return l.Outbound.DialTCP(c, &loopbackPhysicalDialer{kind: p.NetKind(), handle: p.NetHandle(), hasV4: true}, target)
}

func makeIPv4UDPPacket(srcIP string, srcPort int, dstIP string, dstPort int, payload []byte) []byte {
	s := net.ParseIP(srcIP).To4()
	d := net.ParseIP(dstIP).To4()
	p := make([]byte, 28+len(payload))
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:], uint16(len(p)))
	p[8] = 64
	p[9] = 17
	copy(p[12:16], s)
	copy(p[16:20], d)
	binary.BigEndian.PutUint16(p[20:], uint16(srcPort))
	binary.BigEndian.PutUint16(p[22:], uint16(dstPort))
	binary.BigEndian.PutUint16(p[24:], uint16(8+len(payload)))
	copy(p[28:], payload)
	sum := 0
	for k := 0; k < 20; k += 2 {
		sum += int(binary.BigEndian.Uint16(p[k:]))
	}
	for sum > 65535 {
		sum = (sum & 65535) + (sum >> 16)
	}
	binary.BigEndian.PutUint16(p[10:], ^uint16(sum))
	return p
}

// auditSocks5Proxy is an independent local SOCKS5 server that:
// - Answers TCP/53 DNS queries to 192.0.2.53 / 192.0.2.54 with configurable IP / RCODE / CNAME / TTL / delay
// - Optionally tunnels real HTTP TCP traffic to a local test HTTP server (for full DNS->HTTP chain verification)
type auditSocks5Proxy struct {
	ln           net.Listener
	port         int
	returnIP     string
	dnsDelay     time.Duration
	dnsRcode     atomic.Int32
	returnCNAME  atomic.Bool
	mixedTTL     atomic.Bool
	bigAnswer    atomic.Bool
	dnsQueries   atomic.Int64
	httpConnects atomic.Int64
	badDest      atomic.Int64
	failDial     atomic.Bool
	allowedHTTP  string // host:port of local HTTP server
}

func startAuditSocks5(t *testing.T, returnIP string, delay time.Duration) *auditSocks5Proxy {
	t.Helper()
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	p := &auditSocks5Proxy{
		ln:       ln,
		port:     ln.Addr().(*net.TCPAddr).Port,
		returnIP: returnIP,
		dnsDelay: delay,
	}
	t.Cleanup(func() { _ = ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go p.serveConn(c)
		}
	}()
	return p
}

func (p *auditSocks5Proxy) serveConn(c net.Conn) {
	defer c.Close()
	if p.failDial.Load() {
		return
	}
	_ = c.SetDeadline(time.Now().Add(5 * time.Second))
	var greet [2]byte
	if _, err := io.ReadFull(c, greet[:]); err != nil || greet[0] != 5 {
		return
	}
	methods := make([]byte, greet[1])
	if _, err := io.ReadFull(c, methods); err != nil {
		return
	}
	_, _ = c.Write([]byte{5, 0})

	var hdr [4]byte
	if _, err := io.ReadFull(c, hdr[:]); err != nil || hdr[0] != 5 || hdr[1] != 1 {
		return
	}
	var host string
	switch hdr[3] {
	case 1:
		var ip [4]byte
		if _, err := io.ReadFull(c, ip[:]); err != nil {
			return
		}
		host = net.IP(ip[:]).String()
	case 3:
		var lb [1]byte
		if _, err := io.ReadFull(c, lb[:]); err != nil {
			return
		}
		db := make([]byte, lb[0])
		if _, err := io.ReadFull(c, db); err != nil {
			return
		}
		host = string(db)
	case 4:
		var ip [16]byte
		if _, err := io.ReadFull(c, ip[:]); err != nil {
			return
		}
		host = net.IP(ip[:]).String()
	default:
		return
	}
	var pb [2]byte
	if _, err := io.ReadFull(c, pb[:]); err != nil {
		return
	}
	port := int(binary.BigEndian.Uint16(pb[:]))

	// Reply success
	_, _ = c.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, 0, 1})

	// DNS over TCP/53
	if port == 53 && (host == "192.0.2.53" || host == "192.0.2.54") {
		var lenBuf [2]byte
		if _, err := io.ReadFull(c, lenBuf[:]); err != nil {
			return
		}
		qLen := int(binary.BigEndian.Uint16(lenBuf[:]))
		qBuf := make([]byte, qLen)
		if _, err := io.ReadFull(c, qBuf); err != nil {
			return
		}
		var req dns.Msg
		if req.Unpack(qBuf) != nil || len(req.Question) == 0 {
			return
		}
		p.dnsQueries.Add(1)
		if p.dnsDelay > 0 {
			time.Sleep(p.dnsDelay)
		}
		var resp dns.Msg
		resp.SetReply(&req)
		resp.Compress = true
		if rc := int(p.dnsRcode.Load()); rc != 0 {
			resp.Rcode = rc
		} else {
			q := req.Question[0]
			if q.Qtype == dns.TypeA {
				if p.returnCNAME.Load() {
					resp.Answer = []dns.RR{
						&dns.CNAME{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeCNAME, Class: 1, Ttl: 60}, Target: "cdn.edge.test."},
						&dns.A{Hdr: dns.RR_Header{Name: "cdn.edge.test.", Rrtype: dns.TypeA, Class: 1, Ttl: 60}, A: net.ParseIP(p.returnIP)},
					}
				} else if p.mixedTTL.Load() {
					resp.Answer = []dns.RR{
						&dns.A{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: 1, Ttl: 5}, A: net.ParseIP(p.returnIP)},
						&dns.A{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: 1, Ttl: 120}, A: net.ParseIP("192.0.2.99")},
					}
				} else if p.bigAnswer.Load() {
					for i := 0; i < 40; i++ {
						resp.Answer = append(resp.Answer, &dns.A{
							Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: 1, Ttl: 60},
							A:   net.IPv4(192, 0, 2, byte(10+i)),
						})
					}
				} else {
					resp.Answer = []dns.RR{
						&dns.A{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeA, Class: 1, Ttl: 60}, A: net.ParseIP(p.returnIP)},
					}
				}
			} else if q.Qtype == dns.TypeAAAA {
				resp.Answer = []dns.RR{
					&dns.AAAA{Hdr: dns.RR_Header{Name: q.Name, Rrtype: dns.TypeAAAA, Class: 1, Ttl: 60}, AAAA: net.ParseIP("2001:db8::11")},
				}
			}
			// Echo EDNS0 OPT if client sent one (real resolver behavior)
			if opt := req.IsEdns0(); opt != nil {
				resp.SetEdns0(1232, opt.Do())
			}
		}
		raw, err := resp.Pack()
		if err != nil {
			return
		}
		frame := make([]byte, 2+len(raw))
		binary.BigEndian.PutUint16(frame[:2], uint16(len(raw)))
		copy(frame[2:], raw)
		_, _ = c.Write(frame)
		return
	}

	// Optional HTTP forwarding to local test server
	target := net.JoinHostPort(host, fmt.Sprintf("%d", port))
	if p.allowedHTTP != "" && target == p.allowedHTTP {
		p.httpConnects.Add(1)
		up, err := net.DialTimeout("tcp4", target, 2*time.Second)
		if err != nil {
			return
		}
		defer up.Close()
		_ = c.SetDeadline(time.Time{})
		var wg sync.WaitGroup
		wg.Add(2)
		go func() { defer wg.Done(); _, _ = io.Copy(up, c) }()
		go func() { defer wg.Done(); _, _ = io.Copy(c, up) }()
		wg.Wait()
		return
	}
	p.badDest.Add(1)
}

func makeAuditDNSQuery(id uint16, name string, qtype uint16, edns0 bool, adBit bool) []byte {
	var m dns.Msg
	m.SetQuestion(name, qtype)
	m.Id = id
	m.AuthenticatedData = adBit
	if edns0 {
		m.SetEdns0(1232, false)
	}
	b, err := m.Pack()
	if err != nil {
		panic(err)
	}
	return b
}
