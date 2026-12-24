package main

import (
	"context"
	"encoding/json"
	"net"
	"sync/atomic"
	"testing"
)

type stubCloser struct {
	closed atomic.Bool
}

func (s *stubCloser) Close() error {
	s.closed.Store(true)
	return nil
}

type noopPhysDialer struct {
	kind   NetKind
	handle uint64
}

func (n *noopPhysDialer) NetKind() NetKind     { return n.kind }
func (n *noopPhysDialer) NetHandle() uint64    { return n.handle }
func (n *noopPhysDialer) DnsServers() []string { return []string{"1.1.1.1"} }
func (n *noopPhysDialer) HasV4() bool          { return true }
func (n *noopPhysDialer) HasV6() bool          { return false }
func (n *noopPhysDialer) DialContext(_ context.Context, _, _ string) (net.Conn, error) {
	return nil, net.ErrClosed
}
func (n *noopPhysDialer) ListenPacket(_ context.Context, _ string) (net.PacketConn, error) {
	return nil, net.ErrClosed
}
func (n *noopPhysDialer) ResolveIP(_ context.Context, host string, _ bool) ([]net.IP, error) {
	if ip := net.ParseIP(host); ip != nil {
		return []net.IP{ip}, nil
	}
	return []net.IP{net.ParseIP("127.0.0.1")}, nil
}

func TestUpdatePoliciesReusesUnchangedOutbounds(t *testing.T) {
	r := NewRouter()
	nodeA := ProxyNodeConfig{
		ID: "nodeA", Name: "Node A", Protocol: "socks5", Host: "127.0.0.1", Port: 18081, UdpEnabled: true,
	}
	nodeB := ProxyNodeConfig{
		ID: "nodeB", Name: "Node B", Protocol: "http", Host: "127.0.0.1", Port: 18082, UdpEnabled: false,
	}
	env1 := PoliciesEnvelope{
		LanBypass:           true,
		ProxyFeatureEnabled: true,
		ProxyNodes:          []ProxyNodeConfig{nodeA, nodeB},
		Rules: map[string]AppPolicyRule{
			"10001": {
				Policy:       PolicyWifiFirst,
				WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"nodeA"}},
			},
		},
	}
	b1, _ := json.Marshal(env1)
	r.UpdatePoliciesJSON(string(b1))

	obA1, okA1 := r.OutboundFor("node:nodeA")
	obB1, okB1 := r.OutboundFor("node:nodeB")
	if !okA1 || !okB1 || obA1 == nil || obB1 == nil {
		t.Fatalf("expected both outbounds built")
	}

	// Modify an unrelated rule and nodeB port; nodeA is untouched and must keep exact same instance.
	nodeBModified := nodeB
	nodeBModified.Port = 18099
	env2 := PoliciesEnvelope{
		LanBypass:           false,
		ProxyFeatureEnabled: true,
		ProxyNodes:          []ProxyNodeConfig{nodeA, nodeBModified},
		Rules: map[string]AppPolicyRule{
			"10001": {
				Policy:       PolicyWifiFirst,
				WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"nodeA"}},
			},
			"10002": {
				Policy: PolicyCellularOnly,
			},
		},
	}
	b2, _ := json.Marshal(env2)
	r.UpdatePoliciesJSON(string(b2))

	obA2, okA2 := r.OutboundFor("node:nodeA")
	obB2, okB2 := r.OutboundFor("node:nodeB")
	if !okA2 || !okB2 {
		t.Fatalf("expected both outbounds present after reload")
	}
	if obA2 != obA1 {
		t.Fatalf("expected unchanged nodeA outbound instance to be reused")
	}
	if obB2 == obB1 {
		t.Fatalf("expected modified nodeB outbound instance to be recreated")
	}
}

func TestBackupNodeRecoveryDoesNotResetPrimaryConnections(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	env := PoliciesEnvelope{
		ProxyFeatureEnabled: true,
		ProxyNodes: []ProxyNodeConfig{
			{ID: "primary", Name: "Primary", Protocol: "socks5", Host: "127.0.0.1", Port: 18081},
			{ID: "backup", Name: "Backup", Protocol: "socks5", Host: "127.0.0.1", Port: 18082},
		},
		Rules: map[string]AppPolicyRule{
			"10050": {
				Policy:       PolicyWifiFirst,
				WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"primary", "backup"}},
			},
		},
	}
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))

	primaryConn := &stubCloser{}
	backupConn := &stubCloser{}
	cellFallbackConn := &stubCloser{}

	r.TrackConn(10050, RouteDecision{Kind: KindWifi, NodeID: "primary", PathKey: "WIFI:node:primary"}, PolicyWifiFirst, primaryConn)
	r.TrackConn(10050, RouteDecision{Kind: KindWifi, NodeID: "backup", PathKey: "WIFI:node:backup", RuleGen: r.uidRuleGens[10050]}, PolicyWifiFirst, backupConn)
	r.TrackConn(10050, RouteDecision{Kind: KindCellular, NodeID: "", PathKey: "CELLULAR:direct", RuleGen: r.uidRuleGens[10050]}, PolicyWifiFirst, cellFallbackConn)

	// 1. Backup recovers while Primary is healthy: Primary MUST stay alive, Cellular fallback SHOULD migrate!
	closed := r.ResetConnectionsForNodeRecovery(KindWifi, "backup")
	if closed != 1 {
		t.Fatalf("expected 1 closed conn (cellular fallback only), got %d", closed)
	}
	if primaryConn.closed.Load() {
		t.Fatalf("backup recovery MUST NOT reset active primary connection")
	}
	if backupConn.closed.Load() {
		t.Fatalf("backup recovery MUST NOT reset existing backup connection")
	}
	if !cellFallbackConn.closed.Load() {
		t.Fatalf("expected cellular fallback connection to be migrated on backup recovery")
	}

	// 2. Primary recovers: Backup connection MUST be reset back to Primary, Primary stays alive!
	closed2 := r.ResetConnectionsForNodeRecovery(KindWifi, "primary")
	if closed2 != 1 {
		t.Fatalf("expected 1 closed conn (backup->primary), got %d", closed2)
	}
	if !backupConn.closed.Load() {
		t.Fatalf("expected lower-priority backup connection to be reset when primary recovers")
	}
	if primaryConn.closed.Load() {
		t.Fatalf("primary connection itself MUST NOT be reset")
	}
}

func TestProbeAllConfiguredNodesCoversUnboundWithoutRecoveryLoop(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{
		Wifi: PhysicalNet{Handle: 101, HasV4: true},
	})
	env := PoliciesEnvelope{
		ProxyFeatureEnabled: true,
		ProxyNodes: []ProxyNodeConfig{
			{ID: "bound1", Name: "Bound", Protocol: "socks5", Host: "127.0.0.1", Port: 19991},
			{ID: "unbound1", Name: "Unbound 1", Protocol: "socks5", Host: "203.0.113.1", Port: 19992},
			{ID: "unbound2", Name: "Unbound 2", Protocol: "http", Host: "203.0.113.2", Port: 19993},
			{ID: "notice1", Name: "剩余流量：100 GB", Protocol: "shadowsocks", Host: "127.0.0.1", Port: 53},
		},
		Rules: map[string]AppPolicyRule{
			"10001": {
				Policy:       PolicyWifiFirst,
				WifiOutbound: OutboundRef{Type: OutboundTypeProxy, NodeIDs: []string{"bound1"}},
			},
		},
	}
	env.ProbeEpoch = 1
	catalog := env.ProxyNodes
	env.ProxyNodes = catalog[:1]
	raw, _ := json.Marshal(env)
	r.UpdatePoliciesJSON(string(raw))

	r.probeCatalog(catalogProbe{Epoch: env.ProbeEpoch, Nodes: catalog}, func(k NetKind, pn PhysicalNet) PhysicalDialer {
		return &noopPhysDialer{kind: k, handle: pn.Handle}
	})

	snaps := r.health.Snapshots()
	for _, nid := range []string{"bound1", "unbound1", "unbound2"} {
		key := "WIFI:node:" + nid
		if _, ok := snaps[key]; !ok {
			t.Fatalf("expected health snapshot for %s, got snapshots=%v", key, snaps)
		}
	}
	if _, ok := snaps["WIFI:node:notice1"]; ok {
		t.Fatalf("expected loopback quota placeholder notice1 (127.0.0.1:53) to be skipped during probe")
	}

	// Verify unbound nodes did NOT spawn background recovery loops!
	r.health.mu.Lock()
	for _, nid := range []string{"unbound1", "unbound2"} {
		e := r.health.entries[PathHealthKey{Kind: KindWifi, NodeID: nid}]
		if e != nil && e.recoverCancel != nil {
			r.health.mu.Unlock()
			t.Fatalf("unbound node %s should NOT spawn a background recovery loop", nid)
		}
	}
	boundEntry := r.health.entries[PathHealthKey{Kind: KindWifi, NodeID: "bound1"}]
	hasBoundRecovery := boundEntry != nil && boundEntry.recoverCancel != nil
	r.health.mu.Unlock()
	if !hasBoundRecovery {
		t.Fatalf("expected bound node to start background recovery loop after failed probe")
	}
	r.health.StopAll()
}
