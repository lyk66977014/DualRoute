package main

import (
	"context"
	"errors"
	"github.com/miekg/dns"
	"io"
	"net"
	"sync/atomic"
	"testing"
	"time"
)

func TestChangeProxyFamily(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	defer r.health.StopAll()
	env := PoliciesEnvelope{ProxyFeatureEnabled: true, ProxyNodes: []ProxyNodeConfig{{ID: "p", Protocol: "socks5", Host: "192.0.2.9", Port: 443}}, Rules: map[string]AppPolicyRule{"1": {Policy: PolicyWifiFirst, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}}, "2": {Policy: PolicyCellularOnly}}}
	applyAudit(r, env)
	pol, v6 := r.DecideForFlow(1, net.ParseIP("2001:db8::8"), 443, true)
	_, direct := r.DecideForFlow(2, net.ParseIP("2001:db8::8"), 443, true)
	if !v6.Allow || !direct.Allow {
		t.Fatal("dual stack not available")
	}
	sock, peer := net.Pipe()
	defer peer.Close()
	if _, ok := r.TrackConnIfCurrent(1, 1, v6, pol, "TCP", "test", sock); !ok {
		t.Fatal("track")
	}
	env.ProxyIPv4Only = true
	applyAudit(r, env)
	peer.SetReadDeadline(time.Now().Add(time.Second))
	if _, err := peer.Read(make([]byte, 1)); err != io.EOF || r.decisionCurrent(1, v6) || !r.decisionCurrent(2, direct) {
		t.Fatal("family change retires wrong flows", err)
	}
	_, deny := r.DecideForFlow(1, net.ParseIP("2001:db8::8"), 443, true)
	if deny.Allow || deny.Reason != "proxy_ipv6_target_disabled" {
		t.Fatal("v6 escape", deny)
	}
	env.ProxyIPv4Only = false
	applyAudit(r, env)
	_, new6 := r.DecideForFlow(1, net.ParseIP("2001:db8::8"), 443, true)
	if !new6.Allow || new6.NodeID != "p" {
		t.Fatal("v6 not restored")
	}
}

func TestIPv4DNSNeverSubstitutesResolver(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	defer r.health.StopAll()
	env := PoliciesEnvelope{ProxyIPv4Only: true, ProxyFeatureEnabled: true, ProxyDns: []string{"2001:db8::53"}, ProxyNodes: []ProxyNodeConfig{{ID: "p", Protocol: "socks5", Host: "192.0.2.10", Port: 443}}, Rules: map[string]AppPolicyRule{"1": {Policy: PolicyWifiFirst, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}}}}
	applyAudit(r, env)
	_, d := r.DecideForFlow(1, net.ParseIP("198.18.0.2"), 53, false)
	if d.Allow || d.Reason != "proxy_dns_no_ipv4" {
		t.Fatal(d)
	}
	_, d = r.DecideForFlow(1, net.ParseIP("192.0.2.1"), 443, false)
	if !d.Allow || d.NodeID != "p" || d.Kind != KindWifi {
		t.Fatal("IPv4 proxy target unavailable", d)
	}
	env.ProxyNodes[0].Host = "2001:db8::10"
	applyAudit(r, env)
	for _, port := range []int{53, 443} {
		_, d = r.DecideForFlow(1, net.ParseIP("192.0.2.1"), port, false)
		if d.Allow {
			t.Fatal("disabled v6 peer must not cause direct fallback", d)
		}
	}
	env.ProxyIPv4Only = false
	applyAudit(r, env)
	_, d = r.DecideForFlow(1, net.ParseIP("192.0.2.1"), 443, false)
	if !d.Allow || d.NodeID != "p" {
		t.Fatal("v6 peer not restored", d)
	}
}
func TestFilterDNSHints(t *testing.T) {
	var m dns.Msg
	m.SetQuestion("x.test.", 65)
	m.Response = true
	m.AuthenticatedData = true
	for _, s := range []string{"x.test. 30 IN HTTPS 1 . mandatory=ipv6hint ipv6hint=2001:db8::8", "x.test. 30 IN HTTPS 2 . alpn=h3,h2 ipv4hint=192.0.2.8 ipv6hint=2001:db8::8"} {
		rr, err := dns.NewRR(s)
		if err != nil {
			t.Fatal(err)
		}
		m.Answer = append(m.Answer, rr)
	}
	rr, _ := dns.NewRR("x.test. 30 IN AAAA 2001:db8::1")
	m.Extra = []dns.RR{rr}
	wire, _ := m.Pack()
	var res dns.Msg
	if res.Unpack(filterProxyAnswer(wire)) != nil || res.AuthenticatedData || len(res.Answer) != 1 || len(res.Extra) != 0 || len(res.Answer[0].(*dns.HTTPS).Value) != 2 {
		t.Fatal(res.String())
	}
}

type familyTraceRecorder struct {
	failingOutbound
	v4, v6 atomic.Int32
}

func (o *familyTraceRecorder) DialTCP(_ context.Context, _ PhysicalDialer, t TargetAddr) (net.Conn, error) {
	if t.IsV6 {
		o.v6.Add(1)
	} else {
		o.v4.Add(1)
	}
	return nil, errors.New("test endpoint")
}
func TestManualExitProbeRespectsIPv4Only(t *testing.T) {
	ob := &familyTraceRecorder{}
	probeProxyExit(context.Background(), nil, ob, true)
	if ob.v4.Load() != 1 || ob.v6.Load() != 0 {
		t.Fatal("unexpected v6 trace")
	}
	probeProxyExit(context.Background(), nil, ob, false)
	if ob.v4.Load() != 2 || ob.v6.Load() != 1 {
		t.Fatal("dual-stack trace unavailable")
	}
	if !ipv6ProbeAddress("https://[2001:db8::5]/") || ipv6ProbeAddress("https://example.com:443/") {
		t.Fatal("probe URL address family")
	}
}
