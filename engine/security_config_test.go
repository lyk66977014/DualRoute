package main

import "testing"

func TestTransportSecurityValidation(t *testing.T) {
	for _, protocol := range []string{"http", "https", "socks5", "vless", "vmess", "trojan", "shadowsocks", "hysteria2"} {
		if buildOutboundFromConfig(ProxyNodeConfig{ID: "fixture", Protocol: protocol, Security: "tlss"}) != nil {
			t.Fatal("accepted unknown security", protocol)
		}
	}
	for _, sec := range []string{"", "tls"} {
		ob := buildOutboundFromConfig(ProxyNodeConfig{Protocol: "https", Security: sec})
		if ob == nil || ob.(*HttpConnectOutbound).security != "tls" {
			t.Fatal("HTTPS downgraded")
		}
	}
	if buildOutboundFromConfig(ProxyNodeConfig{Protocol: "https", Security: "none"}) != nil {
		t.Fatal("conflicting HTTPS security")
	}
	if buildOutboundFromConfig(ProxyNodeConfig{Protocol: "socks5", Security: "tls"}) != nil {
		t.Fatal("unsupported SOCKS TLS")
	}
	if buildOutboundFromConfig(ProxyNodeConfig{Protocol: "http", Security: "none"}) == nil {
		t.Fatal("explicit HTTP disabled")
	}
}
