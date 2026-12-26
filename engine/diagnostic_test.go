package main

import (
	"context"
	"encoding/json"
	"net"
	"strings"
	"sync"
	"testing"
)

func sessionTest(t *testing.T) {
	diagCommand(2)
	diagCommand(3)
	diagCommand(1)
	t.Cleanup(func() { diagCommand(2); diagCommand(3) })
}
func reportTest(t *testing.T) diagReport {
	t.Helper()
	var r diagReport
	if err := json.Unmarshal([]byte(diagCommand(4)), &r); err != nil {
		t.Fatal(err)
	}
	return r
}
func TestDiagPassiveDecision(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{Wifi: PhysicalNet{Handle: 2, HasV4: true}, Cellular: PhysicalNet{Handle: 3, HasV4: true}})
	ip := net.ParseIP("192.0.2.3")
	for p := 0; p <= 5; p++ {
		r.rules[4545] = AppPolicyRule{Policy: p}
		_, before := r.DecideForFlow(4545, ip, 443, false)
		sessionTest(t)
		_, after := r.decidePacket(0, "TCP", 4545, ip, 443, false)
		if after.trace == nil || before.trace != nil || before.Allow != after.Allow || before.Handle != after.Handle || before.Reason != after.Reason || before.OutboundID != after.OutboundID || before.DnsMode != after.DnsMode {
			t.Fatal(p)
		}
		if reportTest(t).Alerts != 0 {
			t.Fatal(p)
		}
		diagCommand(2)
	}
}
func TestDiagIsolation(t *testing.T) {
	sessionTest(t)
	m := activeDiag()
	p := PhysicalNet{Handle: 9, HasV4: true}
	d := allowDirectDecision(KindWifi, p, false, "wifi_only", false)
	rule := AppPolicyRule{Policy: PolicyCellularOnly}
	f := m.decision(3456, 2, "UDP", net.ParseIP("192.0.2.30"), 53, false, rule, NetworkState{Wifi: p}, d, false)
	diagBind(f.ctx(context.Background()), KindCellular, 4, "bound", "udp4")
	f.dns([]byte("secret.domain"), nil, "physical")
	diagPacket([]byte{0x60}, true)
	diagCommand(2)
	r := reportTest(t)
	if r.Alerts != 2 || r.TunBytes[3] != 1 || r.Total != 3 || r.Events[2].RCode != -1 {
		t.Fatal(r)
	}
	raw := diagCommand(4)
	for _, v := range []string{"secret.domain", "192.0.2.30", d.DnsServer} {
		if v != "" && strings.Contains(raw, v) {
			t.Fatal("sensitive field")
		}
	}
	diagCommand(1)
	f.note("late")
	if reportTest(t).Total != 0 {
		t.Fatal("late flow")
	}
	rule.Policy = PolicyWifiOnly
	rule.WifiOutbound = OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"n"}}
	if diagCheck(rule, NetworkState{Wifi: p}, d, false, 443, false) != "proxy_mismatch" {
		t.Fatal("direct")
	}
	d.NodeID = "n"
	d.OutboundID = "proxy"
	d.DnsMode = DnsOverProxy
	if diagCheck(rule, NetworkState{Wifi: p}, d, true, 443, true) != "proxy_ipv6" {
		t.Fatal("v6")
	}
}
func TestDiagBounded(t *testing.T) {
	sessionTest(t)
	var wg sync.WaitGroup
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 2500; j++ {
				diagMark("tick")
				if j%500 == 0 {
					diagCommand(0)
				}
			}
		}()
	}
	wg.Wait()
	r := reportTest(t)
	if len(r.Events) != diagLimit || r.Dropped != 10000-diagLimit || r.Counts["tick"] != 10000 {
		t.Fatal(r.Total)
	}
}
