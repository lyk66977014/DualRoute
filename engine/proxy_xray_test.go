//go:build with_xray

package main

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"io"
	"net"
	"sync/atomic"
	"testing"
	"time"

	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	xcore "github.com/xtls/xray-core/core"
)

type countingPhysDialer struct {
	kind     NetKind
	handle   uint64
	seenFlow atomic.Uint64
	tcpDials atomic.Int64
	udpBinds atomic.Int64
}

func (c *countingPhysDialer) NetKind() NetKind     { return c.kind }
func (c *countingPhysDialer) NetHandle() uint64    { return c.handle }
func (c *countingPhysDialer) DnsServers() []string { return []string{"1.1.1.1"} }
func (c *countingPhysDialer) HasV4() bool          { return true }
func (c *countingPhysDialer) HasV6() bool          { return true }
func (c *countingPhysDialer) ResolveIP(_ context.Context, host string, _ bool) ([]net.IP, error) {
	if ip := net.ParseIP(host); ip != nil {
		return []net.IP{ip}, nil
	}
	return []net.IP{net.ParseIP("127.0.0.1")}, nil
}
func (c *countingPhysDialer) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	if f, _ := ctx.Value(diagKey{}).(*diagFlow); f != nil {
		c.seenFlow.Store(uint64(f.base.Flow))
	}
	c.tcpDials.Add(1)
	var d net.Dialer
	return d.DialContext(ctx, network, addr)
}
func (c *countingPhysDialer) ListenPacket(ctx context.Context, network string) (net.PacketConn, error) {
	c.udpBinds.Add(1)
	var lc net.ListenConfig
	return lc.ListenPacket(ctx, network, "0.0.0.0:0")
}

func TestXrayConfigBuildAndStartupAllProtocols(t *testing.T) {
	var rawPub [32]byte
	_, _ = rand.Read(rawPub[:])
	validPbk := base64.RawURLEncoding.EncodeToString(rawPub[:])

	var ss2022Key [16]byte
	_, _ = rand.Read(ss2022Key[:])
	validSS2022 := base64.StdEncoding.EncodeToString(ss2022Key[:])

	cases := []ProxyNodeConfig{
		{
			ID:          "vless-reality",
			Name:        "VLESS Reality",
			Protocol:    "vless",
			Host:        "127.0.0.1",
			Port:        443,
			UUID:        "11111111-2222-3333-4444-555555555555",
			Flow:        "xtls-rprx-vision",
			Network:     "tcp",
			Security:    "reality",
			SNI:         "www.cloudflare.com",
			Fingerprint: "chrome",
			PublicKey:   validPbk,
			ShortID:     "abcd1234",
			SpiderX:     "/",
			UdpEnabled:  true,
		},
		{
			ID:              "hy2-salamander",
			Name:            "Hysteria2",
			Protocol:        "hysteria2",
			Host:            "127.0.0.1",
			Port:            8443,
			Password:        "hy2-secret-pass",
			SNI:             "example.com",
			AllowInsecure:   true,
			Hy2Obfs:         "salamander",
			Hy2ObfsPassword: "obfs-password",
			Hy2Ports:        "20000-20010",
			Hy2UpMbps:       50,
			Hy2DownMbps:     200,
			UdpEnabled:      true,
		},
		{
			ID:         "ss-aead",
			Name:       "SS AEAD",
			Protocol:   "shadowsocks",
			Host:       "127.0.0.1",
			Port:       8388,
			Encryption: "aes-256-gcm",
			Password:   "ss-secret",
			UdpEnabled: true,
		},
		{
			ID:         "ss-2022",
			Name:       "SS 2022",
			Protocol:   "shadowsocks",
			Host:       "127.0.0.1",
			Port:       8389,
			Encryption: "2022-blake3-aes-128-gcm",
			Password:   validSS2022,
			UdpEnabled: true,
		},
		{
			ID:            "trojan-ws",
			Name:          "Trojan WS",
			Protocol:      "trojan",
			Host:          "127.0.0.1",
			Port:          443,
			Password:      "trojan-pass",
			Network:       "ws",
			Security:      "tls",
			SNI:           "trojan.example.com",
			TransportHost: "trojan.example.com",
			TransportPath: "/ws",
			UdpEnabled:    true,
		},
		{
			ID:            "vmess-xhttp",
			Name:          "VMess XHTTP",
			Protocol:      "vmess",
			Host:          "127.0.0.1",
			Port:          443,
			UUID:          "11111111-2222-3333-4444-555555555555",
			Encryption:    "auto",
			Network:       "xhttp",
			TransportMode: "packet-up",
			Security:      "tls",
			SNI:           "vmess.example.com",
			TransportPath: "/xhttp",
			UdpEnabled:    true,
		},
	}

	phys := &countingPhysDialer{kind: KindWifi, handle: 1001}
	for _, tc := range cases {
		t.Run(tc.ID, func(t *testing.T) {
			ob := buildOutboundFromConfig(tc)
			if ob == nil {
				t.Fatalf("expected non-nil outbound for %s", tc.ID)
			}
			xob, ok := ob.(*XrayOutbound)
			if !ok {
				t.Fatalf("expected *XrayOutbound for %s", tc.ID)
			}
			inst, err := xob.getOrStartInstance(phys)
			if err != nil {
				t.Fatalf("start xray instance failed for %s: %v", tc.ID, err)
			}
			if inst == nil {
				t.Fatalf("nil instance for %s", tc.ID)
			}
			if err := xob.Close(); err != nil {
				t.Fatalf("close failed for %s: %v", tc.ID, err)
			}
		})
	}
}

func TestXrayShadowsocksEndToEndViaPhysicalDialer(t *testing.T) {
	// 1. Start a local TCP echo target server.
	echoLn, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("echo listen: %v", err)
	}
	defer echoLn.Close()
	go func() {
		for {
			c, err := echoLn.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}(c)
		}
	}()
	echoAddr := echoLn.Addr().(*net.TCPAddr)

	// 2. Pick a free local port and start an in-process Xray Shadowsocks server.
	probeLn, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("probe port: %v", err)
	}
	ssPort := probeLn.Addr().(*net.TCPAddr).Port
	_ = probeLn.Close()

	ensureXraySystemDialerInstalled()
	serverPhys := &countingPhysDialer{kind: KindOther, handle: 9999}
	xrayDialerInst.register("dr:server:9999", serverPhys)
	defer xrayDialerInst.unregister("dr:server:9999")

	serverCfg := map[string]any{
		"log": map[string]any{"loglevel": "warning"},
		"inbounds": []map[string]any{
			{
				"listen":   "127.0.0.1",
				"port":     ssPort,
				"protocol": "shadowsocks",
				"settings": map[string]any{
					"method":   "aes-256-gcm",
					"password": "test-e2e-ss-password",
					"network":  "tcp,udp",
				},
			},
		},
		"outbounds": []map[string]any{
			{
				"protocol": "freedom",
				"streamSettings": map[string]any{
					"sockopt": map[string]any{
						"interface": "dr:server:9999",
					},
				},
			},
		},
	}
	srvBytes, _ := json.Marshal(serverCfg)
	srvInst, err := xcore.StartInstance("json", srvBytes)
	if err != nil {
		t.Fatalf("start xray ss server: %v", err)
	}
	defer srvInst.Close()

	// 3. Connect through our XrayOutbound with a dedicated Wi-Fi PhysicalDialer.
	wifiPhys := &countingPhysDialer{kind: KindWifi, handle: 4242}
	ob := buildOutboundFromConfig(ProxyNodeConfig{
		ID:         "ss-e2e",
		Name:       "SS E2E",
		Protocol:   "shadowsocks",
		Host:       "127.0.0.1",
		Port:       ssPort,
		Encryption: "aes-256-gcm",
		Password:   "test-e2e-ss-password",
		UdpEnabled: true,
	})
	defer ob.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	ctx = (&diagFlow{base: diagEvent{Flow: 123}}).ctx(ctx)
	conn, err := ob.DialTCP(ctx, wifiPhys, TargetAddr{
		IP:   net.ParseIP("127.0.0.1"),
		Port: uint16(echoAddr.Port),
	})
	// Immediately cancel dialCtx (just like TunStack.handleTCP does) to prove the Xray stream stays alive!
	cancel()
	if err != nil {
		t.Fatalf("XrayOutbound.DialTCP failed: %v", err)
	}
	defer conn.Close()

	payload := []byte("DualRoute-V0.6-Xray-PhysicalDialer-OK")
	if _, err := conn.Write(payload); err != nil {
		t.Fatalf("write failed: %v", err)
	}
	buf := make([]byte, len(payload))
	if _, err := io.ReadFull(conn, buf); err != nil {
		t.Fatalf("read failed: %v", err)
	}
	if string(buf) != string(payload) {
		t.Fatalf("echo mismatch: got %q want %q", buf, payload)
	}
	if wifiPhys.seenFlow.Load() != 123 {
		t.Error("missing trace at physical dial")
	}
	if wifiPhys.tcpDials.Load() == 0 {
		t.Fatalf("expected XrayOutbound to dial strictly through wifiPhys PhysicalDialer")
	}

	// 4. Verify fail-closed when UDP disabled on XrayOutbound.
	obNoUdp := buildOutboundFromConfig(ProxyNodeConfig{
		ID:         "ss-no-udp",
		Protocol:   "shadowsocks",
		Host:       "127.0.0.1",
		Port:       ssPort,
		Encryption: "aes-256-gcm",
		Password:   "test-e2e-ss-password",
		UdpEnabled: false,
	})
	defer obNoUdp.Close()
	if _, err := obNoUdp.DialUDP(ctx, wifiPhys, TargetAddr{IP: net.ParseIP("1.1.1.1"), Port: 53}); err != ErrUdpUnsupported {
		t.Fatalf("expected ErrUdpUnsupported when udpEnabled=false, got %v", err)
	}
}

func TestXrayHysteria2OmitsCrashingUdpHop(t *testing.T) {
	cfgBytes, err := buildXrayClientConfigJSON(ProxyNodeConfig{
		ID:              "hy2-hop-guard",
		Name:            "Hy2 Hop Guard",
		Protocol:        "hysteria2",
		Host:            "127.0.0.1",
		Port:            8443,
		Password:        "secret",
		SNI:             "example.com",
		Hy2Obfs:         "salamander",
		Hy2ObfsPassword: "obfs",
		Hy2Ports:        "20000-20050",
		Hy2UpMbps:       50,
		Hy2DownMbps:     200,
		UdpEnabled:      true,
	}, "dr:hy2:wifi:1")
	if err != nil {
		t.Fatalf("buildXrayClientConfigJSON failed: %v", err)
	}
	var parsed map[string]any
	if err := json.Unmarshal(cfgBytes, &parsed); err != nil {
		t.Fatalf("json unmarshal failed: %v", err)
	}
	outbounds := parsed["outbounds"].([]any)
	ob := outbounds[0].(map[string]any)
	stream := ob["streamSettings"].(map[string]any)
	finalmask := stream["finalmask"].(map[string]any)
	quicParams := finalmask["quicParams"].(map[string]any)
	if _, exists := quicParams["udpHop"]; exists {
		t.Fatalf("expected quicParams.udpHop to be omitted to avoid upstream xray-core dialer.go:399 nil-deref crash")
	}
	if quicParams["brutalUp"] != "50 mbps" || quicParams["brutalDown"] != "200 mbps" {
		t.Fatalf("expected brutalUp/brutalDown preserved, got %#v", quicParams)
	}
}
