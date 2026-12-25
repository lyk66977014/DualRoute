//go:build android

package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"github.com/miekg/dns"
	"io"
	"net"
	"syscall"
	"testing"
	"time"
)

type dnsFixture struct{ recordingProxyOutbound }

func (p *dnsFixture) DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	a, b := net.Pipe()
	go func() {
		defer b.Close()
		var n uint16
		if binary.Read(b, binary.BigEndian, &n) != nil {
			return
		}
		q := make([]byte, n)
		if _, e := io.ReadFull(b, q); e != nil {
			return
		}
		time.Sleep(100 * time.Millisecond)
		resp := responseForLab(q)
		binary.Write(b, binary.BigEndian, uint16(len(resp)))
		b.Write(resp)
	}()
	return a, nil
}
func responseForLab(q []byte) []byte {
	var req, resp dns.Msg
	if req.Unpack(q) != nil {
		return nil
	}
	resp.SetReply(&req)
	rr := map[uint16]string{1: "x.test. 50 IN A 192.0.2.8", 28: "x.test. 50 IN AAAA 2001:db8::8", 65: "x.test. 50 IN HTTPS 1 . alpn=h3,h2 ipv4hint=192.0.2.8 ipv6hint=2001:db8::8"}
	answer, e := dns.NewRR(rr[req.Question[0].Qtype])
	if e != nil {
		panic(e)
	}
	resp.Answer = []dns.RR{answer}
	w, _ := resp.Pack()
	return w
}
func (p *dnsFixture) DialUDP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	a, b := net.Pipe()
	go func() {
		defer b.Close()
		q := make([]byte, 1024)
		n, e := b.Read(q)
		if e == nil {
			time.Sleep(100 * time.Millisecond)
			b.Write(responseForLab(q[:n]))
		}
	}()
	return a, nil
}
func TestRepeatedUDPQuestions(t *testing.T) {
	for _, direct := range []bool{false, true} {
		for _, same := range []bool{false, true} {
			t.Run(fmt.Sprintf("direct=%v/samePort=%v", direct, same), func(t *testing.T) {
				r := NewRouter()
				r.UpdateNetworks(dualReadyNetworks())
				env := PoliciesEnvelope{ProxyIPv4Only: true, ProxyFeatureEnabled: true, ProxyDns: []string{"1.1.1.1"}, ProxyNodes: []ProxyNodeConfig{{ID: "p", Protocol: "socks5", Host: "203.0.113.1", Port: 443}}, Rules: map[string]AppPolicyRule{"10080": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}}}}
				if direct {
					env.Rules["10080"] = AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeDirect}}
					orig := defaultDirectOutbound
					defaultDirectOutbound = &dnsFixture{recordingProxyOutbound{id: OutboundIDDirect}}
					defer func() { defaultDirectOutbound = orig }()
				}
				j, _ := json.Marshal(env)
				r.UpdatePoliciesJSON(string(j))
				r.mu.Lock()
				r.outbounds["node:p"] = &dnsFixture{recordingProxyOutbound{id: "node:p"}}
				r.mu.Unlock()
				_, dec := r.DecideForFlow(10080, net.ParseIP("198.18.0.2"), 53, false)
				if !dec.Allow || (dec.DnsMode == DnsOverProxy) == direct {
					t.Fatal(dec)
				}
				fd, e := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_DGRAM, 0)
				if e != nil {
					t.Fatal(e)
				}
				defer syscall.Close(fd[1])
				syscall.SetNonblock(fd[0], true)
				ts, e := StartTunStack(r, fd[0], 1500)
				if e != nil {
					t.Fatal(e)
				}
				defer ts.Stop()
				ts.ownerLookup = func(int, string, int, string, int) int { return 10080 }
				syscall.SetsockoptTimeval(fd[1], syscall.SOL_SOCKET, syscall.SO_RCVTIMEO, &syscall.Timeval{Sec: 1})
				for i, qtype := range []byte{1, 28, 65} {
					port := 45000
					if !same {
						port += i
					}
					q := []byte{0, qtype, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'x', 4, 't', 'e', 's', 't', 0, 0, qtype, 0, 1}
					p := append([]byte{69, 0, 0, 0, 0, 1, 0, 0, 64, 17, 0, 0, 198, 18, 0, 1, 198, 18, 0, 2, 0, 0, 0, 53, 0, 0, 0, 0}, q...)
					put := binary.BigEndian.PutUint16
					put(p[2:], uint16(len(p)))
					put(p[20:], uint16(port))
					put(p[24:], uint16(len(p)-20))
					sum := 0
					for k := 0; k < 20; k += 2 {
						sum += int(binary.BigEndian.Uint16(p[k:]))
					}
					for sum > 65535 {
						sum = (sum & 65535) + (sum >> 16)
					}
					put(p[10:], ^uint16(sum))
					if _, e := syscall.Write(fd[1], p); e != nil {
						t.Fatal(e)
					}
					time.Sleep(5 * time.Millisecond)
				}
				got := map[byte]bool{}
				for len(got) < 3 {
					buf := make([]byte, 1500)
					n, e := syscall.Read(fd[1], buf)
					if e != nil {
						break
					}
					if n > 40 && buf[9] == 17 && buf[30]&128 != 0 {
						var m dns.Msg
						if m.Unpack(buf[28:n]) != nil || m.Rcode != 0 || len(m.Question) != 1 || m.Question[0].Qtype != uint16(buf[29]) {
							t.Fatal("wrong DNS response")
						}
						typ := buf[29]
						v4 := !direct
						if typ == 28 && v4 {
							if len(m.Answer) != 0 {
								t.Fatal("AAAA returned")
							}
						} else if len(m.Answer) != 1 {
							t.Fatal("missing answer", typ)
						}
						if typ == 65 {
							x := m.Answer[0].(*dns.HTTPS)
							if len(x.Value) < 2 || x.Value[0].String() != "h3,h2" || x.Value[1].String() != "192.0.2.8" || (len(x.Value) == 3) == v4 {
								t.Fatal(x)
							}
						}
						got[typ] = true
					}
				}
				t.Log("received", got)
				if len(got) != 3 || !got[1] {
					t.Error("missing DNS responses")
				}
			})
		}
	}

}

func TestProxyIPv4DNSAndTargetIsolation(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	defer r.health.StopAll()
	proxy := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}
	env := PoliciesEnvelope{ProxyIPv4Only: true, ProxyFeatureEnabled: true, ProxyDns: []string{"1.1.1.1", "2606:4700:4700::1111"}, ProxyNodes: []ProxyNodeConfig{{ID: "p", Protocol: "socks5", Host: "192.0.2.9", Port: 443}}, Rules: map[string]AppPolicyRule{"1": {Policy: PolicyWifiFirst, WifiOutbound: proxy}, "2": {Policy: PolicyCellularFirst, CellularOutbound: proxy}, "3": {Policy: PolicyWifiOnly}, "4": {Policy: PolicyCellularOnly}, "5": {Policy: PolicyBlockAll}}}
	applyAudit(r, env)
	for i := 0; i <= 5; i++ {
		_, d := r.DecideForFlow(i, net.ParseIP("2001:db8::8"), 443, true)
		if i == 0 || i == 5 {
			if d.Allow {
				t.Fatal("unexpected allow", i)
			}
			continue
		}
		if i <= 2 {
			if d.Allow || d.Reason != "proxy_ipv6_target_disabled" {
				t.Fatal(i, d)
			}
			continue
		}
		if !d.Allow || (d.Kind == KindWifi) != (i%2 == 1) || (d.NodeID == "p") != (i <= 2) {
			t.Fatal(i, d)
		}
	}

	r.mu.Lock()
	r.outbounds["node:p"] = &dnsFixture{recordingProxyOutbound{id: "node:p"}}
	r.mu.Unlock()
	pol, d := r.DecideForFlow(1, net.ParseIP("fd6e:6d65:7267::2"), 53, true)
	if d.DnsServer != "1.1.1.1" || d.Kind != KindWifi || d.NodeID != "p" {
		t.Fatal(d)
	}
	ts := &TunStack{router: r, stackID: nextTunStackID.Add(1)}
	a, b := net.Pipe()
	defer b.Close()
	b.SetDeadline(time.Now().Add(3 * time.Second))
	go ts.handleTCP(context.Background(), a, 1, pol, d, "fd6e:6d65:7267::2", 53, true)
	for _, typ := range []uint16{28, 1, 65} {
		var q dns.Msg
		q.SetQuestion("x.test.", typ)
		buf, _ := q.Pack()
		if e := binary.Write(b, binary.BigEndian, uint16(len(buf))); e != nil {
			t.Fatal(e)
		}
		b.Write(buf)
		var n uint16
		if e := binary.Read(b, binary.BigEndian, &n); e != nil {
			t.Fatal(e)
		}
		w := make([]byte, n)
		_, err := io.ReadFull(b, w)
		var m dns.Msg
		if err != nil || m.Unpack(w) != nil || m.Id != q.Id || (len(m.Answer) == 0) != (typ == 28) {
			t.Fatal("tcp dns", typ, err)
		}
	}
	r.ResetByUID(1)
	if _, e := b.Read(make([]byte, 2)); e != io.EOF {
		t.Fatal("session not retired", e)
	}
}
