package main

import (
	"encoding/json"
	"net"
	"testing"
)

type mockCloser struct {
	closed bool
}

func (m *mockCloser) Close() error {
	m.closed = true
	return nil
}

func TestSixPolicyMatrix(t *testing.T) {
	r := NewRouter()
	r.UpdatePoliciesJSON(`{"10001":1,"10002":2,"10003":3,"10004":4,"10005":5}`)

	bothUp := NetworkState{
		Wifi:     PhysicalNet{Handle: 101, HasV4: true, HasV6: true, Dns: []string{"192.168.1.1"}},
		Cellular: PhysicalNet{Handle: 202, HasV4: true, HasV6: true, Dns: []string{"8.8.8.8"}},
	}
	wifiOnly := NetworkState{
		Wifi: PhysicalNet{Handle: 101, HasV4: true, HasV6: false, Dns: []string{"192.168.1.1"}},
	}
	cellOnly := NetworkState{
		Cellular: PhysicalNet{Handle: 202, HasV4: true, HasV6: true, Dns: []string{"8.8.8.8"}},
	}
	ethOnly := NetworkState{
		Other: PhysicalNet{Handle: 303, HasV4: true, HasV6: false},
	}
	noneUp := NetworkState{}

	cases := []struct {
		name      string
		ns        NetworkState
		uid       int
		isV6      bool
		wantAllow bool
		wantKind  NetKind
	}{
		// Dual networks up
		{"both_wifi_only", bothUp, 10001, false, true, KindWifi},
		{"both_cell_only", bothUp, 10002, false, true, KindCellular},
		{"both_wifi_first", bothUp, 10003, false, true, KindWifi},
		{"both_cell_first", bothUp, 10004, false, true, KindCellular},
		{"both_block_all", bothUp, 10005, false, false, KindNone},
		{"both_block_all_v6", bothUp, 10005, true, false, KindNone},

		// Only Wi-Fi up (IPv4 only)
		{"wifi_only_net_wifi_only", wifiOnly, 10001, false, true, KindWifi},
		{"wifi_only_net_wifi_only_v6_no_v6", wifiOnly, 10001, true, false, KindNone},
		{"wifi_only_net_cell_only_strict_deny", wifiOnly, 10002, false, false, KindNone},
		{"wifi_only_net_wifi_first", wifiOnly, 10003, false, true, KindWifi},
		{"wifi_only_net_cell_first_fallback_wifi", wifiOnly, 10004, false, true, KindWifi},
		{"wifi_only_net_block_all", wifiOnly, 10005, false, false, KindNone},

		// Only Cellular up
		{"cell_only_net_wifi_only_strict_deny", cellOnly, 10001, false, false, KindNone},
		{"cell_only_net_cell_only", cellOnly, 10002, false, true, KindCellular},
		{"cell_only_net_wifi_first_fallback_cell", cellOnly, 10003, false, true, KindCellular},
		{"cell_only_net_cell_first", cellOnly, 10004, false, true, KindCellular},
		{"cell_only_net_block_all", cellOnly, 10005, false, false, KindNone},

		// Only Ethernet/Other up: strict modes & block MUST deny; priority modes may fallback
		{"eth_only_wifi_only_strict_deny", ethOnly, 10001, false, false, KindNone},
		{"eth_only_cell_only_strict_deny", ethOnly, 10002, false, false, KindNone},
		{"eth_only_block_all_deny", ethOnly, 10005, false, false, KindNone},
		{"eth_only_wifi_first_fallback_other", ethOnly, 10003, false, true, KindOther},

		// None up
		{"none_wifi_first", noneUp, 10003, false, false, KindNone},
		{"none_cell_first", noneUp, 10004, false, false, KindNone},

		// Fail-closed security checks
		{"unknown_uid_fail_closed", bothUp, -1, false, false, KindNone},
		{"unmanaged_uid_fail_closed", bothUp, 19999, false, false, KindNone},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			r.UpdateNetworks(tc.ns)
			_, dec := r.Decide(tc.uid, tc.isV6)
			if dec.Allow != tc.wantAllow || dec.Kind != tc.wantKind {
				t.Fatalf("got allow=%v kind=%s (reason=%s), want allow=%v kind=%s",
					dec.Allow, dec.Kind, dec.Reason, tc.wantAllow, tc.wantKind)
			}
		})
	}
}

func TestV3EnvelopeLanBypassAndFallbackReset(t *testing.T) {
	r := NewRouter()
	r.UpdatePoliciesJSON(`{
		"lanBypass": true,
		"proxyFeatureEnabled": false,
		"rules": {
			"10001": {"policy": 1, "wifiOutbound": {"type":"DIRECT"}, "cellularOutbound": {"type":"DIRECT"}},
			"10002": {"policy": 2, "wifiOutbound": {"type":"DIRECT"}, "cellularOutbound": {"type":"DIRECT"}},
			"10003": {"policy": 3, "wifiOutbound": {"type":"DIRECT"}, "cellularOutbound": {"type":"DIRECT"}},
			"10004": {"policy": 4, "wifiOutbound": {"type":"DIRECT"}, "cellularOutbound": {"type":"DIRECT"}},
			"10005": {"policy": 5}
		}
	}`)
	r.UpdateNetworks(NetworkState{
		Wifi:     PhysicalNet{Handle: 101, HasV4: true, HasV6: true, Dns: []string{"192.168.1.1"}},
		Cellular: PhysicalNet{Handle: 202, HasV4: true, HasV6: true, Dns: []string{"1.1.1.1"}},
	})

	lanIP := net.ParseIP("192.168.1.1")
	tunIP := net.ParseIP("198.18.0.2")

	// CELLULAR_FIRST hitting LAN IP with lanBypass=true -> goes direct to Wi-Fi LAN
	_, dec := r.DecideForTarget(10004, lanIP, false)
	if !dec.Allow || dec.Kind != KindWifi || !dec.IsLanBypass {
		t.Fatalf("expected CELLULAR_FIRST LAN bypass via Wi-Fi, got %+v", dec)
	}
	// CELLULAR_ONLY MUST NEVER bypass LAN to Wi-Fi!
	_, dec = r.DecideForTarget(10002, lanIP, false)
	if !dec.Allow || dec.Kind != KindCellular || dec.IsLanBypass {
		t.Fatalf("CELLULAR_ONLY leaked to LAN bypass: %+v", dec)
	}
	// BLOCK_ALL MUST NEVER bypass LAN!
	_, dec = r.DecideForTarget(10005, lanIP, false)
	if dec.Allow {
		t.Fatalf("BLOCK_ALL leaked to LAN bypass: %+v", dec)
	}
	// 198.18.0.2 (TUN DNS range) MUST NOT be treated as LAN IP
	if isLanIP(tunIP) {
		t.Fatalf("198.18.0.2 must not be classified as LAN IP")
	}

	// Verify ResetFallbackForRecoveredKind ONLY resets non-preferred fallback connections
	wifiPrimary := &mockCloser{}
	wifiFallbackCell := &mockCloser{}
	cellOnlyConn := &mockCloser{}
	r.TrackConn(10003, RouteDecision{Kind: KindWifi, Handle: 101, OutboundID: OutboundIDDirect, PathKey: "WIFI:direct"}, PolicyWifiFirst, wifiPrimary)
	r.TrackConn(10003, RouteDecision{Kind: KindCellular, Handle: 202, OutboundID: OutboundIDDirect, PathKey: "CELLULAR:direct", RuleGen: r.uidRuleGens[10003]}, PolicyWifiFirst, wifiFallbackCell)
	r.TrackConn(10002, RouteDecision{Kind: KindCellular, Handle: 202, OutboundID: OutboundIDDirect, PathKey: "CELLULAR:direct"}, PolicyCellularOnly, cellOnlyConn)

	closed := r.ResetFallbackForRecoveredKind(KindWifi)
	if closed != 1 || !wifiFallbackCell.closed || wifiPrimary.closed || cellOnlyConn.closed {
		t.Fatalf("unexpected fallback reset result: closed=%d fallback=%v primary=%v cellOnly=%v",
			closed, wifiFallbackCell.closed, wifiPrimary.closed, cellOnlyConn.closed)
	}

	// Verify per-UID traffic stats serialization
	r.AddBytesForUID(10002, KindCellular, 4096)
	var stats EngineStats
	if err := json.Unmarshal([]byte(r.StatsJSON()), &stats); err != nil {
		t.Fatalf("StatsJSON parse failed: %v", err)
	}
	if stats.UidStats["10002"].CellularBytes != 4096 || stats.UidStats["10002"].LastExit != "CELLULAR" {
		t.Fatalf("unexpected uidStats for 10002: %+v", stats.UidStats["10002"])
	}
}
