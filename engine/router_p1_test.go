package main

import (
	"net"
	"testing"
)

func dualReadyNetworks() NetworkState {
	return NetworkState{
		Wifi: PhysicalNet{
			Handle: 1001,
			HasV4:  true,
			HasV6:  true,
			Dns:    []string{"223.5.5.5", "2400:3200::1"},
		},
		Cellular: PhysicalNet{
			Handle: 2002,
			HasV4:  true,
			HasV6:  true,
			Dns:    []string{"1.1.1.1", "2606:4700:4700::1111"},
		},
	}
}

// P1 #1 acceptance: empty PROXY candidate list (last node deleted, empty subscription group, or
// restored rule before nodes imported) must NEVER silently downgrade to DIRECT on the same NIC.
func TestP1_EmptyProxySlot_NeverSilentlyDowngradesToDirect(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(dualReadyNetworks())
	r.UpdatePoliciesJSON(`{
		"lanBypass": true,
		"proxyFeatureEnabled": true,
		"proxyDns": ["1.1.1.1"],
		"proxyNodes": [],
		"rules": {
			"10001": {
				"policy": 1,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10002": {
				"policy": 2,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10003": {
				"policy": 3,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": false
			},
			"10004": {
				"policy": 4,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": false
			},
			"10005": {
				"policy": 3,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10006": {
				"policy": 4,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10007": {
				"policy": 3,
				"wifiOutbound": {"type": "PROXY", "nodeIds": []},
				"cellularOutbound": {"type": "PROXY", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10008": {
				"policy": 1,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			},
			"10009": {
				"policy": 2,
				"wifiOutbound": {"type": "DIRECT", "nodeIds": []},
				"cellularOutbound": {"type": "DIRECT", "nodeIds": []},
				"fallbackOnProxyFailure": true
			}
		}
	}`)

	dst := net.ParseIP("1.1.1.1")

	// 1) WIFI_ONLY + empty PROXY -> MUST BLOCK
	_, d1 := r.DecideForFlow(10001, dst, 443, false)
	if d1.Allow || d1.Reason != "wifi_proxy_unavailable" {
		t.Fatalf("WIFI_ONLY empty PROXY must block with wifi_proxy_unavailable, got %+v", d1)
	}

	// 2) CELLULAR_ONLY + empty PROXY -> MUST BLOCK
	_, d2 := r.DecideForFlow(10002, dst, 443, false)
	if d2.Allow || d2.Reason != "cellular_proxy_unavailable" {
		t.Fatalf("CELLULAR_ONLY empty PROXY must block with cellular_proxy_unavailable, got %+v", d2)
	}

	// 3) WIFI_FIRST + empty PROXY + fallbackOnProxyFailure=false -> MUST BLOCK
	_, d3 := r.DecideForFlow(10003, dst, 443, false)
	if d3.Allow || d3.Reason != "wifi_proxy_failed_no_fallback" {
		t.Fatalf("WIFI_FIRST empty PROXY no-fallback must block, got %+v", d3)
	}

	// 4) CELLULAR_FIRST + empty PROXY + fallbackOnProxyFailure=false -> MUST BLOCK
	_, d4 := r.DecideForFlow(10004, dst, 443, false)
	if d4.Allow || d4.Reason != "cell_proxy_failed_no_fallback" {
		t.Fatalf("CELLULAR_FIRST empty PROXY no-fallback must block, got %+v", d4)
	}

	// 5) WIFI_FIRST + empty PROXY + fallbackOnProxyFailure=true + Cellular DIRECT -> ONLY fallback to Cellular DIRECT
	_, d5 := r.DecideForFlow(10005, dst, 443, false)
	if !d5.Allow || d5.Kind != KindCellular || d5.OutboundID != OutboundIDDirect || d5.Reason != "wifi_first_proxy_fallback_cell" {
		t.Fatalf("WIFI_FIRST empty PROXY with fallback must use Cellular DIRECT, got %+v", d5)
	}

	// 6) CELLULAR_FIRST + empty PROXY + fallbackOnProxyFailure=true + Wi-Fi DIRECT -> ONLY fallback to Wi-Fi DIRECT
	_, d6 := r.DecideForFlow(10006, dst, 443, false)
	if !d6.Allow || d6.Kind != KindWifi || d6.OutboundID != OutboundIDDirect || d6.Reason != "cell_first_proxy_fallback_wifi" {
		t.Fatalf("CELLULAR_FIRST empty PROXY with fallback must use Wi-Fi DIRECT, got %+v", d6)
	}

	// 7) WIFI_FIRST + empty PROXY on BOTH slots + fallbackOnProxyFailure=true -> MUST BLOCK (neither slot downgrades)
	_, d7 := r.DecideForFlow(10007, dst, 443, false)
	if d7.Allow || d7.Reason != "wifi_first_no_network" {
		t.Fatalf("WIFI_FIRST empty PROXY on both slots must fail closed, got %+v", d7)
	}

	// 8) Explicit DIRECT on Wi-Fi and Cellular still works normally
	_, d8 := r.DecideForFlow(10008, dst, 443, false)
	if !d8.Allow || d8.Kind != KindWifi || d8.OutboundID != OutboundIDDirect {
		t.Fatalf("explicit WIFI_ONLY DIRECT must work, got %+v", d8)
	}
	_, d9 := r.DecideForFlow(10009, dst, 443, false)
	if !d9.Allow || d9.Kind != KindCellular || d9.OutboundID != OutboundIDDirect {
		t.Fatalf("explicit CELLULAR_ONLY DIRECT must work, got %+v", d9)
	}
}
