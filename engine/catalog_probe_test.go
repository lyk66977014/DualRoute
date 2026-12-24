package main

import (
	"context"
	"encoding/json"
	"sync/atomic"
	"testing"
	"time"
)

func TestCatalogIdleManualAndStaleEpoch(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{Wifi: PhysicalNet{Handle: 1, HasV4: true}, Cellular: PhysicalNet{Handle: 2, HasV4: true}})
	r.UpdatePoliciesJSON(`{"rules":{},"probeEpoch":7}`)
	n := ProxyNodeConfig{ID: "manual", Name: "manual", Protocol: "socks5", Host: "192.0.2.1", Port: 1080}
	var calls atomic.Int32
	factory := func(k NetKind, p PhysicalNet) PhysicalDialer {
		calls.Add(1)
		return &noopPhysDialer{kind: k, handle: p.Handle}
	}
	req := catalogProbe{Epoch: 6, Nodes: []ProxyNodeConfig{n}}
	r.probeCatalog(req, factory)
	if calls.Load() != 0 {
		t.Fatal("obsolete snapshot dialed")
	}
	req.Epoch = 7
	req.Cellular = true
	r.probeCatalog(req, factory)
	if calls.Load() != 1 || len(r.nodeConfigs) != 0 || len(r.outbounds) != 1 {
		t.Fatal("temporary node retained or extra physical network probed")
	}
	e := r.health.entries[PathHealthKey{Kind: KindCellular, NodeID: n.ID}]
	if e == nil || e.recoverCancel != nil {
		t.Fatal("expected result without recovery task")
	}
	r.UpdatePoliciesJSON(`{"rules":{},"probeEpoch":8}`)
	if len(r.health.Snapshots()) != 0 {
		t.Fatal("idle state retained stale health")
	}
}

type blockingProbe struct {
	Outbound
	started chan struct{}
	closed  atomic.Bool
}

func (b *blockingProbe) Probe(ctx context.Context, _ PhysicalDialer) error {
	close(b.started)
	<-ctx.Done()
	return ctx.Err()
}
func (b *blockingProbe) Close() error { b.closed.Store(true); return nil }

func TestLastBindingCancelsActiveProbeNoRecoveryResurrection(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{Wifi: PhysicalNet{Handle: 1, HasV4: true}})
	n := ProxyNodeConfig{ID: "a", Name: "test", Protocol: "socks5", Host: "192.0.2.1", Port: 1080}
	env := PoliciesEnvelope{ProbeEpoch: 1, ProxyFeatureEnabled: true, ProxyNodes: []ProxyNodeConfig{n}, Rules: map[string]AppPolicyRule{"123": {Policy: PolicyWifiOnly, WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"a"}}}}}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))
	b := &blockingProbe{Outbound: r.outbounds["node:a"], started: make(chan struct{})}
	r.outbounds["node:a"] = b
	done := make(chan struct{})
	go func() {
		r.probeCatalog(catalogProbe{Epoch: 1, Nodes: env.ProxyNodes}, func(k NetKind, p PhysicalNet) PhysicalDialer { return &noopPhysDialer{kind: k, handle: p.Handle} })
		close(done)
	}()
	select {
	case <-b.started:
	case <-time.After(time.Second):
		t.Fatal("probe did not start")
	}
	r.UpdatePoliciesJSON(`{"rules":{},"probeEpoch":2}`)
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("probe not canceled")
	}
	if !b.closed.Load() || len(r.outbounds) != 1 || len(r.health.Snapshots()) != 0 {
		t.Fatal("stale resources")
	}
}

func TestExplicitProxyWithoutRuntimeNeverTurnsIntoDirect(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{Wifi: PhysicalNet{Handle: 1, HasV4: true}})
	r.UpdatePoliciesJSON(`{"rules":{"123":{"policy":1,"wifiOutbound":{"type":"PROXY","nodeIds":["absent"]}}},"proxyFeatureEnabled":false}`)
	_, dec := r.Decide(123, false)
	if dec.Allow {
		t.Fatalf("unexpected route: %+v", dec)
	}
}
