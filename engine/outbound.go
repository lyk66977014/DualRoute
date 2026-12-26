package main

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strconv"
	"time"
)

const (
	OutboundTypeDirect = "DIRECT"
	OutboundTypeProxy  = "PROXY"
	OutboundIDDirect   = "direct"
)

// ErrUdpUnsupported is returned when an outbound (e.g., HTTP CONNECT or SOCKS5 with UDP disabled)
// cannot carry UDP traffic. Callers MUST fail closed and never fall back to direct egress.
var ErrUdpUnsupported = errors.New("outbound does not support UDP")

// ProxyTransportError wraps errors originating from dialing, authenticating with, or speaking
// to the proxy server itself (as opposed to errors returned by the remote target destination).
type ProxyTransportError struct {
	Err error
}

func (e *ProxyTransportError) Error() string {
	return "proxy transport error: " + e.Err.Error()
}

func (e *ProxyTransportError) Unwrap() error {
	return e.Err
}

func wrapProxyTransportError(err error) error {
	if err == nil {
		return nil
	}
	var existing *ProxyTransportError
	if errors.As(err, &existing) {
		return err
	}
	return &ProxyTransportError{Err: err}
}

func isProxyTransportError(err error) bool {
	if err == nil {
		return false
	}
	var pe *ProxyTransportError
	return errors.As(err, &pe)
}

// PhysicalDialer is the sole legal egress boundary to an Android physical Network.
// Every Outbound (Direct, SOCKS5, HTTP, Xray/VLESS/Hysteria2/SS) MUST dial sockets
// and resolve proxy server hostnames exclusively through this interface so traffic
// can NEVER silently escape its bound physical network.
type PhysicalDialer interface {
	NetKind() NetKind
	NetHandle() uint64
	DnsServers() []string
	HasV4() bool
	HasV6() bool
	DialContext(ctx context.Context, network, addr string) (net.Conn, error)
	ListenPacket(ctx context.Context, network string) (net.PacketConn, error)
	ResolveIP(ctx context.Context, host string, preferV6 bool) ([]net.IP, error)
}

// TargetAddr represents the ultimate destination of a routed TCP or UDP flow.
// Domain is optional (populated by probes, TLS SNI sniffing, or FakeIP lookup).
type TargetAddr struct {
	IP     net.IP
	Domain string
	Port   uint16
	IsV6   bool
}

func (t TargetAddr) HostString() string {
	if t.Domain != "" {
		return t.Domain
	}
	if t.IP != nil {
		return t.IP.String()
	}
	return ""
}

func (t TargetAddr) AddrString() string {
	return net.JoinHostPort(t.HostString(), strconv.Itoa(int(t.Port)))
}

// Outbound abstracts DIRECT physical egress and pluggable proxy protocols
// (V0.5: SOCKS5/HTTP CONNECT; V0.6: Xray-core VLESS+REALITY/Hysteria2/SS/Trojan/VMess).
type Outbound interface {
	ID() string
	Protocol() string
	SupportsUDP() bool
	DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error)
	DialUDP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error)
	Probe(ctx context.Context, phys PhysicalDialer) error
	Close() error
}

// DirectOutbound dials the destination directly over the injected PhysicalDialer with zero overhead.
type DirectOutbound struct{}

var defaultDirectOutbound Outbound = &DirectOutbound{}

func (d *DirectOutbound) ID() string        { return OutboundIDDirect }
func (d *DirectOutbound) Protocol() string  { return "direct" }
func (d *DirectOutbound) SupportsUDP() bool { return true }

func (d *DirectOutbound) DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	network := "tcp4"
	if target.IsV6 {
		network = "tcp6"
	}
	return phys.DialContext(ctx, network, target.AddrString())
}

func (d *DirectOutbound) DialUDP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	network := "udp4"
	if target.IsV6 {
		network = "udp6"
	}
	return phys.DialContext(ctx, network, target.AddrString())
}

func (d *DirectOutbound) Probe(ctx context.Context, phys PhysicalDialer) error {
	if phys.NetHandle() == 0 {
		return fmt.Errorf("physical network unavailable")
	}
	return nil
}

func (d *DirectOutbound) Close() error { return nil }

// resolveProxyServerIP resolves the proxy server's own address strictly via phys.ResolveIP.
func resolveProxyServerIP(ctx context.Context, phys PhysicalDialer, host string) (net.IP, string, error) {
	if scopedProxyHost(host) {
		return nil, "", fmt.Errorf("unsupported scoped proxy address")
	}
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			if !phys.HasV4() {
				return nil, "", wrapProxyTransportError(fmt.Errorf("physical %s has no IPv4 for proxy %s", phys.NetKind(), host))
			}
			return ip4, "tcp4", nil
		}
		if !phys.HasV6() {
			return nil, "", wrapProxyTransportError(fmt.Errorf("physical %s has no IPv6 for proxy %s", phys.NetKind(), host))
		}
		return ip, "tcp6", nil
	}
	ips, err := phys.ResolveIP(ctx, host, !phys.HasV4() && phys.HasV6())
	if err != nil || len(ips) == 0 {
		if err == nil {
			err = fmt.Errorf("empty DNS answer for proxy host %s", host)
		}
		return nil, "", wrapProxyTransportError(err)
	}
	for _, ip := range ips {
		if ip4 := ip.To4(); ip4 != nil && phys.HasV4() {
			return ip4, "tcp4", nil
		}
		if ip.To4() == nil && phys.HasV6() {
			return ip, "tcp6", nil
		}
	}
	return nil, "", wrapProxyTransportError(fmt.Errorf("no matching IP family on %s for proxy %s", phys.NetKind(), host))
}

// isLanIP reports whether ip belongs to a local/private LAN subnet
// (RFC 1918, IPv4 link-local, IPv6 ULA fc00::/7, IPv6 link-local fe80::/10).
// Explicitly excludes 198.18.0.0/15 (benchmark/TUN/FakeIP range) and loopback.
func isLanIP(ip net.IP) bool {
	if ip == nil {
		return false
	}
	if ip4 := ip.To4(); ip4 != nil {
		if ip4[0] == 10 {
			return true
		}
		if ip4[0] == 172 && ip4[1] >= 16 && ip4[1] <= 31 {
			return true
		}
		if ip4[0] == 192 && ip4[1] == 168 {
			return true
		}
		if ip4[0] == 169 && ip4[1] == 254 {
			return true
		}
		return false
	}
	if len(ip) == net.IPv6len {
		if ip[0] == 0xfd && ip[1] == 0x6e && ip[2] == 0x6d && ip[3] == 0x65 &&
			ip[4] == 0x72 && ip[5] == 0x67 && ip[6] == 0x00 && ip[7] == 0x00 {
			return false
		}
		if (ip[0] & 0xfe) == 0xfc {
			return true
		}
		if ip[0] == 0xfe && (ip[1]&0xc0) == 0x80 {
			return true
		}
	}
	return false
}

// resolveViaPhysicalDialer resolves hostnames strictly through a bound PhysicalDialer's DNS servers.
func resolveViaPhysicalDialer(ctx context.Context, phys PhysicalDialer, host string, preferV6 bool) ([]net.IP, error) {
	if ip := net.ParseIP(host); ip != nil {
		return []net.IP{ip}, nil
	}
	dnsList := phys.DnsServers()
	if len(dnsList) == 0 {
		if p, ok := phys.(interface{ explicitDNS() bool }); ok && p.explicitDNS() {
			return nil, fmt.Errorf("configured_dns_unavailable")
		}
		if phys.NetKind() == KindWifi {
			dnsList = []string{"223.5.5.5", "119.29.29.29"}
		} else {
			dnsList = []string{"1.1.1.1", "8.8.8.8"}
		}
	}
	r := &net.Resolver{
		PreferGo: true,
		Dial: func(dctx context.Context, network, _ string) (net.Conn, error) {
			var lastErr error
			for _, srv := range dnsList {
				srvIP := net.ParseIP(srv)
				if srvIP == nil {
					continue
				}
				proto := "udp4"
				if srvIP.To4() == nil {
					if !phys.HasV6() {
						continue
					}
					proto = "udp6"
				} else if !phys.HasV4() {
					continue
				}
				c, err := phys.DialContext(diagResolver(dctx), proto, net.JoinHostPort(srv, "53"))
				if err == nil {
					return c, nil
				}
				lastErr = err
			}
			if lastErr == nil {
				lastErr = fmt.Errorf("no usable DNS server for handle=%d", phys.NetHandle())
			}
			return nil, lastErr
		},
	}
	resolveCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	if !phys.HasV6() {
		if !phys.HasV4() {
			return nil, fmt.Errorf("no IPv4 transport available")
		}
		return r.LookupIP(resolveCtx, "ip4", host)
	}
	addrs, err := r.LookupIPAddr(resolveCtx, host)
	if err != nil {
		return nil, err
	}
	var v4s, v6s []net.IP
	for _, a := range addrs {
		if a.IP.To4() != nil {
			v4s = append(v4s, a.IP)
		} else {
			v6s = append(v6s, a.IP)
		}
	}
	if preferV6 {
		return append(v6s, v4s...), nil
	}
	return append(v4s, v6s...), nil
}
