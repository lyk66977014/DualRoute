package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	socks5Version = 0x05
	socks5AuthNo  = 0x00
	socks5AuthUP  = 0x02

	socks5CmdConnect = 0x01
	socks5CmdUdpAsc  = 0x03

	socks5AtypV4     = 0x01
	socks5AtypDomain = 0x03
	socks5AtypV6     = 0x04

	proxyProbeTimeout = 6000 * time.Millisecond
	defaultProbeURL   = "https://cp.cloudflare.com/generate_204"
)

var (
	probeURLMu  sync.RWMutex
	curProbeURL = defaultProbeURL
)

// SetProbeURL updates the URLTest HTTP/HTTPS probe target (defaults to Cloudflare 204).
func SetProbeURL(raw string) {
	u := strings.TrimSpace(raw)
	if u == "" {
		u = defaultProbeURL
	}
	parsed, err := url.Parse(u)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Hostname() == "" {
		u = defaultProbeURL
	}
	probeURLMu.Lock()
	curProbeURL = u
	probeURLMu.Unlock()
}

// GetProbeURL returns the active URLTest probe URL.
func GetProbeURL() string {
	probeURLMu.RLock()
	u := curProbeURL
	probeURLMu.RUnlock()
	if u == "" {
		return defaultProbeURL
	}
	return u
}

type Socks5Outbound struct {
	id         string
	host       string
	port       uint16
	username   string
	password   string
	udpEnabled bool
}

func NewSocks5Outbound(cfg ProxyNodeConfig) *Socks5Outbound {
	return &Socks5Outbound{
		id:         "node:" + cfg.ID,
		host:       strings.TrimSpace(cfg.Host),
		port:       uint16(cfg.Port),
		username:   cfg.Username,
		password:   cfg.Password,
		udpEnabled: cfg.UdpEnabled,
	}
}

func (s *Socks5Outbound) ID() string        { return s.id }
func (s *Socks5Outbound) Protocol() string  { return "socks5" }
func (s *Socks5Outbound) SupportsUDP() bool { return s.udpEnabled }
func (s *Socks5Outbound) Close() error      { return nil }

func (s *Socks5Outbound) dialAndAuth(ctx context.Context, phys PhysicalDialer) (net.Conn, net.IP, error) {
	proxyIP, tcpNet, err := resolveProxyServerIP(ctx, phys, s.host)
	if err != nil {
		return nil, nil, err
	}
	proxyAddr := net.JoinHostPort(proxyIP.String(), strconv.Itoa(int(s.port)))
	conn, err := phys.DialContext(ctx, tcpNet, proxyAddr)
	if err != nil {
		return nil, nil, wrapProxyTransportError(fmt.Errorf("dial socks5 %s: %w", proxyAddr, err))
	}

	stop := context.AfterFunc(ctx, func() { _ = conn.Close() })
	defer stop()
	if ctx.Err() != nil {
		_ = conn.Close()
		return nil, nil, ctx.Err()
	}
	if deadline, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(deadline)
	} else {
		_ = conn.SetDeadline(time.Now().Add(8 * time.Second))
	}

	hasAuth := s.username != "" || s.password != ""
	var greet []byte
	if hasAuth {
		greet = []byte{socks5Version, 2, socks5AuthNo, socks5AuthUP}
	} else {
		greet = []byte{socks5Version, 1, socks5AuthNo}
	}
	if err := ctx.Err(); err != nil {
		_ = conn.Close()
		return nil, nil, err
	}
	if _, err := conn.Write(greet); err != nil {
		_ = conn.Close()
		return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 greeting write: %w", err))
	}

	choice := make([]byte, 2)
	if _, err := io.ReadFull(conn, choice); err != nil {
		_ = conn.Close()
		return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 greeting read: %w", err))
	}
	if choice[0] != socks5Version {
		_ = conn.Close()
		return nil, nil, wrapProxyTransportError(fmt.Errorf("invalid socks5 version: %d", choice[0]))
	}

	switch choice[1] {
	case socks5AuthNo:
		// OK
	case socks5AuthUP:
		if !hasAuth {
			_ = conn.Close()
			return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 server requires username/password"))
		}
		if len(s.username) > 255 || len(s.password) > 255 {
			_ = conn.Close()
			return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 credentials too long"))
		}
		req := make([]byte, 0, 3+len(s.username)+len(s.password))
		req = append(req, 0x01, byte(len(s.username)))
		req = append(req, s.username...)
		req = append(req, byte(len(s.password)))
		req = append(req, s.password...)
		if err := ctx.Err(); err != nil {
			_ = conn.Close()
			return nil, nil, err
		}
		if _, err := conn.Write(req); err != nil {
			_ = conn.Close()
			return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 auth write: %w", err))
		}
		resp := make([]byte, 2)
		if _, err := io.ReadFull(conn, resp); err != nil {
			_ = conn.Close()
			return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 auth read: %w", err))
		}
		if resp[1] != 0x00 {
			_ = conn.Close()
			return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 authentication rejected (status=%d)", resp[1]))
		}
	default:
		_ = conn.Close()
		return nil, nil, wrapProxyTransportError(fmt.Errorf("socks5 unsupported auth method: %d", choice[1]))
	}

	if !stop() || ctx.Err() != nil {
		_ = conn.Close()
		return nil, nil, ctx.Err()
	}
	return conn, proxyIP, nil
}

func encodeSocks5Addr(target TargetAddr) ([]byte, error) {
	var buf []byte
	if target.Domain != "" {
		if len(target.Domain) > 255 {
			return nil, fmt.Errorf("domain too long: %s", target.Domain)
		}
		buf = make([]byte, 0, 1+1+len(target.Domain)+2)
		buf = append(buf, socks5AtypDomain, byte(len(target.Domain)))
		buf = append(buf, target.Domain...)
	} else if ip4 := target.IP.To4(); ip4 != nil {
		buf = make([]byte, 0, 1+4+2)
		buf = append(buf, socks5AtypV4)
		buf = append(buf, ip4...)
	} else if ip16 := target.IP.To16(); ip16 != nil {
		buf = make([]byte, 0, 1+16+2)
		buf = append(buf, socks5AtypV6)
		buf = append(buf, ip16...)
	} else {
		return nil, fmt.Errorf("empty target address")
	}
	var portBuf [2]byte
	binary.BigEndian.PutUint16(portBuf[:], target.Port)
	buf = append(buf, portBuf[:]...)
	return buf, nil
}

func readSocks5Reply(r io.Reader) (byte, net.IP, uint16, error) {
	hdr := make([]byte, 4)
	if _, err := io.ReadFull(r, hdr); err != nil {
		return 0, nil, 0, wrapProxyTransportError(fmt.Errorf("socks5 reply header: %w", err))
	}
	if hdr[0] != socks5Version {
		return 0, nil, 0, wrapProxyTransportError(fmt.Errorf("invalid socks5 reply version: %d", hdr[0]))
	}
	var ip net.IP
	switch hdr[3] {
	case socks5AtypV4:
		b := make([]byte, 4)
		if _, err := io.ReadFull(r, b); err != nil {
			return 0, nil, 0, wrapProxyTransportError(err)
		}
		ip = net.IP(b)
	case socks5AtypV6:
		b := make([]byte, 16)
		if _, err := io.ReadFull(r, b); err != nil {
			return 0, nil, 0, wrapProxyTransportError(err)
		}
		ip = net.IP(b)
	case socks5AtypDomain:
		lb := make([]byte, 1)
		if _, err := io.ReadFull(r, lb); err != nil {
			return 0, nil, 0, wrapProxyTransportError(err)
		}
		db := make([]byte, lb[0])
		if _, err := io.ReadFull(r, db); err != nil {
			return 0, nil, 0, wrapProxyTransportError(err)
		}
	default:
		return 0, nil, 0, wrapProxyTransportError(fmt.Errorf("invalid socks5 atyp: %d", hdr[3]))
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(r, pb); err != nil {
		return 0, nil, 0, wrapProxyTransportError(err)
	}
	port := binary.BigEndian.Uint16(pb)
	return hdr[1], ip, port, nil
}

func (s *Socks5Outbound) DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	conn, _, err := s.dialAndAuth(ctx, phys)
	if err != nil {
		return nil, err
	}

	stop := context.AfterFunc(ctx, func() { _ = conn.Close() })
	defer stop()
	if ctx.Err() != nil {
		_ = conn.Close()
		return nil, ctx.Err()
	}
	addrBytes, err := encodeSocks5Addr(target)
	if err != nil {
		_ = conn.Close()
		return nil, err
	}
	req := make([]byte, 0, 3+len(addrBytes))
	req = append(req, socks5Version, socks5CmdConnect, 0x00)
	req = append(req, addrBytes...)
	if err := ctx.Err(); err != nil {
		_ = conn.Close()
		return nil, err
	}
	if _, err := conn.Write(req); err != nil {
		_ = conn.Close()
		return nil, wrapProxyTransportError(fmt.Errorf("socks5 connect write: %w", err))
	}

	rep, _, _, err := readSocks5Reply(conn)
	if err != nil {
		_ = conn.Close()
		return nil, err
	}
	if rep != 0x00 {
		_ = conn.Close()
		// REP 0x03/0x04/0x05 are remote target failures, NOT proxy server outages.
		if rep == 0x01 || rep == 0x02 || rep == 0x07 || rep == 0x08 {
			return nil, wrapProxyTransportError(fmt.Errorf("socks5 connect rejected (rep=0x%02x)", rep))
		}
		return nil, fmt.Errorf("socks5 target unreachable (rep=0x%02x)", rep)
	}
	if !stop() || ctx.Err() != nil {
		_ = conn.Close()
		return nil, ctx.Err()
	}
	_ = conn.SetDeadline(time.Time{})
	return conn, nil
}

var socksPackets = sync.Pool{New: func() any { b := make([]byte, 65535); return &b }}

type socks5UDPConn struct {
	ctrl      net.Conn
	pkt       net.PacketConn
	relayAddr *net.UDPAddr
	targetHdr []byte
}

func (c *socks5UDPConn) Read(b []byte) (int, error) {
	bp := socksPackets.Get().(*[]byte)
	defer socksPackets.Put(bp)
	buf := *bp
	n, _, err := c.pkt.ReadFrom(buf)
	if err != nil {
		return 0, err
	}
	if n < 7 || buf[2] != 0x00 {
		return 0, io.ErrShortBuffer
	}
	offset := 4
	switch buf[3] {
	case socks5AtypV4:
		offset += 4 + 2
	case socks5AtypV6:
		offset += 16 + 2
	case socks5AtypDomain:
		if n < 5 {
			return 0, io.ErrShortBuffer
		}
		offset += 1 + int(buf[4]) + 2
	default:
		return 0, fmt.Errorf("socks5 udp invalid atyp: %d", buf[3])
	}
	if offset > n {
		return 0, io.ErrShortBuffer
	}
	return copy(b, buf[offset:n]), nil
}

func (c *socks5UDPConn) Write(b []byte) (int, error) {
	frame := make([]byte, 3+len(c.targetHdr)+len(b))
	// RSV=0x00,0x00, FRAG=0x00
	copy(frame[3:], c.targetHdr)
	copy(frame[3+len(c.targetHdr):], b)
	if _, err := c.pkt.WriteTo(frame, c.relayAddr); err != nil {
		return 0, err
	}
	return len(b), nil
}

func (c *socks5UDPConn) Close() error {
	_ = c.pkt.Close()
	_ = c.ctrl.Close()
	return nil
}

func (c *socks5UDPConn) LocalAddr() net.Addr                { return c.pkt.LocalAddr() }
func (c *socks5UDPConn) RemoteAddr() net.Addr               { return c.relayAddr }
func (c *socks5UDPConn) SetDeadline(t time.Time) error      { return c.pkt.SetDeadline(t) }
func (c *socks5UDPConn) SetReadDeadline(t time.Time) error  { return c.pkt.SetReadDeadline(t) }
func (c *socks5UDPConn) SetWriteDeadline(t time.Time) error { return c.pkt.SetWriteDeadline(t) }

func (s *Socks5Outbound) DialUDP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	if !s.udpEnabled {
		return nil, ErrUdpUnsupported
	}
	ctrl, proxyIP, err := s.dialAndAuth(ctx, phys)
	if err != nil {
		return nil, err
	}
	stop := context.AfterFunc(ctx, func() { _ = ctrl.Close() })
	defer stop()
	if ctx.Err() != nil {
		_ = ctrl.Close()
		return nil, ctx.Err()
	}
	req := []byte{socks5Version, socks5CmdUdpAsc, 0x00, socks5AtypV4, 0, 0, 0, 0, 0, 0}
	if err := ctx.Err(); err != nil {
		_ = ctrl.Close()
		return nil, err
	}
	if _, err := ctrl.Write(req); err != nil {
		_ = ctrl.Close()
		return nil, wrapProxyTransportError(fmt.Errorf("socks5 udp associate write: %w", err))
	}
	rep, bndIP, bndPort, err := readSocks5Reply(ctrl)
	if err != nil {
		_ = ctrl.Close()
		return nil, err
	}
	if rep != 0x00 || bndPort == 0 {
		_ = ctrl.Close()
		return nil, ErrUdpUnsupported
	}
	_ = ctrl.SetDeadline(time.Time{})

	relayIP := bndIP
	if relayIP == nil || relayIP.IsUnspecified() {
		relayIP = proxyIP
	}
	udpNet := "udp4"
	if relayIP.To4() == nil {
		if !phys.HasV6() {
			_ = ctrl.Close()
			return nil, ErrUdpUnsupported
		}
		udpNet = "udp6"
	}
	pkt, err := phys.ListenPacket(ctx, udpNet)
	if err != nil {
		_ = ctrl.Close()
		return nil, wrapProxyTransportError(fmt.Errorf("socks5 udp bind: %w", err))
	}
	targetHdr, err := encodeSocks5Addr(target)
	if err != nil {
		_ = pkt.Close()
		_ = ctrl.Close()
		return nil, err
	}
	if !stop() || ctx.Err() != nil {
		_ = ctrl.Close()
		_ = pkt.Close()
		return nil, ctx.Err()
	}
	return &socks5UDPConn{
		ctrl:      ctrl,
		pkt:       pkt,
		relayAddr: &net.UDPAddr{IP: relayIP, Port: int(bndPort)},
		targetHdr: targetHdr,
	}, nil
}

func (s *Socks5Outbound) Probe(ctx context.Context, phys PhysicalDialer) error {
	return probeHttp204ViaOutbound(ctx, s, phys)
}

// probeHttp204ViaOutbound verifies full end-to-end usability of a proxy outbound over phys
// using the configured URLTest probe URL (supports both HTTP and HTTPS 204/200/3xx endpoints).
func probeHttp204ViaOutbound(ctx context.Context, ob Outbound, phys PhysicalDialer) error {
	pctx, cancel := context.WithTimeout(ctx, proxyProbeTimeout)
	defer cancel()

	rawURL, _ := ctx.Value(scopedProbeURL{}).(string)
	if rawURL == "" {
		rawURL = GetProbeURL()
	}
	u, err := url.Parse(rawURL)
	if err != nil || u.Hostname() == "" {
		u, _ = url.Parse(defaultProbeURL)
	}
	isHTTPS := strings.EqualFold(u.Scheme, "https")
	host := u.Hostname()
	port := uint16(80)
	if isHTTPS {
		port = 443
	}
	if ps := u.Port(); ps != "" {
		if p, perr := strconv.Atoi(ps); perr == nil && p > 0 && p <= 65535 {
			port = uint16(p)
		}
	}
	target := TargetAddr{Port: port}
	if ip := net.ParseIP(host); ip != nil {
		target.IP = ip
		target.IsV6 = ip.To4() == nil
	} else {
		target.Domain = host
	}

	conn, err := ob.DialTCP(pctx, phys, target)
	if err != nil {
		return err
	}
	defer conn.Close()
	if err := pctx.Err(); err != nil {
		return err
	}
	stopClose := context.AfterFunc(pctx, func() { _ = conn.Close() })
	defer stopClose()
	if dl, ok := pctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	}

	var ioConn net.Conn = conn
	if isHTTPS {
		tlsConn := tls.Client(conn, &tls.Config{
			ServerName: host,
			MinVersion: tls.VersionTLS12,
		})
		if err := tlsConn.HandshakeContext(pctx); err != nil {
			return wrapProxyTransportError(fmt.Errorf("probe tls handshake: %w", err))
		}
		ioConn = tlsConn
	}

	path := u.RequestURI()
	if path == "" {
		path = "/generate_204"
	}
	hostHeader := u.Host
	if hostHeader == "" {
		hostHeader = host
	}
	req := "GET " + path + " HTTP/1.1\r\nHost: " + hostHeader + "\r\nConnection: close\r\nUser-Agent: DualRoute/0.7\r\n\r\n"
	if _, err := io.WriteString(ioConn, req); err != nil {
		return wrapProxyTransportError(fmt.Errorf("probe write: %w", err))
	}
	resp, err := http.ReadResponse(bufio.NewReader(ioConn), nil)
	if err != nil {
		return wrapProxyTransportError(fmt.Errorf("probe read: %w", err))
	}
	_ = resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 400 {
		return wrapProxyTransportError(fmt.Errorf("unexpected probe status %d", resp.StatusCode))
	}
	return nil
}
