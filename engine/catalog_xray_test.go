//go:build with_xray

package main

import "testing"

func TestTemporaryAndBoundXraySlotsHaveIndependentLifetimes(t *testing.T) {
	cfg := ProxyNodeConfig{ID: "a", Protocol: "vless", Host: "127.0.0.1", Port: 443, Network: "tcp", UUID: "11111111-2222-3333-4444-555555555555"}
	active := buildXrayOutbound(cfg).(*XrayOutbound)
	test := buildXrayOutbound(cfg).(*XrayOutbound)
	defer active.Close()
	defer test.Close()
	if len(active.slots) != 0 {
		t.Fatal("eager startup")
	}
	wifi := &countingPhysDialer{kind: KindWifi, handle: 1}
	cell := &countingPhysDialer{kind: KindCellular, handle: 2}
	if _, err := test.getOrStartInstance(wifi); err != nil {
		t.Fatal(err)
	}
	first, err := active.getOrStartInstance(wifi)
	if err != nil {
		t.Fatal(err)
	}
	second, err := active.getOrStartInstance(wifi)
	if err != nil || first != second {
		t.Fatal("instance not reused")
	}
	if _, err := active.getOrStartInstance(cell); err != nil {
		t.Fatal(err)
	}
	token := active.slots[KindWifi].token
	if token == test.slots[KindWifi].token {
		t.Fatal("token collision")
	}
	test.Close()
	active.releaseUnusedPaths(map[PathHealthKey]bool{{Kind: KindWifi, NodeID: "a"}: true})
	xrayDialerInst.mu.RLock()
	registered := xrayDialerInst.dialers[token]
	xrayDialerInst.mu.RUnlock()
	if registered != wifi || len(active.slots) != 1 {
		t.Fatal("wrong physical path closed")
	}
	active.Close()
	if len(active.slots) != 0 {
		t.Fatal("retained instance")
	}
	if _, err := active.getOrStartInstance(wifi); err == nil {
		t.Fatal("closed instance reopened")
	}
}

func TestLostHandleReleasesInstance(t *testing.T) {
	r, _ := lifetimeRouter([]string{"a"}, KindWifi)
	cfg := ProxyNodeConfig{ID: "a", Protocol: "vless", Host: "127.0.0.1", Port: 443, Network: "tcp", UUID: "11111111-2222-3333-4444-555555555555"}
	x := buildXrayOutbound(cfg).(*XrayOutbound)
	defer x.Close()
	r.outbounds["node:a"] = x
	p := &countingPhysDialer{kind: KindWifi, handle: r.nets.Wifi.Handle}
	if _, err := x.getOrStartInstance(p); err != nil {
		t.Fatal(err)
	}
	cell := &countingPhysDialer{kind: KindCellular, handle: r.nets.Cellular.Handle}
	if _, err := x.getOrStartInstance(cell); err != nil {
		t.Fatal(err)
	}
	ns := dualReadyNetworks()
	ns.Wifi = PhysicalNet{}
	r.UpdateNetworks(ns)
	r.ResetByNetwork(p.handle)
	if len(x.slots) != 1 {
		t.Fatal("wrong slot count", len(x.slots))
	}
	if _, err := x.getOrStartInstance(p); err == nil {
		t.Fatal("stale handle revived")
	}
	r.UpdatePoliciesJSON("{}")
	if len(x.slots) != 0 {
		t.Fatal("slots leaked")
	}
}
