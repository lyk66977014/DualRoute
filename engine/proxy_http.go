package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/base64"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"time"
)

type HttpConnectOutbound struct {
	id                   string
	host                 string
	port                 uint16
	username             string
	password             string
	security, serverName string
}

func NewHttpConnectOutbound(cfg ProxyNodeConfig) *HttpConnectOutbound {
	if !validProxySecurity(cfg) {
		return nil
	}
	if strings.EqualFold(cfg.Protocol, "https") {
		cfg.Security = "tls"
	}
	return &HttpConnectOutbound{
		id:       "node:" + cfg.ID,
		host:     strings.TrimSpace(cfg.Host),
		port:     uint16(cfg.Port),
		username: cfg.Username,
		password: cfg.Password,
		security: strings.ToLower(strings.TrimSpace(cfg.Security)), serverName: strings.TrimSpace(cfg.SNI),
	}
}

func (h *HttpConnectOutbound) ID() string        { return h.id }
func (h *HttpConnectOutbound) Protocol() string  { return "http" }
func (h *HttpConnectOutbound) SupportsUDP() bool { return false }
func (h *HttpConnectOutbound) Close() error      { return nil }

func (h *HttpConnectOutbound) DialUDP(_ context.Context, _ PhysicalDialer, _ TargetAddr) (net.Conn, error) {
	return nil, ErrUdpUnsupported
}

type bufferedConn struct {
	net.Conn
	r *bufio.Reader
}

func (bc *bufferedConn) Read(p []byte) (int, error) {
	return bc.r.Read(p)
}

func (h *HttpConnectOutbound) DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	proxyIP, tcpNet, err := resolveProxyServerIP(ctx, phys, h.host)
	if err != nil {
		return nil, err
	}
	proxyAddr := net.JoinHostPort(proxyIP.String(), strconv.Itoa(int(h.port)))
	conn, err := phys.DialContext(ctx, tcpNet, proxyAddr)
	if err != nil {
		return nil, wrapProxyTransportError(fmt.Errorf("dial http proxy %s: %w", proxyAddr, err))
	}
	raw := conn
	stop := context.AfterFunc(ctx, func() { _ = raw.Close() })
	defer stop()
	if ctx.Err() != nil {
		_ = conn.Close()
		return nil, ctx.Err()
	}
	if dl, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	} else {
		_ = conn.SetDeadline(time.Now().Add(8 * time.Second))
	}

	switch h.security {
	case "", "none":
	case "tls":
		name := h.serverName
		if name == "" {
			name = strings.Trim(h.host, "[]")
		}
		tc := tls.Client(raw, &tls.Config{ServerName: name, MinVersion: tls.VersionTLS12, NextProtos: []string{"http/1.1"}})
		if err := tc.HandshakeContext(ctx); err != nil {
			_ = raw.Close()
			return nil, wrapProxyTransportError(fmt.Errorf("proxy TLS: %w", err))
		}
		conn = tc
	default:
		_ = raw.Close()
		return nil, fmt.Errorf("unsupported HTTP proxy security")
	}
	dest := target.AddrString()
	var sb strings.Builder
	sb.WriteString("CONNECT ")
	sb.WriteString(dest)
	sb.WriteString(" HTTP/1.1\r\nHost: ")
	sb.WriteString(dest)
	sb.WriteString("\r\nProxy-Connection: Keep-Alive\r\n")
	if h.username != "" || h.password != "" {
		cred := base64.StdEncoding.EncodeToString([]byte(h.username + ":" + h.password))
		sb.WriteString("Proxy-Authorization: Basic ")
		sb.WriteString(cred)
		sb.WriteString("\r\n")
	}
	sb.WriteString("\r\n")

	if err := ctx.Err(); err != nil {
		_ = conn.Close()
		return nil, err
	}
	if _, err := conn.Write([]byte(sb.String())); err != nil {
		_ = conn.Close()
		return nil, wrapProxyTransportError(fmt.Errorf("http connect write: %w", err))
	}

	headers := &io.LimitedReader{R: conn, N: 16 << 10}
	br := bufio.NewReader(headers)
	statusLine, err := br.ReadString('\n')
	if err != nil {
		_ = conn.Close()
		return nil, wrapProxyTransportError(fmt.Errorf("http connect status read: %w", err))
	}
	// Drain headers until blank line
	for {
		line, herr := br.ReadString('\n')
		if herr != nil {
			_ = conn.Close()
			return nil, wrapProxyTransportError(fmt.Errorf("http connect header read: %w", herr))
		}
		if line == "\r\n" || line == "\n" {
			break
		}
	}

	headers.N = 1<<63 - 1 // keep buffered tunnel payload readable
	parts := strings.SplitN(strings.TrimSpace(statusLine), " ", 3)
	if len(parts) < 2 {
		_ = conn.Close()
		return nil, wrapProxyTransportError(fmt.Errorf("malformed http proxy status: %s", strings.TrimSpace(statusLine)))
	}
	code, _ := strconv.Atoi(parts[1])
	if code < 200 || code >= 300 {
		_ = conn.Close()
		if code == 407 || code >= 500 {
			return nil, wrapProxyTransportError(fmt.Errorf("http proxy error status %d", code))
		}
		return nil, fmt.Errorf("http connect failed with status %d", code)
	}

	if !stop() || ctx.Err() != nil {
		_ = conn.Close()
		return nil, ctx.Err()
	}
	_ = conn.SetDeadline(time.Time{})
	return &bufferedConn{Conn: conn, r: br}, nil
}

func (h *HttpConnectOutbound) Probe(ctx context.Context, phys PhysicalDialer) error {
	return probeHttp204ViaOutbound(ctx, h, phys)
}
