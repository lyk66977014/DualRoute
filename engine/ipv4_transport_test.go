package main

import (
	"context"
	"encoding/binary"
	"io"
	"net"
	"sync"
	"testing"
	"time"
)

func TestProxyFamilyScope(t *testing.T) {
	r := NewRouter()
	r.proxyIPv4Only = true
	r.nets.Wifi = PhysicalNet{Handle: 7, HasV4: true, HasV6: true}
	p, ok := r.proxyNetForKind(KindWifi)
	if !ok || p.HasV6 || !p.HasV4 || !r.nets.Wifi.HasV6 || r.proxyReachableLocked("2001:db8::1", r.nets.Wifi) {
		t.Fatal("proxy restriction escaped scope")
	}
	r.nets.Wifi.HasV4 = false
	if _, ok = r.proxyNetForKind(KindWifi); ok || r.proxyReachableLocked("node.example", r.nets.Wifi) {
		t.Fatal("no usable v4")
	}
	r.proxyIPv4Only = false
	if p, ok = r.proxyNetForKind(KindWifi); !ok || !p.HasV6 {
		t.Fatal("dual stack not restored")
	}
}

type dnsCapture struct {
	loopbackPhysicalDialer
	mu       sync.Mutex
	kinds    []uint16
	networks []string
}

func (d *dnsCapture) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	d.mu.Lock()
	d.networks = append(d.networks, network)
	d.mu.Unlock()
	a, b := net.Pipe()
	go func() {
		defer b.Close()
		var size [2]byte
		if _, err := io.ReadFull(b, size[:]); err != nil {
			return
		}
		q := make([]byte, binary.BigEndian.Uint16(size[:]))
		if _, err := io.ReadFull(b, q); err != nil {
			return
		}
		i := 12
		for i < len(q) && q[i] != 0 {
			i += int(q[i]) + 1
		}
		if i+5 > len(q) {
			return
		}
		d.mu.Lock()
		d.kinds = append(d.kinds, binary.BigEndian.Uint16(q[i+1:]))
		d.mu.Unlock()
		q[2] = 0x81
		q[3] = 0x80
		q[7] = 1
		q = append(q[:i+5], 0xc0, 12, 0, 1, 0, 1, 0, 0, 0, 30, 0, 4, 192, 0, 2, 1)
		for j := 8; j < 12; j++ {
			q[j] = 0
		}
		binary.BigEndian.PutUint16(size[:], uint16(len(q)))
		b.Write(append(size[:], q...))
	}()
	return a, nil
}
func TestBootstrapAOnly(t *testing.T) {
	d := &dnsCapture{loopbackPhysicalDialer: loopbackPhysicalDialer{hasV4: true, dns: []string{"2001:db8::53", "192.0.2.53"}}}
	ips, err := resolveViaPhysicalDialer(context.Background(), d, "node.example.", false)
	d.mu.Lock()
	defer d.mu.Unlock()
	if err != nil || len(ips) == 0 || len(d.kinds) == 0 {
		t.Fatal(err, d.kinds)
	}
	for _, k := range d.kinds {
		if k != 1 {
			t.Fatalf("unexpected DNS query types %v", d.kinds)
		}
	}
	for _, n := range d.networks {
		if n != "udp4" {
			t.Fatal(n)
		}
	}
}

func TestProxySwitchPreservesBothDirectPaths(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	defer r.health.StopAll()
	env := PoliciesEnvelope{ProxyFeatureEnabled: true, ProxyIPv4Only: true, ProxyNodes: []ProxyNodeConfig{{ID: "p", Host: "192.0.2.9", Port: 443, Protocol: "socks5"}}, Rules: map[string]AppPolicyRule{
		"1": {Policy: PolicyWifiOnly}, "2": {Policy: PolicyCellularOnly},
		"3": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}},
		"4": {Policy: PolicyCellularOnly, CellularOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}}}}
	applyAudit(r, env)
	for uid := 1; uid <= 4; uid++ {
		_, v6 := r.DecideForFlow(uid, net.ParseIP("2001:db8::1"), 443, true)
		_, v4 := r.DecideForFlow(uid, net.ParseIP("192.0.2.2"), 443, false)
		if v6.Allow != (uid <= 2) || !v4.Allow || v4.PhysNet.HasV6 != (uid <= 2) {
			t.Fatal(uid, v6, v4)
		}
	}
}

func TestBoundExitIsolatedAndCanceled(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	defer r.health.StopAll()
	r.recheckFactory = func(kind NetKind, p PhysicalNet) PhysicalDialer {
		if kind != KindWifi || p.HasV6 {
			t.Error("wrong physical network or address family")
		}
		return &loopbackPhysicalDialer{hasV4: true}
	}
	env := PoliciesEnvelope{ProxyIPv4Only: true, ProxyFeatureEnabled: true, ProxyNodes: []ProxyNodeConfig{{ID: "p", Host: "192.0.2.9", Port: 443, Protocol: "socks5"}}, Rules: map[string]AppPolicyRule{
		"1": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}}}}
	applyAudit(r, env)
	if len(r.exitChecks) != 0 {
		t.Fatal("probe while stopped")
	}
	ob := &familyTraceRecorder{}
	r.outbounds["node:p"] = ob
	r.running.Store(true)
	defer func() { r.running.Store(false); r.syncExits() }()
	key := PathHealthKey{Kind: KindWifi, NodeID: "p"}
	r.syncExits()
	for i := 0; i < 100; i++ {
		r.mu.RLock()
		c := r.exitChecks[key]
		retry := c != nil && c.state == "retry"
		r.mu.RUnlock()
		if retry {
			break
		}
		time.Sleep(5 * time.Millisecond)
	}
	for i := 0; i < 10; i++ {
		r.syncExits()
	}
	if ob.v4.Load() != 1 || ob.v6.Load() != 0 || !r.health.IsHealthy(KindWifi, "p") {
		t.Fatal("exit affected health or queried repeatedly")
	}
	r.UpdateNetworks(NetworkState{})
	if len(r.exitChecks) != 0 {
		t.Fatal("exit survived network loss")
	}
}

func TestDirectIPv6Matrix(t *testing.T) {
	proxy := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}
	for _, wifi := range []bool{true, false} {
		only, first, kind := PolicyCellularOnly, PolicyCellularFirst, KindCellular
		mixed, rev := AppPolicyRule{WifiOutbound: proxy}, AppPolicyRule{CellularOutbound: proxy}
		if wifi {
			only, first, kind = PolicyWifiOnly, PolicyWifiFirst, KindWifi
			mixed, rev = rev, mixed
		}
		mixed.Policy = first
		rev.Policy = first
		r := NewRouter()
		env := PoliciesEnvelope{ProxyFeatureEnabled: true, ProxyNodes: []ProxyNodeConfig{{ID: "p", Host: "192.0.2.9", Port: 443, Protocol: "socks5"}},
			Rules: map[string]AppPolicyRule{"1": {Policy: only}, "2": mixed, "3": rev}}
		for _, family := range []bool{false, true, false} {
			env.ProxyIPv4Only = family
			applyAudit(r, env)
			for _, v4 := range []bool{true, false} {
				ns := dualReadyNetworks()
				ns.Wifi.HasV4 = v4
				ns.Cellular.HasV4 = v4
				r.UpdateNetworks(ns)
				for _, port := range []int{53, 443, 853} {
					for _, uid := range []int{1, 2} {
						_, d := r.DecideForFlow(uid, net.ParseIP("2001:db8::2"), port, true)
						if !d.Allow || d.Kind != kind || d.ProxyIPv4Only || !d.PhysNet.HasV6 || d.NodeID != "" {
							t.Fatal(wifi, family, v4, port, uid, d)
						}
					}
					if port != 53 && family {
						_, d := r.DecideForFlow(3, net.ParseIP("2001:db8::2"), port, true)
						if d.Allow {
							t.Fatal("proxy v6 crossed networks", d)
						}
					}
				}
				if wifi {
					ns.Wifi = PhysicalNet{}
				} else {
					ns.Cellular = PhysicalNet{}
				}
				r.UpdateNetworks(ns)
				_, strict := r.Decide(1, true)
				_, alternate := r.Decide(3, true)
				if strict.Allow || !alternate.Allow || alternate.Kind == kind || alternate.ProxyIPv4Only || !alternate.PhysNet.HasV6 {
					t.Fatal("loss", strict, alternate)
				}
			}
		}
		r.health.StopAll()
	}
}

func TestRestrictedBackupProxyCannotBecomeOtherDirect(t *testing.T) {
	proxy := OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"p"}}
	for _, wifiDown := range []bool{true, false} {
		for _, v6Host := range []bool{true, false} {
			r := NewRouter()
			ns := dualReadyNetworks()
			ns.Other = PhysicalNet{Handle: 3003, HasV4: true, HasV6: true}
			host := "2001:db8::9"
			if !v6Host {
				host = "node.example"
				ns.Wifi.HasV4 = false
				ns.Cellular.HasV4 = false
			}
			rule := AppPolicyRule{Policy: PolicyWifiFirst, CellularOutbound: proxy}
			if wifiDown {
				ns.Wifi = PhysicalNet{}
			} else {
				ns.Cellular = PhysicalNet{}
				rule = AppPolicyRule{Policy: PolicyCellularFirst, WifiOutbound: proxy}
			}
			r.UpdateNetworks(ns)
			env := PoliciesEnvelope{ProxyFeatureEnabled: true, ProxyIPv4Only: true, ProxyNodes: []ProxyNodeConfig{{ID: "p", Host: host, Port: 443, Protocol: "socks5"}}, Rules: map[string]AppPolicyRule{"1": rule}}
			applyAudit(r, env)
			for _, v6 := range []bool{false, true} {
				if _, d := r.Decide(1, v6); d.Allow {
					t.Fatal("unexpected direct egress", d.Kind, d.Reason)
				}
			}
			env.ProxyIPv4Only = false
			applyAudit(r, env)
			if _, d := r.Decide(1, true); !d.Allow || d.NodeID != "p" {
				t.Fatal("proxy not restored", d)
			}
			r.health.StopAll()
		}
	}
}
