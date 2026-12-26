//go:build android

package main

import (
	"context"
	"github.com/miekg/dns"
	"net"
	"testing"
)

type refusedDatagram struct {
	Outbound
	advertise bool
}

func (o refusedDatagram) SupportsUDP() bool { return o.advertise }
func (o refusedDatagram) DialUDP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return nil, ErrUdpUnsupported
}

func TestBothUDPDenialsRecordedOnce(t *testing.T) {
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	applyAudit(r, auditEnv(AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: auditRef("a")}))
	ts := &TunStack{router: r}
	for j, advertise := range []bool{false, true} {
		r.outbounds["node:a"] = refusedDatagram{r.outbounds["node:a"], advertise}
		pol, dec := r.decidePacket(0, "UDP", 123, net.ParseIP("192.0.2.1"), 443, false)
		a, b := net.Pipe()
		ts.handleUDP(context.Background(), a, 123, pol, dec, "192.0.2.1", 443, false)
		b.Close()
		s := r.uidStats[123]
		if s == nil || s.LastBlockReason != "proxy_udp_unsupported_fail_closed" || s.BlockedFlows != int64(j+1) || s.BlockedFlows != r.blockedFlows.Load() || s.LastExit != "" {
			t.Fatal(s)
		}
	}
}

func TestOnlyRemoteDNSCounts(t *testing.T) {
	p := startAuditSocks5(t, "192.0.2.11", 0)
	r := NewRouter()
	defer r.health.StopAll()
	r.UpdateNetworks(dualReadyNetworks())
	env := auditEnv(AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: auditRef("a")})
	env.ProxyNodes[0].Host = "127.0.0.1"
	env.ProxyNodes[0].Port = p.port
	env.ProxyDns = []string{"192.0.2.53"}
	applyAudit(r, env)
	r.outbounds["node:a"] = auditLocalSocks{r.outbounds["node:a"]}
	ts := &TunStack{router: r}
	defer ts.dnsCache.stop()
	defer ts.dnsFlights.stop()
	pol, d := r.decidePacket(0, "UDP", 123, net.ParseIP("198.18.0.2"), 53, false)
	query := func(typ uint16) {
		q := makeAuditDNSQuery(77, "cache.test.", typ, false, false)
		if len(ts.answerDNS(context.Background(), 123, pol, d, q)) == 0 {
			t.Fatal("missing DNS answer")
		}
	}
	query(dns.TypeAAAA)
	if r.uidStats[123] != nil || r.wifiBytes.Load() != 0 {
		t.Fatal("local AAAA counted")
	}
	query(dns.TypeA)
	before := *r.uidStats[123]
	if before.LastExit != "WIFI_PROXY" || before.WifiBytes == 0 || len(ts.dnsCache.entries) == 0 {
		t.Fatal(before)
	}
	query(dns.TypeA)
	if *r.uidStats[123] != before {
		t.Fatal("cache counted")
	}
}

func TestAndroidExplicitDNSBoundary(t *testing.T) {
	var p PhysicalNet
	decodeLinkDNS(`{"explicit":true,"servers":[]}`, &p)
	if !p.ExplicitDNS || pickDns(p, KindWifi, false) != "" {
		t.Fatal(p)
	}
	decodeLinkDNS(`{"explicit":false,"servers":[]}`, &p)
	if p.ExplicitDNS || pickDns(p, KindWifi, false) == "" {
		t.Fatal(p)
	}
}
