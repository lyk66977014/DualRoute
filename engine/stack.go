//go:build android

package main

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/icmp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const (
	nicID          tcpip.NICID = 1
	dialTimeout                = 10 * time.Second
	udpIdleTimeout             = 35 * time.Second
	dnsTimeout                 = 5 * time.Second
	uidCacheTTL                = 5 * time.Second
)

var (
	nextTunStackID atomic.Uint64
	tcpBufPool     = sync.Pool{New: func() any { b := make([]byte, 32*1024); return &b }}
	udpBufPool     = sync.Pool{New: func() any { b := make([]byte, 65535); return &b }}
	dnsBufPool     = sync.Pool{New: func() any { b := make([]byte, 4096); return &b }}
)

type uidCacheKey struct {
	proto   int
	srcIP   string
	srcPort int
}

type uidCacheEntry struct {
	uid       int
	expiresAt time.Time
}

type TunStack struct {
	mu       sync.Mutex
	stackID  uint64
	tunFd    *os.File
	ep       *channel.Endpoint
	stk      *stack.Stack
	router   *Router
	cancel   context.CancelFunc
	wg       sync.WaitGroup
	uidMu    sync.Mutex
	uidCache map[uidCacheKey]uidCacheEntry
}

func StartTunStack(router *Router, rawFd int, mtu int) (*TunStack, error) {
	if rawFd < 0 {
		return nil, fmt.Errorf("invalid tun fd %d", rawFd)
	}
	if mtu <= 0 {
		mtu = 1500
	}
	tunFile := os.NewFile(uintptr(rawFd), "dualroute-tun")
	if tunFile == nil {
		_ = syscall.Close(rawFd)
		return nil, fmt.Errorf("invalid tun fd %d", rawFd)
	}

	ep := channel.New(1024, uint32(mtu), "")

	stk := stack.New(stack.Options{
		NetworkProtocols: []stack.NetworkProtocolFactory{
			ipv4.NewProtocol,
			ipv6.NewProtocol,
		},
		TransportProtocols: []stack.TransportProtocolFactory{
			tcp.NewProtocol,
			udp.NewProtocol,
			icmp.NewProtocol4,
			icmp.NewProtocol6,
		},
	})

	if err := stk.CreateNIC(nicID, ep); err != nil {
		tunFile.Close()
		return nil, fmt.Errorf("CreateNIC: %v", err)
	}

	if err := stk.SetPromiscuousMode(nicID, true); err != nil {
		stk.Close()
		tunFile.Close()
		return nil, fmt.Errorf("SetPromiscuousMode: %v", err)
	}
	if err := stk.SetSpoofing(nicID, true); err != nil {
		stk.Close()
		tunFile.Close()
		return nil, fmt.Errorf("SetSpoofing: %v", err)
	}

	stk.SetRouteTable([]tcpip.Route{
		{Destination: header.IPv4EmptySubnet, NIC: nicID},
		{Destination: header.IPv6EmptySubnet, NIC: nicID},
	})

	sackOpt := tcpip.TCPSACKEnabled(true)
	_ = stk.SetTransportProtocolOption(tcp.ProtocolNumber, &sackOpt)
	modOpt := tcpip.TCPModerateReceiveBufferOption(true)
	_ = stk.SetTransportProtocolOption(tcp.ProtocolNumber, &modOpt)

	ctx, cancel := context.WithCancel(context.Background())
	ts := &TunStack{
		stackID:  nextTunStackID.Add(1),
		tunFd:    tunFile,
		ep:       ep,
		stk:      stk,
		router:   router,
		cancel:   cancel,
		uidCache: make(map[uidCacheKey]uidCacheEntry, 128),
	}

	ts.installForwarders(ctx)

	ts.wg.Add(2)
	go ts.readTunLoop(ctx, mtu)
	go ts.writeTunLoop(ctx)

	router.running.Store(true)
	logInfo(fmt.Sprintf("gVisor TunStack v0.7.0 started (fd=%d, mtu=%d)", rawFd, mtu))
	return ts, nil
}

func (ts *TunStack) Stop() {
	ts.stopInternal(true)
}

// StopForHandover tears down a superseded TunStack after its replacement has already started
// reading the new TUN FD, without flipping router.running to false or stopping health monitors.
func (ts *TunStack) StopForHandover() {
	ts.stopInternal(false)
}

func (ts *TunStack) stopInternal(clearGlobalState bool) {
	ts.mu.Lock()
	defer ts.mu.Unlock()
	if ts.cancel == nil {
		return
	}
	if clearGlobalState {
		ts.router.running.Store(false)
	}
	ts.cancel()
	ts.cancel = nil
	ts.router.CloseConnsForStack(ts.stackID)

	if clearGlobalState {
		ts.router.CloseAllConns()
		ts.router.health.StopAll()
	}
	if ts.ep != nil {
		ts.ep.Close()
	}
	if ts.tunFd != nil {
		_ = ts.tunFd.Close()
	}
	if ts.stk != nil {
		done := make(chan struct{})
		go func() {
			ts.stk.Close()
			ts.stk.Wait()
			close(done)
		}()
		select {
		case <-done:
		case <-time.After(3 * time.Second):
		}
	}
	ts.wg.Wait()
	if clearGlobalState {
		logInfo("gVisor TunStack stopped")
	} else {
		logInfo("gVisor TunStack handed over to replacement TUN")
	}
}

func (ts *TunStack) readTunLoop(ctx context.Context, mtu int) {
	defer ts.wg.Done()
	buf := make([]byte, mtu+128)
	for {
		n, err := ts.tunFd.Read(buf)
		if err != nil {
			if ctx.Err() == nil {
				logWarn("TUN read ended: " + err.Error())
			}
			return
		}
		if n < 20 {
			continue
		}
		var proto tcpip.NetworkProtocolNumber
		switch buf[0] >> 4 {
		case 4:
			proto = ipv4.ProtocolNumber
		case 6:
			proto = ipv6.ProtocolNumber
		default:
			continue
		}
		pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{
			Payload: buffer.MakeWithData(buf[:n]),
		})
		ts.ep.InjectInbound(proto, pkt)
		pkt.DecRef()
	}
}

func (ts *TunStack) writeTunLoop(ctx context.Context) {
	defer ts.wg.Done()
	for {
		pkt := ts.ep.ReadContext(ctx)
		if pkt == nil {
			return
		}
		view := pkt.ToView()
		_, err := ts.tunFd.Write(view.AsSlice())
		view.Release()
		pkt.DecRef()
		if err != nil && ctx.Err() == nil {
			logWarn("TUN write error: " + err.Error())
		}
	}
}

func (ts *TunStack) lookupUid(proto int, srcIP string, srcPort int, dstIP string, dstPort int) int {
	key := uidCacheKey{proto: proto, srcIP: srcIP, srcPort: srcPort}
	now := time.Now()

	if proto == syscall.IPPROTO_UDP {
		ts.uidMu.Lock()
		if entry, ok := ts.uidCache[key]; ok && now.Before(entry.expiresAt) {
			ts.uidMu.Unlock()
			return entry.uid
		}
		ts.uidMu.Unlock()
	}

	uid := resolveOwnerUid(proto, srcIP, srcPort, dstIP, dstPort)
	if uid <= 0 {
		time.Sleep(2 * time.Millisecond)
		uid = resolveOwnerUid(proto, srcIP, srcPort, dstIP, dstPort)
	}

	if uid > 0 && proto == syscall.IPPROTO_UDP {
		ts.uidMu.Lock()
		if len(ts.uidCache) > 512 {
			for k, v := range ts.uidCache {
				if now.After(v.expiresAt) {
					delete(ts.uidCache, k)
				}
			}
		}
		ts.uidCache[key] = uidCacheEntry{uid: uid, expiresAt: now.Add(uidCacheTTL)}
		ts.uidMu.Unlock()
	}
	return uid
}

func (ts *TunStack) physProvider(kind NetKind) (PhysicalDialer, bool) {
	pn, ok := ts.router.PhysicalNetForKind(kind)
	if !ok {
		return nil, false
	}
	return newAndroidPhysicalDialer(kind, pn), true
}

func (ts *TunStack) installForwarders(ctx context.Context) {
	tf := tcp.NewForwarder(ts.stk, 0, 2048, func(r *tcp.ForwarderRequest) {
		id := r.ID()
		srcIP := id.RemoteAddress.String()
		srcPort := int(id.RemotePort)
		dstIP := id.LocalAddress.String()
		dstPort := int(id.LocalPort)
		isV6 := id.LocalAddress.Len() == header.IPv6AddressSize

		// Android netd (opportunistic Private DNS) probes our own virtual TUN DNS IP on TCP/853.
		if dstPort == 853 && (dstIP == "198.18.0.2" || dstIP == "fd6e:6d65:7267::2") {
			r.Complete(true)
			return
		}

		uid := ts.lookupUid(syscall.IPPROTO_TCP, srcIP, srcPort, dstIP, dstPort)
		policy, dec := ts.router.DecideForFlow(uid, net.ParseIP(dstIP), dstPort, isV6)

		targetStr := net.JoinHostPort(dstIP, strconv.Itoa(dstPort))
		if !dec.Allow {
			r.Complete(true)
			ts.router.RecordEvent("TCP", uid, policy, targetStr, "DENY", dec.Reason)
			return
		}

		var wq waiter.Queue
		ep, tcperr := r.CreateEndpoint(&wq)
		if tcperr != nil {
			r.Complete(true)
			return
		}
		r.Complete(false)

		ep.SocketOptions().SetKeepAlive(true)
		idle := tcpip.KeepaliveIdleOption(60 * time.Second)
		_ = ep.SetSockOpt(&idle)
		interval := tcpip.KeepaliveIntervalOption(30 * time.Second)
		_ = ep.SetSockOpt(&interval)
		_ = ep.SetSockOptInt(tcpip.KeepaliveCountOption, 5)

		clientConn := gonet.NewTCPConn(&wq, ep)
		go ts.handleTCP(ctx, clientConn, uid, policy, dec, dstIP, dstPort, isV6)
	})
	ts.stk.SetTransportProtocolHandler(tcp.ProtocolNumber, tf.HandlePacket)

	uf := udp.NewForwarder(ts.stk, func(r *udp.ForwarderRequest) bool {
		id := r.ID()
		srcIP := id.RemoteAddress.String()
		srcPort := int(id.RemotePort)
		dstIP := id.LocalAddress.String()
		dstPort := int(id.LocalPort)
		isV6 := id.LocalAddress.Len() == header.IPv6AddressSize

		uid := ts.lookupUid(syscall.IPPROTO_UDP, srcIP, srcPort, dstIP, dstPort)
		policy, dec := ts.router.DecideForFlow(uid, net.ParseIP(dstIP), dstPort, isV6)

		targetStr := net.JoinHostPort(dstIP, strconv.Itoa(dstPort))
		if !dec.Allow {
			ts.router.RecordEvent("UDP", uid, policy, targetStr, "DENY", dec.Reason)
			return false
		}

		var wq waiter.Queue
		ep, tcperr := r.CreateEndpoint(&wq)
		if tcperr != nil {
			return false
		}
		clientConn := gonet.NewUDPConn(&wq, ep)
		go ts.handleUDP(ctx, clientConn, uid, policy, dec, dstIP, dstPort, isV6)
		return true
	})
	ts.stk.SetTransportProtocolHandler(udp.ProtocolNumber, uf.HandlePacket)
}

type watchedPair struct {
	pairCloser
	watch *flowWatch
}

func (p watchedPair) Close() error {
	p.watch.close()
	return p.pairCloser.Close()
}

type pairCloser struct {
	a io.Closer
	b io.Closer
}

func (p pairCloser) Close() error {
	_ = p.a.Close()
	_ = p.b.Close()
	return nil
}

func (ts *TunStack) resolveOutboundForFlow(
	protoLabel string,
	uid, policy int,
	dec RouteDecision,
	targetAddr string,
) (Outbound, bool) {
	return ts.router.ResolveFlowOutbound(protoLabel, uid, policy, dec, targetAddr)
}

func (ts *TunStack) handleTCP(
	ctx context.Context,
	client net.Conn,
	uid, policy int,
	dec RouteDecision,
	dstIP string,
	dstPort int,
	isV6 bool,
) {
	ts.router.activeTcp.Add(1)
	defer ts.router.activeTcp.Add(-1)
	defer client.Close()

	dialTargetIP := dstIP
	targetIsV6 := isV6
	protoLabel := "TCP"
	if dstPort == 53 && dec.DnsServer != "" {
		dialTargetIP = dec.DnsServer
		if ip := net.ParseIP(dialTargetIP); ip != nil {
			targetIsV6 = ip.To4() == nil
		}
		protoLabel = "DNS"
		if dec.Kind == KindWifi {
			ts.router.dnsWifiCount.Add(1)
		} else if dec.Kind == KindCellular {
			ts.router.dnsCellCount.Add(1)
		}
	}

	target := TargetAddr{
		IP:   net.ParseIP(dialTargetIP),
		Port: uint16(dstPort),
		IsV6: targetIsV6,
	}
	targetAddr := target.AddrString()

	outbound, ok := ts.resolveOutboundForFlow(protoLabel, uid, policy, dec, targetAddr)
	if !ok {
		return
	}
	phys := newAndroidPhysicalDialer(dec.Kind, dec.PhysNet)

	dialParent, dialTimeoutCancel := context.WithTimeout(ctx, dialTimeout)
	dialCtx, dialID, dialOk := ts.router.beginStackDial(ts.stackID, dialParent, uid, policy, dec, protoLabel, targetAddr)
	if !dialOk {
		dialTimeoutCancel()
		return
	}
	watch := ts.router.watch(ctx, uid, dec, phys, outbound, ts.physProvider)
	defer watch.close()
	upstream, err := outbound.DialTCP(dialCtx, phys, target)
	ts.router.EndFlowDial(dialID)
	dialTimeoutCancel()
	if err != nil {
		if !ts.router.decisionCurrent(uid, dec) {
			ts.router.blockedFlows.Add(1)
			ts.router.recordUidBlocked(uid)
			ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_cancelled_in_flight")
			return
		}
		if dec.NodeID != "" && isProxyTransportError(err) {
			watch.fail("proxy_transport", false)
		}
		ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, "ERR", err.Error())
		return
	}
	defer upstream.Close()

	connID, tracked := ts.router.TrackConnIfCurrent(ts.stackID, uid, dec, policy, protoLabel, targetAddr, watchedPair{pairCloser{client, upstream}, watch})
	if !tracked {
		return
	}
	defer ts.router.UntrackConn(connID)

	ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, dec.exitLabel(), dec.Reason)

	var wg sync.WaitGroup
	wg.Add(2)

	go func() {
		defer wg.Done()
		bp := tcpBufPool.Get().(*[]byte)
		defer tcpBufPool.Put(bp)
		buf := *bp
		firstWrite := true
		for {
			n, rerr := client.Read(buf)
			if rerr != nil && !errors.Is(rerr, io.EOF) {
				watch.close()
			}
			if n > 0 {
				dec.fallbackDemand.touch()
				ts.router.AddBytesForUID(uid, dec.Kind, int64(n))
				watch.sentBytes()
				if firstWrite {
					if !ts.router.decisionCurrent(uid, dec) {
						return
					}
					firstWrite = false
					watch.sentRequest(15 * time.Second)
				}
				if _, werr := upstream.Write(buf[:n]); werr != nil {
					watch.transportError(werr, "upstream_write")
					break
				}
			}
			if rerr != nil {
				break
			}
		}
		if tc, ok := upstream.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
	}()

	go func() {
		defer wg.Done()
		bp := tcpBufPool.Get().(*[]byte)
		defer tcpBufPool.Put(bp)
		buf := *bp
		for {
			n, rerr := upstream.Read(buf)
			if n > 0 {
				watch.response()
			}
			if rerr != nil {
				watch.transportError(rerr, "upstream_closed")
			}
			if n > 0 {
				dec.fallbackDemand.touch()
				ts.router.AddBytesForUID(uid, dec.Kind, int64(n))
				if _, werr := client.Write(buf[:n]); werr != nil {
					break
				}
			}
			if rerr != nil {
				break
			}
		}
		if hc, ok := client.(interface{ CloseWrite() error }); ok {
			_ = hc.CloseWrite()
		}
	}()

	wg.Wait()
}

func (ts *TunStack) handleUDP(
	ctx context.Context,
	client net.Conn,
	uid, policy int,
	dec RouteDecision,
	dstIP string,
	dstPort int,
	isV6 bool,
) {
	ts.router.activeUdp.Add(1)
	defer ts.router.activeUdp.Add(-1)
	defer client.Close()

	phys := newAndroidPhysicalDialer(dec.Kind, dec.PhysNet)

	// DNS-over-Proxy: send UDP/53 queries over TCP/53 through the selected proxy outbound
	// and clamp TTL <= 30s so fallback transitions never get stuck on stale cached IPs.
	if dstPort == 53 && dec.DnsMode == DnsOverProxy && dec.DnsServer != "" {
		dnsTarget := net.JoinHostPort(dec.DnsServer, "53")
		outbound, ok := ts.resolveOutboundForFlow("DNS", uid, policy, dec, dnsTarget)
		if !ok {
			return
		}
		if dec.Kind == KindWifi {
			ts.router.dnsWifiCount.Add(1)
		} else if dec.Kind == KindCellular {
			ts.router.dnsCellCount.Add(1)
		}
		bp := dnsBufPool.Get().(*[]byte)
		buf := *bp
		_ = client.SetReadDeadline(time.Now().Add(dnsTimeout))
		n, rerr := client.Read(buf)
		if rerr != nil || n < 12 {
			dnsBufPool.Put(bp)
			return
		}
		dec.fallbackDemand.touch()
		ts.router.AddBytesForUID(uid, dec.Kind, int64(n))
		dialCtx, dialID, dialOk := ts.router.beginStackDial(ts.stackID, ctx, uid, policy, dec, "DNS", dnsTarget)
		if !dialOk {
			dnsBufPool.Put(bp)
			return
		}
		watch := ts.router.watch(ctx, uid, dec, phys, outbound, ts.physProvider)
		defer watch.close()
		resp, derr := exchangeDnsOverProxyTCPTracked(dialCtx, ts.router, ts.stackID, uid, policy, dec, outbound, phys, dec.DnsServer, buf[:n], nil)
		ts.router.EndFlowDial(dialID)
		dnsBufPool.Put(bp)
		if derr != nil {
			if errors.Is(derr, ErrDnsFlowStale) {
				return
			}
			if !ts.router.decisionCurrent(uid, dec) {
				ts.router.blockedFlows.Add(1)
				ts.router.recordUidBlocked(uid)
				ts.router.RecordEvent("DNS", uid, policy, dnsTarget, "DENY", "uid_rule_gen_cancelled_in_flight")
				return
			}
			if dec.NodeID != "" && isProxyTransportError(derr) {
				watch.fail("dns_transport", false)
			}
			ts.router.RecordEvent("DNS", uid, policy, dnsTarget, "ERR", derr.Error())
			return
		}
		if !ts.router.decisionCurrent(uid, dec) {
			ts.router.blockedFlows.Add(1)
			ts.router.recordUidBlocked(uid)
			ts.router.RecordEvent("DNS", uid, policy, dnsTarget, "DENY", "uid_rule_gen_stale_post_dial")
			return
		}
		if dec.NodeID != "" {
			watch.response()
		}
		dec.fallbackDemand.touch()
		ts.router.AddBytesForUID(uid, dec.Kind, int64(len(resp)))
		ts.router.RecordEvent("DNS", uid, policy, dnsTarget, dec.exitLabel(), dec.Reason+"_dns_tcp")
		_, _ = client.Write(resp)
		return
	}

	// Direct UDP/53 DNS fast path:
	// 1) Suppress AAAA on IPv4-only physical links (or A on pure IPv6-only links) with instant empty NOERROR
	//    so apps never stall trying to dial unreachable IP families.
	// 2) Recompute targetIsV6 from dec.DnsServer so IPv6 TUN DNS queries (fd6e:6d65:7267::2)
	//    seamlessly forward to IPv4 DNS servers on IPv4-only roaming SIMs.
	if dstPort == 53 && dec.DnsMode == DnsPhysicalDirect && dec.DnsServer != "" {
		dnsTarget := net.JoinHostPort(dec.DnsServer, "53")
		outbound, ok := ts.resolveOutboundForFlow("DNS", uid, policy, dec, dnsTarget)
		if !ok {
			return
		}
		if dec.Kind == KindWifi {
			ts.router.dnsWifiCount.Add(1)
		} else if dec.Kind == KindCellular {
			ts.router.dnsCellCount.Add(1)
		}
		bp := dnsBufPool.Get().(*[]byte)
		defer dnsBufPool.Put(bp)
		buf := *bp
		_ = client.SetReadDeadline(time.Now().Add(dnsTimeout))
		n, rerr := client.Read(buf)
		if rerr != nil || n < 12 {
			return
		}
		dec.fallbackDemand.touch()
		ts.router.AddBytesForUID(uid, dec.Kind, int64(n))

		if !ts.router.decisionCurrent(uid, dec) {
			ts.router.blockedFlows.Add(1)
			ts.router.recordUidBlocked(uid)
			ts.router.RecordEvent("DNS", uid, policy, dnsTarget, "DENY", "uid_rule_gen_stale")
			return
		}

		if qtype, ok := extractDnsFirstQType(buf[:n]); ok && shouldSuppressDirectDnsQType(dec.PhysNet, qtype) {
			if emptyResp, ok := buildEmptyDnsNoError(buf[:n]); ok {
				dec.fallbackDemand.touch()
				ts.router.AddBytesForUID(uid, dec.Kind, int64(len(emptyResp)))
				_, _ = client.Write(emptyResp)
				return
			}
		}

		dnsIP := net.ParseIP(dec.DnsServer)
		if dnsIP == nil {
			return
		}
		target := TargetAddr{
			IP:   dnsIP,
			Port: 53,
			IsV6: dnsIP.To4() == nil,
		}
		targetAddr := target.AddrString()
		dialCtx, dialID, dialOk := ts.router.beginStackDial(ts.stackID, ctx, uid, policy, dec, "DNS", targetAddr)
		if !dialOk {
			return
		}
		upstream, err := outbound.DialUDP(dialCtx, phys, target)
		ts.router.EndFlowDial(dialID)
		if err != nil {
			if !ts.router.decisionCurrent(uid, dec) {
				ts.router.blockedFlows.Add(1)
				ts.router.recordUidBlocked(uid)
				ts.router.RecordEvent("DNS", uid, policy, targetAddr, "DENY", "uid_rule_gen_cancelled_in_flight")
				return
			}
			ts.router.RecordEvent("DNS", uid, policy, targetAddr, "ERR", err.Error())
			return
		}
		defer upstream.Close()

		connID, tracked := ts.router.TrackConnIfCurrent(ts.stackID, uid, dec, policy, "DNS", targetAddr, pairCloser{client, upstream})
		if !tracked {
			return
		}
		defer ts.router.UntrackConn(connID)

		ts.router.RecordEvent("DNS", uid, policy, targetAddr, dec.exitLabel(), dec.Reason)
		_ = upstream.SetDeadline(time.Now().Add(dnsTimeout))
		if !ts.router.decisionCurrent(uid, dec) {
			return
		}
		if _, werr := upstream.Write(buf[:n]); werr != nil {
			return
		}
		rn, rerr := upstream.Read(buf)
		if rerr != nil || rn <= 0 {
			return
		}
		if !ts.router.decisionCurrent(uid, dec) {
			return
		}
		dec.fallbackDemand.touch()
		ts.router.AddBytesForUID(uid, dec.Kind, int64(rn))
		_, _ = client.Write(buf[:rn])
		return
	}

	dialTargetIP := dstIP
	targetIsV6 := isV6
	protoLabel := "UDP"
	timeout := udpIdleTimeout
	if dstPort == 53 && dec.DnsServer != "" {
		dialTargetIP = dec.DnsServer
		if ip := net.ParseIP(dialTargetIP); ip != nil {
			targetIsV6 = ip.To4() == nil
		}
		protoLabel = "DNS"
		timeout = dnsTimeout
		if dec.Kind == KindWifi {
			ts.router.dnsWifiCount.Add(1)
		} else if dec.Kind == KindCellular {
			ts.router.dnsCellCount.Add(1)
		}
	}

	target := TargetAddr{
		IP:   net.ParseIP(dialTargetIP),
		Port: uint16(dstPort),
		IsV6: targetIsV6,
	}
	targetAddr := target.AddrString()

	outbound, ok := ts.resolveOutboundForFlow(protoLabel, uid, policy, dec, targetAddr)
	if !ok {
		return
	}

	if !outbound.SupportsUDP() {
		ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "proxy_udp_unsupported_fail_closed")
		return
	}

	dialCtx, dialID, dialOk := ts.router.beginStackDial(ts.stackID, ctx, uid, policy, dec, protoLabel, targetAddr)
	if !dialOk {
		return
	}
	watch := ts.router.watch(ctx, uid, dec, phys, outbound, ts.physProvider)
	defer watch.close()
	upstream, err := outbound.DialUDP(dialCtx, phys, target)
	ts.router.EndFlowDial(dialID)
	if err != nil {
		if !ts.router.decisionCurrent(uid, dec) {
			ts.router.blockedFlows.Add(1)
			ts.router.recordUidBlocked(uid)
			ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_cancelled_in_flight")
			return
		}
		if errors.Is(err, ErrUdpUnsupported) {
			ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "proxy_udp_unsupported_fail_closed")
			return
		}
		if dec.NodeID != "" && isProxyTransportError(err) {
			watch.fail("proxy_transport", false)
		}
		ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, "ERR", err.Error())
		return
	}
	defer upstream.Close()

	connID, tracked := ts.router.TrackConnIfCurrent(ts.stackID, uid, dec, policy, protoLabel, targetAddr, watchedPair{pairCloser{client, upstream}, watch})
	if !tracked {
		return
	}
	defer ts.router.UntrackConn(connID)

	ts.router.RecordEvent(protoLabel, uid, policy, targetAddr, dec.exitLabel(), dec.Reason)

	bufPool := &udpBufPool
	if dstPort == 53 {
		bufPool = &dnsBufPool
	}

	var wg sync.WaitGroup
	wg.Add(2)

	go func() {
		defer wg.Done()
		bp := bufPool.Get().(*[]byte)
		defer bufPool.Put(bp)
		buf := *bp
		firstWrite := true
		for {
			_ = client.SetReadDeadline(time.Now().Add(timeout))
			n, rerr := client.Read(buf)
			if rerr != nil && !errors.Is(rerr, io.EOF) {
				watch.close()
			}
			if n > 0 {
				dec.fallbackDemand.touch()
				ts.router.AddBytesForUID(uid, dec.Kind, int64(n))
				watch.sentBytes()
				if firstWrite {
					if !ts.router.decisionCurrent(uid, dec) {
						return
					}
					firstWrite = false
					watch.sentRequest(0)
				}
				if _, werr := upstream.Write(buf[:n]); werr != nil {
					watch.transportError(werr, "upstream_write")
					break
				}
			}
			if rerr != nil {
				break
			}
		}
		watch.close()
		_ = upstream.Close()
	}()

	go func() {
		defer wg.Done()
		bp := bufPool.Get().(*[]byte)
		defer bufPool.Put(bp)
		buf := *bp
		for {
			_ = upstream.SetReadDeadline(time.Now().Add(timeout))
			n, rerr := upstream.Read(buf)
			if n > 0 {
				watch.response()
			}
			if rerr != nil {
				watch.transportError(rerr, "upstream_closed")
			}
			if n > 0 {
				dec.fallbackDemand.touch()
				ts.router.AddBytesForUID(uid, dec.Kind, int64(n))
				if _, werr := client.Write(buf[:n]); werr != nil {
					break
				}
			}
			if rerr != nil {
				break
			}
		}
		_ = client.Close()
	}()

	wg.Wait()
}
