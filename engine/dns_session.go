//go:build android

package main

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"sync"
	"time"
)

// Bound concurrent upstream work across sessions, including TCP and handovers.
var dnsWorkers = make(chan struct{}, 128)

func acquireDNS(ctx context.Context) bool {
	select {
	case dnsWorkers <- struct{}{}:
		return true
	case <-ctx.Done():
		return false
	}
}

// The endpoint owns the full UDP tuple. Keep reading while a previous
// exchange is in flight so parallel queries are not lost on endpoint close.
func (ts *TunStack) serveDatagrams(ctx context.Context, c net.Conn, uid, pol int, d RouteDecision, ip string) {
	id, ok := ts.router.TrackConnIfCurrent(ts.stackID, uid, d, pol, "DNS", ip, c)
	if !ok {
		return
	}
	defer ts.router.UntrackConn(id)
	var wg sync.WaitGroup
	defer wg.Wait()
	slots := make(chan struct{}, 8)
	for {
		select {
		case slots <- struct{}{}:
		case <-ctx.Done():
			return
		}
		bp := dnsBufPool.Get().(*[]byte)
		_ = c.SetReadDeadline(time.Now().Add(time.Second))
		n, e := c.Read(*bp)
		if timeout, ok := e.(net.Error); ok && timeout.Timeout() && len(slots) > 1 && ctx.Err() == nil && ts.router.decisionCurrent(uid, d) {
			dnsBufPool.Put(bp)
			<-slots
			continue
		}
		if e != nil || !ts.router.decisionCurrent(uid, d) {
			dnsBufPool.Put(bp)
			return
		}
		if n < 12 || n > 4096 {
			dnsBufPool.Put(bp)
			<-slots
			continue
		}
		if !acquireDNS(ctx) {
			dnsBufPool.Put(bp)
			return
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() { <-slots }()
			defer dnsBufPool.Put(bp)
			defer func() { <-dnsWorkers }()
			resp := ts.answerDNS(ctx, uid, pol, d, (*bp)[:n])
			if d.DnsMode == DnsOverProxy {
				resp = fitUDPResponse((*bp)[:n], resp)
			}
			if len(resp) > 0 && ts.router.decisionCurrent(uid, d) {
				_, _ = c.Write(resp)
			}
		}()
	}
}
func (ts *TunStack) serveProxyDNSTCP(ctx context.Context, c net.Conn, uid, pol int, d RouteDecision, ip string) {
	id, ok := ts.router.TrackConnIfCurrent(ts.stackID, uid, d, pol, "DNS", ip, c)
	if !ok {
		return
	}
	defer ts.router.UntrackConn(id)
	for {
		_ = c.SetDeadline(time.Now().Add(2 * dnsTimeout))
		var size uint16
		if binary.Read(c, binary.BigEndian, &size) != nil || size < 12 {
			return
		}
		b := make([]byte, size)
		if _, err := io.ReadFull(c, b); err != nil || !ts.router.decisionCurrent(uid, d) {
			return
		}
		if !acquireDNS(ctx) {
			return
		}
		resp := ts.answerDNS(ctx, uid, pol, d, b)
		<-dnsWorkers
		if len(resp) == 0 || !ts.router.decisionCurrent(uid, d) {
			return
		}
		frame := make([]byte, 2+len(resp))
		binary.BigEndian.PutUint16(frame, uint16(len(resp)))
		copy(frame[2:], resp)
		if n, err := c.Write(frame); err != nil || n != len(frame) {
			return
		}
	}
}

func (ts *TunStack) answerDNS(ctx context.Context, uid, policy int, d RouteDecision, query []byte) (replyOut []byte) {
	path := "unresolved"
	if d.trace != nil {
		defer func() { d.trace.dns(query, replyOut, path) }()
	}
	r := ts.router
	if len(query) < 12 || query[2]&0x80 != 0 || !r.decisionCurrent(uid, d) {
		return nil
	}
	target := net.JoinHostPort(d.DnsServer, "53")
	out, ok := ts.resolveOutboundForFlow("DNS", uid, policy, d, target)
	if !ok {
		return nil
	}
	if d.Kind == KindWifi {
		r.dnsWifiCount.Add(1)
	} else if d.Kind == KindCellular {
		r.dnsCellCount.Add(1)
	}
	d.fallbackDemand.touch()
	r.AddBytesForUID(uid, d.Kind, int64(len(query)))
	if typ, ok := extractDnsFirstQType(query); ok && ((d.ProxyIPv4Only && typ == dnsTypeAAAA) || (d.DnsMode == DnsPhysicalDirect && shouldSuppressDirectDnsQType(d.PhysNet, typ))) {
		if reply, ok := buildEmptyDnsNoError(query); ok {
			r.AddBytesForUID(uid, d.Kind, int64(len(reply)))
			path = "suppressed"
			return reply
		}
	}
	phys := newAndroidPhysicalDialer(d.Kind, d.PhysNet)
	var resp []byte
	reason := d.Reason
	if d.DnsMode == DnsOverProxy {
		path = "proxy_exchange_or_join"
		var hit bool
		resp, hit = ts.dnsCache.exchange(ctx, r, &ts.dnsFlights, uid, policy, d, query, func(work context.Context, query []byte) []byte {
			dial, id, ok := r.beginStackDial(ts.stackID, work, uid, policy, d, "DNS", target)
			if !ok {
				return nil
			}
			watch := r.watch(work, uid, d, phys, out, ts.physProvider)
			defer watch.close()
			answer, err := exchangeDnsOverProxyTCPTracked(d.trace.ctx(dial), r, ts.stackID, uid, policy, d, out, phys, d.DnsServer, query, nil)
			r.EndFlowDial(id)
			if work.Err() != nil || !r.decisionCurrent(uid, d) || errors.Is(err, ErrDnsFlowStale) {
				return nil
			}
			if err != nil {
				if d.NodeID != "" && isProxyTransportError(err) {
					watch.fail("dns_transport", false)
				}
				r.RecordEvent("DNS", uid, policy, target, "ERR", "proxy_dns_exchange_failed")
				return nil
			}
			if d.ProxyIPv4Only {
				answer = filterProxyAnswer(answer)
			}
			if !matchesDNS(query, answer) || (plainAddressQuery(query) && !echoedAddressQuestion(query, answer)) {
				return nil
			}
			// DNS reachability cannot prove the data path is healthy. Even a
			// successful answer must not cancel a pending transport confirmation.
			watch.sentBytes()
			return answer
		})
		if len(resp) == 0 {
			return nil
		}
		if hit {
			path = "cache"
			reason += "_dns_cache"
		} else {
			reason += "_dns_tcp"
		}
	} else {
		dial, id, ok := r.beginStackDial(ts.stackID, ctx, uid, policy, d, "DNS", target)
		if !ok {
			return nil
		}
		ip := net.ParseIP(d.DnsServer)
		if ip == nil || d.DnsMode != DnsPhysicalDirect {
			r.EndFlowDial(id)
			return nil
		}
		path = "physical"
		conn, err := out.DialUDP(d.trace.ctx(dial), phys, TargetAddr{IP: ip, Port: 53, IsV6: ip.To4() == nil})
		r.EndFlowDial(id)
		if err != nil {
			r.RecordEvent("DNS", uid, policy, target, "ERR", "direct_dns_dial_failed")
			return nil
		}
		defer conn.Close()
		cid, ok := r.TrackConnIfCurrent(ts.stackID, uid, d, policy, "DNS", target, conn)
		if !ok {
			return nil
		}
		defer r.UntrackConn(cid)
		_ = conn.SetDeadline(time.Now().Add(dnsTimeout))
		if !r.decisionCurrent(uid, d) {
			return nil
		}
		if _, err := conn.Write(query); err != nil {
			return nil
		}
		resp = make([]byte, 4097)
		n, err := conn.Read(resp)
		if err != nil || n > 4096 || !matchesDNS(query, resp[:n]) {
			return nil
		}
		resp = resp[:n]
	}
	if !r.decisionCurrent(uid, d) {
		return nil
	}
	d.fallbackDemand.touch()
	r.AddBytesForUID(uid, d.Kind, int64(len(resp)))
	r.RecordEvent("DNS", uid, policy, target, d.exitLabel(), reason)
	return resp
}

func matchesDNS(query, answer []byte) bool {
	return len(answer) >= 12 && answer[2]&0x80 != 0 && answer[0] == query[0] && answer[1] == query[1]
}
