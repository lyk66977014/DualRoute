package main

import (
	"encoding/binary"
	"net"
	"testing"
)

// Regression test for an IPv4-only cellular link and a dual-stack Wi-Fi link.
// An IPv6 connection using CELLULAR_FIRST must fail fast without falling back to Wi-Fi.
func TestCellularFirst_IPv4OnlySim_NeverFallsBackIPv6ToWifi(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{
		Wifi: PhysicalNet{
			Handle: 1001,
			HasV4:  true,
			HasV6:  true,
			Dns:    []string{"223.5.5.5", "2400:3200::1"},
		},
		Cellular: PhysicalNet{
			Handle: 2002,
			HasV4:  true,
			HasV6:  false,
			Dns:    []string{"94.140.14.14", "2a10:50c0::ad1:ff"},
		},
	})
	r.UpdatePoliciesJSON(`{"version":5,"lanBypass":true,"proxyFeatureEnabled":false,"rules":{"10195":{"policy":4}}}`)

	// IPv4 traffic goes to Cellular primary
	_, d4 := r.DecideForFlow(10195, net.ParseIP("142.250.190.78"), 443, false)
	if !d4.Allow || d4.Kind != KindCellular || d4.Reason != "cell_first_primary" {
		t.Fatalf("expected IPv4 on CELLULAR, got %+v", d4)
	}

	// IPv6 traffic must fail fast without falling back to Wi-Fi.
	_, d6 := r.DecideForFlow(10195, net.ParseIP("2a00:1450:4009:c0b::5e"), 443, true)
	if d6.Allow || d6.Kind == KindWifi || d6.Reason != "cell_first_family_unsupported" {
		t.Fatalf("expected IPv6 rejected fast (no Wi-Fi fallback), got %+v", d6)
	}

	// Virtual IPv6 TUN DNS (fd6e:6d65:7267::2:53) MUST still route to Cellular using IPv4 DNS!
	_, ddns := r.DecideForFlow(10195, net.ParseIP("fd6e:6d65:7267::2"), 53, true)
	if !ddns.Allow || ddns.Kind != KindCellular || ddns.DnsServer != "94.140.14.14" {
		t.Fatalf("expected IPv6 virtual TUN DNS to route over IPv4 Cellular DNS 94.140.14.14, got %+v", ddns)
	}

	// When Cellular actually goes DOWN (Handle == 0), CELLULAR_FIRST still falls back to Wi-Fi!
	r.UpdateNetworks(NetworkState{
		Wifi: PhysicalNet{Handle: 1001, HasV4: true, HasV6: true, Dns: []string{"223.5.5.5"}},
	})
	_, dfb := r.DecideForFlow(10195, net.ParseIP("2a00:1450:4009:c0b::5e"), 443, true)
	if !dfb.Allow || dfb.Kind != KindWifi || dfb.Reason != "cell_first_fallback_wifi" {
		t.Fatalf("expected Wi-Fi fallback when Cellular is actually down, got %+v", dfb)
	}
}

func TestWifiFirst_IPv4OnlyWifi_NeverLeaksIPv6ToCellular(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{
		Wifi:     PhysicalNet{Handle: 1001, HasV4: true, HasV6: false, Dns: []string{"223.5.5.5"}},
		Cellular: PhysicalNet{Handle: 2002, HasV4: true, HasV6: true, Dns: []string{"1.1.1.1", "2606:4700:4700::1111"}},
	})
	r.UpdatePoliciesJSON(`{"version":5,"lanBypass":true,"proxyFeatureEnabled":false,"rules":{"10200":{"policy":3}}}`)

	_, d6 := r.DecideForFlow(10200, net.ParseIP("2409:8000::1"), 443, true)
	if d6.Allow || d6.Kind == KindCellular || d6.Reason != "wifi_first_family_unsupported" {
		t.Fatalf("expected IPv6 rejected fast instead of leaking to roaming Cellular, got %+v", d6)
	}
}

func TestDnsDirectSingleStackSuppression_AAAAOnIPv4Only(t *testing.T) {
	// Minimal RFC 1035 query for example.com AAAA (QTYPE=28)
	q := []byte{
		0xab, 0xcd, // ID
		0x01, 0x00, // RD=1
		0x00, 0x01, // QDCOUNT=1
		0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
		7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0,
		0x00, 0x1c, // QTYPE = AAAA (28)
		0x00, 0x01, // QCLASS = IN
	}
	qt, ok := extractDnsFirstQType(q)
	if !ok || qt != dnsTypeAAAA {
		t.Fatalf("expected AAAA (28), got %d ok=%v", qt, ok)
	}
	physV4Only := PhysicalNet{Handle: 1, HasV4: true, HasV6: false}
	if !shouldSuppressDirectDnsQType(physV4Only, qt) {
		t.Fatal("expected AAAA suppression on IPv4-only direct physical link")
	}
	if shouldSuppressDirectDnsQType(physV4Only, dnsTypeA) {
		t.Fatal("must NOT suppress A on IPv4-only link")
	}
	resp, ok := buildEmptyDnsNoError(q)
	if !ok || len(resp) != len(q) {
		t.Fatalf("unexpected empty NOERROR resp len=%d ok=%v", len(resp), ok)
	}
	if resp[0] != 0xab || resp[1] != 0xcd {
		t.Fatal("transaction ID mismatch")
	}
	if (resp[2] & 0x80) == 0 {
		t.Fatal("QR bit must be 1")
	}
	if (resp[3] & 0x0f) != 0 {
		t.Fatal("RCODE must be NOERROR (0)")
	}
	if binary.BigEndian.Uint16(resp[6:8]) != 0 {
		t.Fatal("ANCOUNT must be 0")
	}
}
