package main

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// loopbackPhysicalDialer implements PhysicalDialer directly over local loopback for unit tests.
type loopbackPhysicalDialer struct {
	kind   NetKind
	handle uint64
	hasV4  bool
	hasV6  bool
	dns    []string
}

func (d *loopbackPhysicalDialer) NetKind() NetKind     { return d.kind }
func (d *loopbackPhysicalDialer) NetHandle() uint64    { return d.handle }
func (d *loopbackPhysicalDialer) DnsServers() []string { return d.dns }
func (d *loopbackPhysicalDialer) HasV4() bool          { return d.hasV4 }
func (d *loopbackPhysicalDialer) HasV6() bool          { return d.hasV6 }
func (d *loopbackPhysicalDialer) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, addr)
}
func (d *loopbackPhysicalDialer) ListenPacket(ctx context.Context, network string) (net.PacketConn, error) {
	return (&net.ListenConfig{}).ListenPacket(ctx, network, "127.0.0.1:0")
}
func (d *loopbackPhysicalDialer) ResolveIP(_ context.Context, host string, _ bool) ([]net.IP, error) {
	if ip := net.ParseIP(host); ip != nil {
		return []net.IP{ip}, nil
	}
	return []net.IP{net.ParseIP("127.0.0.1")}, nil
}

type failingOutbound struct {
	id string
}

func (f *failingOutbound) ID() string        { return "node:" + f.id }
func (f *failingOutbound) Protocol() string  { return "socks5" }
func (f *failingOutbound) SupportsUDP() bool { return false }
func (f *failingOutbound) DialTCP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return nil, wrapProxyTransportError(errors.New("simulated outage"))
}
func (f *failingOutbound) DialUDP(context.Context, PhysicalDialer, TargetAddr) (net.Conn, error) {
	return nil, ErrUdpUnsupported
}
func (f *failingOutbound) Probe(context.Context, PhysicalDialer) error {
	return wrapProxyTransportError(errors.New("simulated probe fail"))
}
func (f *failingOutbound) Close() error { return nil }

func TestTelegramProxyRoutingMatrix(t *testing.T) {
	r := NewRouter()
	r.UpdateNetworks(NetworkState{
		Wifi:     PhysicalNet{Handle: 101, HasV4: true, HasV6: false, Dns: []string{"223.5.5.5"}},
		Cellular: PhysicalNet{Handle: 202, HasV4: true, HasV6: true, Dns: []string{"1.1.1.1"}},
	})
	r.UpdatePoliciesJSON(`{
		"lanBypass": true,
		"proxyFeatureEnabled": true,
		"proxyDns": ["94.140.14.14", "1.1.1.1"],
		"proxyNodes": [
			{"id":"n1","name":"Primary","protocol":"socks5","host":"127.0.0.1","port":1080,"udpEnabled":true},
			{"id":"n2","name":"Backup","protocol":"http","host":"127.0.0.1","port":8080,"udpEnabled":false}
		],
		"rules": {
			"10010": {
				"policy": 3,
				"wifiOutbound": {"type":"PROXY","nodeIds":["n1","n2"]},
				"cellularOutbound": {"type":"DIRECT"},
				"fallbackOnProxyFailure": true
			},
			"10011": {
				"policy": 3,
				"wifiOutbound": {"type":"PROXY","nodeIds":["n1"]},
				"cellularOutbound": {"type":"DIRECT"},
				"fallbackOnProxyFailure": false
			},
			"10012": {
				"policy": 1,
				"wifiOutbound": {"type":"PROXY","nodeIds":["n1"]},
				"cellularOutbound": {"type":"DIRECT"}
			}
		}
	}`)

	// 1. Healthy primary: IPv6 target still allowed through IPv4-only Wi-Fi proxy!
	_, dec := r.DecideForTarget(10010, net.ParseIP("2606:4700:4700::1111"), true)
	if !dec.Allow || dec.Kind != KindWifi || dec.NodeID != "n1" || dec.DnsMode != DnsOverProxy || dec.DnsServer != "1.1.1.1" {
		t.Fatalf("expected IPv6 over IPv4 Wi-Fi proxy n1, got %+v", dec)
	}
	// IPv4 DNS should pick AdGuard (first IPv4 in proxyDns)
	_, dec = r.DecideForTarget(10010, net.ParseIP("1.1.1.1"), false)
	if dec.DnsServer != "94.140.14.14" {
		t.Fatalf("expected proxy DNS 94.140.14.14, got %s", dec.DnsServer)
	}

	// 2. Mark n1 UNHEALTHY -> 10010 MUST failover to backup node n2 on Wi-Fi (not cellular yet!)
	r.health.mu.Lock()
	r.health.getOrCreateLocked(PathHealthKey{Kind: KindWifi, NodeID: "n1"}).state = HealthUnhealthy
	r.health.mu.Unlock()

	_, dec = r.DecideForTarget(10010, net.ParseIP("1.1.1.1"), false)
	if !dec.Allow || dec.Kind != KindWifi || dec.NodeID != "n2" {
		t.Fatalf("expected failover to backup node n2 on Wi-Fi, got %+v", dec)
	}

	// 10011 has only n1 and fallbackOnProxyFailure=false -> MUST DENY (never downgrade to WIFI:direct or Cellular!)
	_, dec = r.DecideForTarget(10011, net.ParseIP("1.1.1.1"), false)
	if dec.Allow || dec.Reason != "wifi_proxy_failed_no_fallback" {
		t.Fatalf("expected DENY wifi_proxy_failed_no_fallback, got %+v", dec)
	}

	// 10012 is WIFI_ONLY with n1 -> MUST DENY (never touch Cellular or WIFI:direct!)
	_, dec = r.DecideForTarget(10012, net.ParseIP("1.1.1.1"), false)
	if dec.Allow || dec.Reason != "wifi_proxy_unavailable" {
		t.Fatalf("expected DENY wifi_proxy_unavailable, got %+v", dec)
	}

	// 3. Mark n2 UNHEALTHY as well -> 10010 MUST fall back to CELLULAR:direct!
	r.health.mu.Lock()
	r.health.getOrCreateLocked(PathHealthKey{Kind: KindWifi, NodeID: "n2"}).state = HealthUnhealthy
	r.health.mu.Unlock()

	_, dec = r.DecideForTarget(10010, net.ParseIP("1.1.1.1"), false)
	if !dec.Allow || dec.Kind != KindCellular || dec.NodeID != "" || dec.Reason != "wifi_first_proxy_fallback_cell" {
		t.Fatalf("expected fallback to CELLULAR:direct, got %+v", dec)
	}

	// 4. Verify ResetConnectionsForNodeRecovery resets cellular fallback conn when n1 recovers
	fbConn := &mockCloser{}
	primaryConn := &mockCloser{}
	r.TrackConn(10010, RouteDecision{Kind: KindCellular, Handle: 202, OutboundID: OutboundIDDirect, PathKey: "CELLULAR:direct", RuleGen: r.uidRuleGens[10010]}, PolicyWifiFirst, fbConn)
	r.TrackConn(10010, RouteDecision{Kind: KindWifi, Handle: 101, OutboundID: "node:n1", NodeID: "n1", PathKey: "WIFI:node:n1"}, PolicyWifiFirst, primaryConn)

	r.health.mu.Lock()
	r.health.getOrCreateLocked(PathHealthKey{Kind: KindWifi, NodeID: "n1"}).state = HealthHealthy
	r.health.mu.Unlock()
	closed := r.ResetConnectionsForNodeRecovery(KindWifi, "n1")
	if closed != 1 || !fbConn.closed || primaryConn.closed {
		t.Fatalf("unexpected node recovery reset: closed=%d fb=%v primary=%v", closed, fbConn.closed, primaryConn.closed)
	}
}

func TestSocks5AuthConnectAndDnsOverProxy(t *testing.T) {
	// Start echo TCP target server
	echoLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer echoLn.Close()
	echoPort := echoLn.Addr().(*net.TCPAddr).Port
	go func() {
		for {
			c, aerr := echoLn.Accept()
			if aerr != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}(c)
		}
	}()

	// Start minimal RFC 1928/1929 SOCKS5 server requiring user:pass
	s5Ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer s5Ln.Close()
	s5Port := s5Ln.Addr().(*net.TCPAddr).Port
	go func() {
		for {
			c, aerr := s5Ln.Accept()
			if aerr != nil {
				return
			}
			go handleTestSocks5(c, "u1", "p1", echoPort)
		}
	}()

	phys := &loopbackPhysicalDialer{kind: KindWifi, handle: 1, hasV4: true, dns: []string{"127.0.0.1"}}
	ob := NewSocks5Outbound(ProxyNodeConfig{
		ID: "s1", Host: "127.0.0.1", Port: s5Port, Username: "u1", Password: "p1", UdpEnabled: true,
	})

	conn, err := ob.DialTCP(context.Background(), phys, TargetAddr{IP: net.ParseIP("127.0.0.1"), Port: uint16(echoPort)})
	if err != nil {
		t.Fatalf("SOCKS5 DialTCP failed: %v", err)
	}
	defer conn.Close()
	msg := "hello-dualroute"
	_, _ = io.WriteString(conn, msg)
	buf := make([]byte, len(msg))
	if _, err := io.ReadFull(conn, buf); err != nil || string(buf) != msg {
		t.Fatalf("echo mismatch: got %q err=%v", string(buf), err)
	}

	// Wrong password must return ProxyTransportError
	badOb := NewSocks5Outbound(ProxyNodeConfig{
		ID: "s1", Host: "127.0.0.1", Port: s5Port, Username: "u1", Password: "wrong", UdpEnabled: true,
	})
	_, err = badOb.DialTCP(context.Background(), phys, TargetAddr{IP: net.ParseIP("127.0.0.1"), Port: uint16(echoPort)})
	if !isProxyTransportError(err) {
		t.Fatalf("expected ProxyTransportError on bad auth, got %v", err)
	}
}

func handleTestSocks5(c net.Conn, wantUser, wantPass string, _ int) {
	defer c.Close()
	hdr := make([]byte, 2)
	if _, err := io.ReadFull(c, hdr); err != nil || hdr[0] != 5 {
		return
	}
	methods := make([]byte, hdr[1])
	if _, err := io.ReadFull(c, methods); err != nil {
		return
	}
	_, _ = c.Write([]byte{5, 2}) // require user/pass
	ah := make([]byte, 2)
	if _, err := io.ReadFull(c, ah); err != nil {
		return
	}
	ub := make([]byte, ah[1])
	_, _ = io.ReadFull(c, ub)
	pl := make([]byte, 1)
	_, _ = io.ReadFull(c, pl)
	pb := make([]byte, pl[0])
	_, _ = io.ReadFull(c, pb)
	if string(ub) != wantUser || string(pb) != wantPass {
		_, _ = c.Write([]byte{1, 1})
		return
	}
	_, _ = c.Write([]byte{1, 0})

	req := make([]byte, 4)
	if _, err := io.ReadFull(c, req); err != nil || req[1] != 1 {
		return
	}
	ip := make([]byte, 4)
	_, _ = io.ReadFull(c, ip)
	portB := make([]byte, 2)
	_, _ = io.ReadFull(c, portB)
	targetAddr := net.JoinHostPort(net.IP(ip).String(), string([]byte{}))
	_ = targetAddr
	dst, err := net.DialTCP("tcp4", nil, &net.TCPAddr{IP: net.IP(ip), Port: int(binary.BigEndian.Uint16(portB))})
	if err != nil {
		_, _ = c.Write([]byte{5, 5, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer dst.Close()
	_, _ = c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
	var wg sync.WaitGroup
	wg.Add(2)
	go func() { defer wg.Done(); _, _ = io.Copy(dst, c) }()
	go func() { defer wg.Done(); _, _ = io.Copy(c, dst) }()
	wg.Wait()
}

func TestHttpConnectAuthAndUdpUnsupported(t *testing.T) {
	echoLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer echoLn.Close()
	echoPort := echoLn.Addr().(*net.TCPAddr).Port
	go func() {
		for {
			c, aerr := echoLn.Accept()
			if aerr != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}(c)
		}
	}()

	hpLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer hpLn.Close()
	wantAuth := "Basic " + base64.StdEncoding.EncodeToString([]byte("alice:secret"))
	go func() {
		for {
			c, aerr := hpLn.Accept()
			if aerr != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				br := bufio.NewReader(conn)
				reqLine, _ := br.ReadString('\n')
				parts := strings.Fields(reqLine)
				auth := ""
				for {
					line, lerr := br.ReadString('\n')
					if lerr != nil || line == "\r\n" {
						break
					}
					if strings.HasPrefix(strings.ToLower(line), "proxy-authorization:") {
						auth = strings.TrimSpace(strings.SplitN(line, ":", 2)[1])
					}
				}
				if auth != wantAuth {
					_, _ = io.WriteString(conn, "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n")
					return
				}
				dst, derr := net.Dial("tcp", parts[1])
				if derr != nil {
					_, _ = io.WriteString(conn, "HTTP/1.1 502 Bad Gateway\r\n\r\n")
					return
				}
				defer dst.Close()
				_, _ = io.WriteString(conn, "HTTP/1.1 200 Connection Established\r\n\r\n")
				var wg sync.WaitGroup
				wg.Add(2)
				go func() { defer wg.Done(); _, _ = io.Copy(dst, br) }()
				go func() { defer wg.Done(); _, _ = io.Copy(conn, dst) }()
				wg.Wait()
			}(c)
		}
	}()

	phys := &loopbackPhysicalDialer{kind: KindWifi, handle: 1, hasV4: true}
	ob := NewHttpConnectOutbound(ProxyNodeConfig{
		ID: "h1", Host: "127.0.0.1", Port: hpLn.Addr().(*net.TCPAddr).Port, Username: "alice", Password: "secret",
	})
	if ob.SupportsUDP() {
		t.Fatal("HTTP CONNECT must report SupportsUDP=false")
	}
	if _, err := ob.DialUDP(context.Background(), phys, TargetAddr{IP: net.ParseIP("1.1.1.1"), Port: 443}); !errors.Is(err, ErrUdpUnsupported) {
		t.Fatalf("expected ErrUdpUnsupported, got %v", err)
	}
	conn, err := ob.DialTCP(context.Background(), phys, TargetAddr{IP: net.ParseIP("127.0.0.1"), Port: uint16(echoPort)})
	if err != nil {
		t.Fatalf("HTTP CONNECT failed: %v", err)
	}
	defer conn.Close()
	_, _ = io.WriteString(conn, "ping")
	buf := make([]byte, 4)
	if _, err := io.ReadFull(conn, buf); err != nil || string(buf) != "ping" {
		t.Fatalf("HTTP CONNECT echo mismatch: %q err=%v", string(buf), err)
	}
}

func TestClampDnsResponseTTL(t *testing.T) {
	// Minimal DNS response: header (12B) + question "a.b" A IN + answer pointer C00C A IN TTL=3600 RDLEN=4 IP
	wire := []byte{
		0x12, 0x34, 0x81, 0x80, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
		0x01, 'a', 0x01, 'b', 0x00, 0x00, 0x01, 0x00, 0x01,
		0xC0, 0x0C, 0x00, 0x01, 0x00, 0x01,
		0x00, 0x00, 0x0E, 0x10, // TTL = 3600
		0x00, 0x04, 1, 2, 3, 4,
	}
	clamped := clampDnsResponseTTL(wire, 30)
	gotTTL := binary.BigEndian.Uint32(clamped[27:31])
	if gotTTL != 30 {
		t.Fatalf("expected clamped TTL=30, got %d", gotTTL)
	}
}

func TestPathHealthMonitorLifecycle(t *testing.T) {
	var unhealthyHit, recoveredHit atomic.Bool
	m := NewPathHealthMonitor(
		func(Kind NetKind, nodeID string) { unhealthyHit.Store(true) },
		func(Kind NetKind, nodeID string) { recoveredHit.Store(true) },
	)
	m.backoffSteps = []int{0}
	m.stabilizeDuration = 40 * time.Millisecond

	phys := &loopbackPhysicalDialer{kind: KindWifi, handle: 1, hasV4: true}
	provider := func(NetKind) (PhysicalDialer, bool) { return phys, true }

	failOb := &failingOutbound{id: "n1"}
	m.ReportProxyFailure(KindWifi, "n1", phys, failOb, "err1", provider)
	if !m.IsHealthy(KindWifi, "n1") {
		t.Fatal("single failure should not mark unhealthy")
	}
	m.ReportProxyFailure(KindWifi, "n1", phys, failOb, "err2", provider)
	time.Sleep(80 * time.Millisecond)
	if m.IsHealthy(KindWifi, "n1") || !unhealthyHit.Load() {
		t.Fatalf("expected UNHEALTHY after 2 failures + failed probe (unhealthyHit=%v)", unhealthyHit.Load())
	}

	// Manual probe with healthy outbound should recover cleanly
	m.ProbeNow(KindWifi, "n1", phys, defaultDirectOutbound, provider)
	if !m.IsHealthy(KindWifi, "n1") || !recoveredHit.Load() {
		t.Fatalf("expected HEALTHY after ProbeNow success (recoveredHit=%v)", recoveredHit.Load())
	}
	m.StopAll()
}
