//go:build with_xray

package main

import "testing"

func TestXraySecurityValidation(t *testing.T) {
	for _, s := range []string{"tlss", "none", "tls", "reality"} {
		_, err := buildXrayClientConfigJSON(ProxyNodeConfig{Protocol: "vless", Security: s, UUID: "11111111-1111-1111-1111-111111111111", Host: "example.invalid", Port: 443}, "test")
		if (s == "tlss") != (err != nil) {
			t.Fatalf("unexpected result for %s: %v", s, err)
		}
	}
}
