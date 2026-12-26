package main

import (
	"sync/atomic"
	"testing"
)

type rankCloser struct{ closed atomic.Bool }

func (c *rankCloser) Close() error { c.closed.Store(true); return nil }
func TestAutomaticBackupOrder(t *testing.T) {
	for _, mode := range []string{"same", "backup", "primary", "manual", "endpoint"} {
		r := NewRouter()
		r.UpdateNetworks(dualReadyNetworks())
		ref := auditRef("a", "b", "c")
		ref.Binding = "group:active"
		ref.AutoGroup = mode != "manual"
		env := auditEnv(AppPolicyRule{Policy: PolicyWifiOnly, WifiOutbound: ref})
		env.ProbeEpoch = 7
		env.ProxyNodes[1].Host = "192.0.2.6"
		env.ProxyNodes = append(env.ProxyNodes, ProxyNodeConfig{ID: "c", Host: "192.0.2.7", Port: 1080, Protocol: "socks5"})
		applyAudit(r, env)
		pol, d := r.Decide(123, false)
		c := &rankCloser{}
		if _, ok := r.TrackConnIfCurrent(1, 123, d, pol, "TCP", "test", c); !ok {
			t.Fatal("track")
		}
		r.transfer(123, d, 4096, true)
		r.block(123, d, "test")
		if r.uidStats[123].WifiBytes != 4096 || r.uidStats[123].BlockedFlows != 1 {
			t.Fatal("before")
		}
		if mode != "same" {
			rule := env.Rules["123"]
			rule.WifiOutbound.NodeIDs = []string{"a", "c", "b"}
			if mode == "primary" {
				rule.WifiOutbound.NodeIDs = []string{"c", "a", "b"}
			}
			if mode == "endpoint" {
				env.ProxyNodes[0].Host = "192.0.2.8"
			}
			env.Rules["123"] = rule
		}
		applyAudit(r, env)
		_, next := r.Decide(123, false)
		t.Log("backup order changed", mode, "node before", d.NodeID, "after", next.NodeID, "closed", c.closed.Load(), "stats retained", r.uidStats[123] != nil)
		reset := mode != "same" && mode != "backup"
		if c.closed.Load() != reset || (r.uidStats[123] == nil) != reset {
			t.Error("incorrect session invalidation")
		}
		r.health.StopAll()
	}
}

func TestScopedProxyIsolation(t *testing.T) {
	for _, host := range []string{"fe80::1%wlan0", "[fe80::1%25eth0]"} {
		for _, only := range []bool{false, true} {
			if !proxyRestricted(host, only) || proxyReachable(host, dualReadyNetworks().Wifi) {
				t.Fatal(host)
			}
		}
	}
	if proxyRestricted("example.com", true) || proxyRestricted("::ffff:192.0.2.1", true) || proxyRestricted("2001:db8::1", false) || !proxyRestricted("[2001:db8::1]", true) {
		t.Fatal("family")
	}
}
