//go:build with_xray

package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/xtls/xray-core/app/proxyman"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/common/serial"
	xcore "github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/transport/internet"
	xtls "github.com/xtls/xray-core/transport/internet/tls"
	"google.golang.org/protobuf/proto"

	// Minimal Xray-core client outbound & transport registration (MPL-2.0, build-tag isolated).
	_ "github.com/xtls/xray-core/app/dispatcher"
	_ "github.com/xtls/xray-core/app/log"
	_ "github.com/xtls/xray-core/app/policy"
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
	_ "github.com/xtls/xray-core/main/json"
	_ "github.com/xtls/xray-core/proxy/freedom"
	_ "github.com/xtls/xray-core/proxy/hysteria"
	_ "github.com/xtls/xray-core/proxy/shadowsocks"
	_ "github.com/xtls/xray-core/proxy/shadowsocks_2022"
	_ "github.com/xtls/xray-core/proxy/trojan"
	_ "github.com/xtls/xray-core/proxy/vless/outbound"
	_ "github.com/xtls/xray-core/proxy/vmess/outbound"
	_ "github.com/xtls/xray-core/transport/internet/finalmask/salamander"
	_ "github.com/xtls/xray-core/transport/internet/grpc"
	_ "github.com/xtls/xray-core/transport/internet/httpupgrade"
	_ "github.com/xtls/xray-core/transport/internet/hysteria"
	_ "github.com/xtls/xray-core/transport/internet/reality"
	_ "github.com/xtls/xray-core/transport/internet/splithttp"
	_ "github.com/xtls/xray-core/transport/internet/tcp"
	_ "github.com/xtls/xray-core/transport/internet/tls"
	_ "github.com/xtls/xray-core/transport/internet/udp"
	_ "github.com/xtls/xray-core/transport/internet/websocket"
)

// xrayPhysicalSystemDialer routes EVERY Xray-core TCP & UDP (including Hysteria2 QUIC & port-hopping)
// socket strictly through the PhysicalDialer registered for sockopt.Interface ("dr:<kind>:<handle>").
// Fail-closed: if a socket is missing a valid bound token, it is refused rather than leaking to OS default.
type xrayPhysicalSystemDialer struct {
	mu      sync.RWMutex
	dialers map[string]PhysicalDialer
	servers map[string]diagServer
}

var (
	xraySlotSequence atomic.Uint64
	xrayDialerOnce   sync.Once
	xrayDialerInst   = &xrayPhysicalSystemDialer{
		dialers: make(map[string]PhysicalDialer),
	}
)

func ensureXraySystemDialerInstalled() {
	xrayDialerOnce.Do(func() {
		internet.UseAlternativeSystemDialer(xrayDialerInst)
	})
}

func (d *xrayPhysicalSystemDialer) register(token string, phys PhysicalDialer, cfg ...diagServer) {
	d.mu.Lock()
	d.dialers[token] = phys
	if len(cfg) > 0 {
		if d.servers == nil {
			d.servers = make(map[string]diagServer)
		}
		d.servers[token] = cfg[0]
	}
	d.mu.Unlock()
}

func (d *xrayPhysicalSystemDialer) unregister(token string) {
	d.mu.Lock()
	delete(d.dialers, token)
	delete(d.servers, token)
	d.mu.Unlock()
}

func (d *xrayPhysicalSystemDialer) lookup(sockopt *internet.SocketConfig) (PhysicalDialer, error) {
	if sockopt == nil || sockopt.Interface == "" {
		return nil, wrapProxyTransportError(fmt.Errorf("xray dialer refused unbound socket (missing physical interface token)"))
	}
	d.mu.RLock()
	phys := d.dialers[sockopt.Interface]
	d.mu.RUnlock()
	if phys == nil || phys.NetHandle() == 0 {
		return nil, wrapProxyTransportError(fmt.Errorf("physical network unavailable for token %s", sockopt.Interface))
	}
	return phys, nil
}

func (d *xrayPhysicalSystemDialer) Dial(
	ctx context.Context,
	_ xnet.Address,
	dest xnet.Destination,
	sockopt *internet.SocketConfig,
) (net.Conn, error) {
	phys, err := d.lookup(sockopt)
	if err != nil {
		return nil, err
	}

	var resolvedIP net.IP
	var tcpNet string
	if dest.Address.Family().IsDomain() {
		resolvedIP, tcpNet, err = resolveProxyServerIP(ctx, phys, dest.Address.Domain())
		if err != nil {
			return nil, err
		}
	} else {
		ip := dest.Address.IP()
		if ip4 := ip.To4(); ip4 != nil {
			if !phys.HasV4() {
				return nil, wrapProxyTransportError(fmt.Errorf("physical %s has no IPv4 for %s", phys.NetKind(), ip))
			}
			resolvedIP = ip4
			tcpNet = "tcp4"
		} else {
			if !phys.HasV6() {
				return nil, wrapProxyTransportError(fmt.Errorf("physical %s has no IPv6 for %s", phys.NetKind(), ip))
			}
			resolvedIP = ip
			tcpNet = "tcp6"
		}
	}

	port := int(dest.Port)
	if activeDiag() != nil {
		d.mu.RLock()
		cfg := d.servers[sockopt.Interface]
		d.mu.RUnlock()
		host := resolvedIP.String()
		if dest.Address.Family().IsDomain() {
			host = dest.Address.Domain()
		}
		ctx = diagServerCtx(ctx, cfg, host, port, resolvedIP)
	}
	if dest.Network == xnet.Network_UDP {
		udpNet := "udp4"
		if tcpNet == "tcp6" {
			udpNet = "udp6"
		}
		pc, err := phys.ListenPacket(ctx, udpNet)
		if err != nil {
			return nil, wrapProxyTransportError(fmt.Errorf("xray udp bind %s: %w", phys.NetKind(), err))
		}
		return &internet.PacketConnWrapper{
			PacketConn: pc,
			Dest: &net.UDPAddr{
				IP:   resolvedIP,
				Port: port,
			},
		}, nil
	}

	dialCtx, dialCancel := context.WithTimeout(ctx, 10*time.Second)
	defer dialCancel()
	conn, err := phys.DialContext(dialCtx, tcpNet, net.JoinHostPort(resolvedIP.String(), strconv.Itoa(port)))
	if err != nil {
		return nil, wrapProxyTransportError(fmt.Errorf("xray tcp dial %s: %w", phys.NetKind(), err))
	}
	return conn, nil
}

func (d *xrayPhysicalSystemDialer) DestIpAddress() net.IP {
	return nil
}

type xraySlotInstance struct {
	handle uint64
	token  string
	inst   *xcore.Instance
}

// XrayOutbound runs a lightweight inbound-free Xray-core instance per bound physical network handle,
// guaranteeing strict physical-NIC isolation for VLESS+REALITY, Hysteria2, Shadowsocks, Trojan, and VMess.
type XrayOutbound struct {
	cfg      ProxyNodeConfig
	mu       sync.Mutex
	slots    map[NetKind]*xraySlotInstance
	closed   bool
	previous NetworkState
	handles  *[2]uint64
}

func buildXrayOutbound(cfg ProxyNodeConfig) Outbound {
	ensureXraySystemDialerInstalled()
	return &XrayOutbound{
		cfg:   cfg,
		slots: make(map[NetKind]*xraySlotInstance),
	}
}

// An exit lookup must not retain a live instance for an otherwise idle path.
func (x *XrayOutbound) temporaryExitOutbound() Outbound { return buildXrayOutbound(x.cfg) }

func (x *XrayOutbound) ID() string        { return "node:" + x.cfg.ID }
func (x *XrayOutbound) Protocol() string  { return strings.ToLower(x.cfg.Protocol) }
func (x *XrayOutbound) SupportsUDP() bool { return x.cfg.UdpEnabled }

func (x *XrayOutbound) getOrStartInstance(phys PhysicalDialer) (*xcore.Instance, error) {
	if phys == nil || phys.NetHandle() == 0 {
		return nil, wrapProxyTransportError(fmt.Errorf("physical network unavailable"))
	}
	kind := phys.NetKind()
	handle := phys.NetHandle()

	x.mu.Lock()
	defer x.mu.Unlock()

	if x.closed {
		return nil, wrapProxyTransportError(fmt.Errorf("xray outbound closed"))
	}

	if x.handles != nil && ((kind == KindWifi && x.handles[0] != handle) || (kind == KindCellular && x.handles[1] != handle)) {
		return nil, wrapProxyTransportError(fmt.Errorf("physical network changed"))
	}
	if existing, ok := x.slots[kind]; ok {
		if existing.handle == handle && existing.inst != nil {
			// Refresh dialer reference in case DNS/V4/V6 flags updated on same handle.
			xrayDialerInst.register(existing.token, phys)
			return existing.inst, nil
		}
		// Physical network handle changed -> tear down stale instance cleanly.
		xrayDialerInst.unregister(existing.token)
		if existing.inst != nil {
			_ = existing.inst.Close()
		}
		delete(x.slots, kind)
	}

	// A short-lived test and a newly applied binding can overlap during a reload.
	// Their teardown must never unregister each other's physical dialer.
	token := fmt.Sprintf("dr:%s:%d:%d", kind, handle, xraySlotSequence.Add(1))
	xrayDialerInst.register(token, phys, diagServer{x.cfg.Host, x.cfg.Port, x.cfg.ID})

	cfgBytes, err := buildXrayClientConfigJSON(x.cfg, token)
	if err != nil {
		xrayDialerInst.unregister(token)
		return nil, wrapProxyTransportError(fmt.Errorf("build xray config (%s): %w", x.cfg.Protocol, err))
	}

	pbCfg, err := xcore.LoadConfig("json", bytes.NewReader(cfgBytes))
	if err != nil {
		xrayDialerInst.unregister(token)
		return nil, wrapProxyTransportError(fmt.Errorf("parse xray config (%s): %w", x.cfg.Protocol, err))
	}
	if x.cfg.AllowInsecure && x.cfg.PinSHA256 == "" {
		enableAllowInsecureOnProtobuf(pbCfg)
	}

	inst, err := xcore.New(pbCfg)
	if err != nil {
		xrayDialerInst.unregister(token)
		return nil, wrapProxyTransportError(fmt.Errorf("init xray instance (%s): %w", x.cfg.Protocol, err))
	}
	if err := inst.Start(); err != nil {
		_ = inst.Close()
		xrayDialerInst.unregister(token)
		return nil, wrapProxyTransportError(fmt.Errorf("start xray instance (%s): %w", x.cfg.Protocol, err))
	}

	x.slots[kind] = &xraySlotInstance{
		handle: handle,
		token:  token,
		inst:   inst,
	}
	return inst, nil
}

func toXrayDest(network xnet.Network, target TargetAddr) xnet.Destination {
	var addr xnet.Address
	if target.Domain != "" {
		addr = xnet.DomainAddress(target.Domain)
	} else {
		addr = xnet.IPAddress(target.IP)
	}
	return xnet.Destination{
		Network: network,
		Address: addr,
		Port:    xnet.Port(target.Port),
	}
}

type cancelOnCloseConn struct {
	net.Conn
	cancel context.CancelFunc
	once   sync.Once
}

func (c *cancelOnCloseConn) Close() error {
	c.once.Do(c.cancel)
	return c.Conn.Close()
}

func (x *XrayOutbound) DialTCP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	inst, err := x.getOrStartInstance(phys)
	if err != nil {
		return nil, err
	}
	// xcore.Dial binds the passed context to the ENTIRE stream lifetime (not just dial).
	// Decouple from caller's short-lived dialCtx so canceling dialCtx right after DialTCP returns
	// does not immediately kill the active Xray stream; cancel strictly on conn.Close().
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	streamCtx, streamCancel := context.WithCancel(diagStreamRoot(ctx))
	stop := context.AfterFunc(ctx, streamCancel)
	conn, err := xcore.Dial(streamCtx, inst, toXrayDest(xnet.Network_TCP, target))
	if !stop() || ctx.Err() != nil {
		streamCancel()
		if conn != nil {
			_ = conn.Close()
		}
		return nil, ctx.Err()
	}
	if err != nil {
		streamCancel()
		return nil, wrapProxyTransportError(fmt.Errorf("xray dial tcp (%s): %w", x.cfg.Protocol, err))
	}
	return &cancelOnCloseConn{Conn: conn, cancel: streamCancel}, nil
}

func (x *XrayOutbound) DialUDP(ctx context.Context, phys PhysicalDialer, target TargetAddr) (net.Conn, error) {
	if !x.cfg.UdpEnabled {
		return nil, ErrUdpUnsupported
	}
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	inst, err := x.getOrStartInstance(phys)
	if err != nil {
		return nil, err
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	streamCtx, streamCancel := context.WithCancel(diagStreamRoot(ctx))
	stop := context.AfterFunc(ctx, streamCancel)
	conn, err := xcore.Dial(streamCtx, inst, toXrayDest(xnet.Network_UDP, target))
	if !stop() || ctx.Err() != nil {
		streamCancel()
		if conn != nil {
			_ = conn.Close()
		}
		return nil, ctx.Err()
	}
	if err != nil {
		streamCancel()
		return nil, wrapProxyTransportError(fmt.Errorf("xray dial udp (%s): %w", x.cfg.Protocol, err))
	}
	return &cancelOnCloseConn{Conn: conn, cancel: streamCancel}, nil
}

func (x *XrayOutbound) Probe(ctx context.Context, phys PhysicalDialer) error {
	// A URL Test may cover hundreds of cold members. Do not pin an Xray
	// instance for every member just because it was measured.
	if phys == nil || phys.NetHandle() == 0 {
		return wrapProxyTransportError(fmt.Errorf("physical network unavailable"))
	}
	x.mu.Lock()
	slot := x.slots[phys.NetKind()]
	warm := slot != nil && slot.handle == phys.NetHandle()
	closed := x.closed
	x.mu.Unlock()
	if closed || ctx.Err() != nil {
		return wrapProxyTransportError(fmt.Errorf("probe no longer active"))
	}
	if !warm {
		temp := buildXrayOutbound(x.cfg)
		defer temp.Close()
		return probeHttp204ViaOutbound(ctx, temp, phys)
	}
	return probeHttp204ViaOutbound(ctx, x, phys)
}

// Detach before publishing the new network. Close only the captured old instances.
func (x *XrayOutbound) updateHandles(ns NetworkState) func() {
	x.mu.Lock()
	defer x.mu.Unlock()
	prev := x.previous
	x.previous = ns
	x.handles = &[2]uint64{ns.Wifi.Handle, ns.Cellular.Handle}
	var old []*xraySlotInstance
	for kind, slot := range x.slots {
		if (kind == KindWifi && (slot.handle != ns.Wifi.Handle || (prev.Wifi.Handle == slot.handle && invalidPath(routeKey{node: x.cfg.ID, handle: slot.handle}, x.cfg.Host, prev.Wifi, ns.Wifi)))) || (kind == KindCellular && (slot.handle != ns.Cellular.Handle || (prev.Cellular.Handle == slot.handle && invalidPath(routeKey{node: x.cfg.ID, handle: slot.handle}, x.cfg.Host, prev.Cellular, ns.Cellular)))) {
			delete(x.slots, kind)
			old = append(old, slot)
		}
	}
	if len(old) == 0 {
		return nil
	}
	return func() {
		for _, slot := range old {
			xrayDialerInst.unregister(slot.token)
			_ = slot.inst.Close()
		}
	}
}

func (x *XrayOutbound) releaseUnusedPaths(paths map[PathHealthKey]bool) {
	x.mu.Lock()
	var removed []*xraySlotInstance
	for kind, slot := range x.slots {
		if !paths[PathHealthKey{Kind: kind, NodeID: x.cfg.ID}] {
			delete(x.slots, kind)
			removed = append(removed, slot)
		}
	}
	x.mu.Unlock()
	for _, slot := range removed {
		xrayDialerInst.unregister(slot.token)
		_ = slot.inst.Close()
	}
}

func (x *XrayOutbound) Close() error {
	x.mu.Lock()
	x.closed = true
	slots := x.slots
	x.slots = make(map[NetKind]*xraySlotInstance)
	x.mu.Unlock()

	for _, slot := range slots {
		xrayDialerInst.unregister(slot.token)
		if slot.inst != nil {
			_ = slot.inst.Close()
		}
	}
	return nil
}

func parseAlpnList(raw string) []string {
	if strings.TrimSpace(raw) == "" {
		return nil
	}
	parts := strings.Split(raw, ",")
	out := make([]string, 0, len(parts))
	for _, p := range parts {
		if t := strings.TrimSpace(p); t != "" {
			out = append(out, t)
		}
	}
	return out
}

// buildXrayClientConfigJSON compiles ProxyNodeConfig into a self-contained Xray-core JSON config
// with zero inbounds and one outbound tagged "proxy" bound to sockopt.interface = ifaceToken.
func buildXrayClientConfigJSON(cfg ProxyNodeConfig, ifaceToken string) ([]byte, error) {
	if !validProxySecurity(cfg) {
		return nil, fmt.Errorf("unsupported transport security")
	}
	proto := strings.ToLower(strings.TrimSpace(cfg.Protocol))
	if proto == "hy2" {
		proto = "hysteria2"
	} else if proto == "ss" {
		proto = "shadowsocks"
	}

	var outbound map[string]any
	stream := map[string]any{
		"sockopt": map[string]any{
			"interface": ifaceToken,
		},
	}

	switch proto {
	case "vless":
		uid := strings.TrimSpace(cfg.UUID)
		if uid == "" {
			uid = strings.TrimSpace(cfg.Password)
		}
		if uid == "" {
			return nil, fmt.Errorf("vless requires uuid")
		}
		enc := strings.TrimSpace(cfg.Encryption)
		if enc == "" {
			enc = "none"
		}
		user := map[string]any{
			"id":         uid,
			"encryption": enc,
		}
		if f := strings.TrimSpace(cfg.Flow); f != "" {
			user["flow"] = f
		}
		outbound = map[string]any{
			"tag":      "proxy",
			"protocol": "vless",
			"settings": map[string]any{
				"vnext": []map[string]any{
					{
						"address": cfg.Host,
						"port":    cfg.Port,
						"users":   []map[string]any{user},
					},
				},
			},
		}
		applyCommonTransportAndSecurity(stream, cfg, "none")

	case "vmess":
		uid := strings.TrimSpace(cfg.UUID)
		if uid == "" {
			uid = strings.TrimSpace(cfg.Password)
		}
		if uid == "" {
			return nil, fmt.Errorf("vmess requires uuid")
		}
		sec := strings.TrimSpace(cfg.Encryption)
		if sec == "" {
			sec = "auto"
		}
		outbound = map[string]any{
			"tag":      "proxy",
			"protocol": "vmess",
			"settings": map[string]any{
				"vnext": []map[string]any{
					{
						"address": cfg.Host,
						"port":    cfg.Port,
						"users": []map[string]any{
							{
								"id":       uid,
								"security": sec,
							},
						},
					},
				},
			},
		}
		applyCommonTransportAndSecurity(stream, cfg, "none")

	case "trojan":
		if cfg.Password == "" {
			return nil, fmt.Errorf("trojan requires password")
		}
		outbound = map[string]any{
			"tag":      "proxy",
			"protocol": "trojan",
			"settings": map[string]any{
				"servers": []map[string]any{
					{
						"address":  cfg.Host,
						"port":     cfg.Port,
						"password": cfg.Password,
					},
				},
			},
		}
		applyCommonTransportAndSecurity(stream, cfg, "tls")

	case "shadowsocks":
		method := strings.TrimSpace(cfg.Encryption)
		if method == "" {
			return nil, fmt.Errorf("shadowsocks requires encryption method")
		}
		if cfg.Password == "" {
			return nil, fmt.Errorf("shadowsocks requires password")
		}
		outbound = map[string]any{
			"tag":      "proxy",
			"protocol": "shadowsocks",
			"settings": map[string]any{
				"servers": []map[string]any{
					{
						"address":  cfg.Host,
						"port":     cfg.Port,
						"method":   method,
						"password": cfg.Password,
					},
				},
			},
		}
		applyCommonTransportAndSecurity(stream, cfg, "none")

	case "hysteria2":
		auth := cfg.Password
		if auth == "" {
			auth = cfg.Username
		}
		outbound = map[string]any{
			"tag":      "proxy",
			"protocol": "hysteria",
			"settings": map[string]any{
				"version": 2,
				"address": cfg.Host,
				"port":    cfg.Port,
			},
		}
		stream["network"] = "hysteria"
		stream["hysteriaSettings"] = map[string]any{
			"version": 2,
			"auth":    auth,
		}
		stream["security"] = "tls"
		sni := strings.TrimSpace(cfg.SNI)
		if sni == "" {
			sni = cfg.Host
		}
		tlsSettings := map[string]any{
			"serverName": sni,
		}
		if pin := strings.TrimSpace(cfg.PinSHA256); pin != "" {
			tlsSettings["pinnedPeerCertSha256"] = pin
		}
		if alpn := parseAlpnList(cfg.ALPN); len(alpn) > 0 {
			tlsSettings["alpn"] = alpn
		} else {
			tlsSettings["alpn"] = []string{"h3"}
		}
		stream["tlsSettings"] = tlsSettings

		finalMask := map[string]any{}
		if strings.EqualFold(strings.TrimSpace(cfg.Hy2Obfs), "salamander") && cfg.Hy2ObfsPassword != "" {
			finalMask["udp"] = []map[string]any{
				{
					"type": "salamander",
					"settings": map[string]any{
						"password": cfg.Hy2ObfsPassword,
					},
				},
			}
		}
		quicParams := map[string]any{}
		if cfg.Hy2UpMbps > 0 {
			quicParams["brutalUp"] = fmt.Sprintf("%d mbps", cfg.Hy2UpMbps)
		}
		if cfg.Hy2DownMbps > 0 {
			quicParams["brutalDown"] = fmt.Sprintf("%d mbps", cfg.Hy2DownMbps)
		}
		// NOTE: Intentionally omit quicParams["udpHop"] on xray-core@v1.260327.0.
		// Upstream transport/internet/hysteria/dialer.go:399 unconditionally calls
		// `raw.Close()` when `internet.DialSystem(...)` returns `(nil, err)`, which
		// causes an unrecoverable SIGSEGV/SIGABRT process crash whenever a background
		// hop tick fires after a probe stream closes or during any network blip.
		// Connecting directly to the node's primary cfg.Port keeps Hysteria2 QUIC +
		// TLS + Salamander + Brutal fully functional without crashing the process.
		_ = cfg.Hy2Ports
		if len(quicParams) > 0 {
			finalMask["quicParams"] = quicParams
		}
		if len(finalMask) > 0 {
			stream["finalmask"] = finalMask
		}

	default:
		return nil, fmt.Errorf("unsupported xray protocol: %s", cfg.Protocol)
	}

	outbound["streamSettings"] = stream

	root := map[string]any{
		"log": map[string]any{
			"loglevel": "warning",
		},
		"outbounds": []map[string]any{outbound},
	}
	return json.Marshal(root)
}

func applyCommonTransportAndSecurity(stream map[string]any, cfg ProxyNodeConfig, defaultSecurity string) {
	network := strings.ToLower(strings.TrimSpace(cfg.Network))
	if network == "" || network == "raw" {
		network = "tcp"
	}
	switch network {
	case "ws", "websocket":
		stream["network"] = "ws"
		ws := map[string]any{}
		if cfg.TransportPath != "" {
			ws["path"] = cfg.TransportPath
		}
		if cfg.TransportHost != "" {
			ws["host"] = cfg.TransportHost
		}
		stream["wsSettings"] = ws
	case "grpc":
		stream["network"] = "grpc"
		grpcCfg := map[string]any{}
		if cfg.TransportPath != "" {
			grpcCfg["serviceName"] = cfg.TransportPath
		}
		if cfg.TransportHost != "" {
			grpcCfg["authority"] = cfg.TransportHost
		}
		stream["grpcSettings"] = grpcCfg
	case "xhttp", "splithttp":
		stream["network"] = "xhttp"
		xh := map[string]any{}
		if cfg.TransportPath != "" {
			xh["path"] = cfg.TransportPath
		}
		if cfg.TransportHost != "" {
			xh["host"] = cfg.TransportHost
		}
		if m := strings.TrimSpace(cfg.TransportMode); m != "" {
			xh["mode"] = m
		}
		stream["xhttpSettings"] = xh
	case "httpupgrade":
		stream["network"] = "httpupgrade"
		hu := map[string]any{}
		if cfg.TransportPath != "" {
			hu["path"] = cfg.TransportPath
		}
		if cfg.TransportHost != "" {
			hu["host"] = cfg.TransportHost
		}
		stream["httpupgradeSettings"] = hu
	default:
		stream["network"] = "tcp"
	}

	sec := strings.ToLower(strings.TrimSpace(cfg.Security))
	if sec == "" {
		sec = defaultSecurity
	}
	switch sec {
	case "tls":
		stream["security"] = "tls"
		sni := strings.TrimSpace(cfg.SNI)
		if sni == "" {
			if cfg.TransportHost != "" {
				sni = cfg.TransportHost
			} else {
				sni = cfg.Host
			}
		}
		tlsCfg := map[string]any{
			"serverName": sni,
		}
		if pin := strings.TrimSpace(cfg.PinSHA256); pin != "" {
			tlsCfg["pinnedPeerCertSha256"] = pin
		}
		if fp := strings.TrimSpace(cfg.Fingerprint); fp != "" {
			tlsCfg["fingerprint"] = fp
		}
		if alpn := parseAlpnList(cfg.ALPN); len(alpn) > 0 {
			tlsCfg["alpn"] = alpn
		}
		stream["tlsSettings"] = tlsCfg

	case "reality":
		stream["security"] = "reality"
		fp := strings.TrimSpace(cfg.Fingerprint)
		if fp == "" {
			fp = "chrome"
		}
		spx := cfg.SpiderX
		if spx == "" {
			spx = "/"
		}
		stream["realitySettings"] = map[string]any{
			"serverName":  strings.TrimSpace(cfg.SNI),
			"fingerprint": fp,
			"publicKey":   strings.TrimSpace(cfg.PublicKey),
			"shortId":     strings.TrimSpace(cfg.ShortID),
			"spiderX":     spx,
		}
	case "none":
		stream["security"] = "none"
	}
}

// enableAllowInsecureOnProtobuf patches tls.Config.AllowInsecure on the compiled protobuf
// so user-imported legacy `insecure=1` links (common in Hysteria2 self-signed servers) still work
// past Xray-core v26's JSON sunset gate when pinnedPeerCertSha256 is not provided.
func enableAllowInsecureOnProtobuf(pbCfg *xcore.Config) {
	if pbCfg == nil {
		return
	}
	for _, ob := range pbCfg.Outbound {
		if ob.SenderSettings == nil {
			continue
		}
		var sender proxyman.SenderConfig
		if err := proto.Unmarshal(ob.SenderSettings.Value, &sender); err != nil {
			continue
		}
		if sender.StreamSettings == nil {
			continue
		}
		modified := false
		for i, sec := range sender.StreamSettings.SecuritySettings {
			if sec == nil {
				continue
			}
			inst, err := sec.GetInstance()
			if err != nil {
				continue
			}
			if tlsCfg, ok := inst.(*xtls.Config); ok {
				tlsCfg.AllowInsecure = true
				sender.StreamSettings.SecuritySettings[i] = serial.ToTypedMessage(tlsCfg)
				modified = true
			}
		}
		if modified {
			ob.SenderSettings = serial.ToTypedMessage(&sender)
		}
	}
}
