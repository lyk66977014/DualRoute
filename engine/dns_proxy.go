package main

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"time"
)

const proxyDnsMaxTTL uint32 = 30

// ErrDnsFlowStale is returned when a proxy DNS connection is rejected or closed because the
// UID's rule generation changed before the first DNS frame was written or before completion.
var ErrDnsFlowStale = errors.New("proxy dns flow stale: uid rule generation changed")

// exchangeDnsOverProxyTCP forwards a single DNS query via RFC 1035 TCP framing
// through the selected proxy outbound so queries never leak to domestic Wi-Fi DNS.
// Works uniformly for SOCKS5 (with or without UDP) and HTTP CONNECT.
func exchangeDnsOverProxyTCP(
	ctx context.Context,
	ob Outbound,
	phys PhysicalDialer,
	dnsServerIP string,
	query []byte,
) ([]byte, error) {
	return exchangeDnsOverProxyTCPTracked(ctx, nil, 0, 0, 0, RouteDecision{}, ob, phys, dnsServerIP, query, nil)
}

// exchangeDnsOverProxyTCPTracked runs RFC 1035 TCP DNS forwarding with the exact same per-UID
// RuleGen connection tracking used by TCP/UDP flows: the upstream socket is registered via
// Router.TrackConnIfCurrent BEFORE writing the first DNS frame so any concurrent rule update
// synchronously closes the socket before returning and guarantees zero writes from stale RuleGens.
func exchangeDnsOverProxyTCPTracked(
	ctx context.Context,
	r *Router,
	stackID uint64,
	uid, policy int,
	dec RouteDecision,
	ob Outbound,
	phys PhysicalDialer,
	dnsServerIP string,
	query []byte,
	beforeFirstWrite func(),
) ([]byte, error) {
	ip := net.ParseIP(dnsServerIP)
	if ip == nil {
		return nil, fmt.Errorf("invalid proxy dns server IP: %s", dnsServerIP)
	}
	isV6 := ip.To4() == nil
	dnsTarget := net.JoinHostPort(dnsServerIP, "53")
	dctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()

	conn, err := ob.DialTCP(dctx, phys, TargetAddr{IP: ip, Port: 53, IsV6: isV6})
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	if err := dctx.Err(); err != nil {
		if r != nil && !r.decisionCurrent(uid, dec) {
			return nil, ErrDnsFlowStale
		}
		return nil, err
	}
	stop := context.AfterFunc(dctx, func() { _ = conn.Close() })
	defer stop()

	// Synchronously register conn under r.connMu against (uid, dec.RuleGen) BEFORE writing the
	// first DNS frame. If DialTCP raced and returned late after a rule switch, TrackConnIfCurrent
	// closes conn immediately and refuses tracking. If a rule switch lands after registration,
	// UpdatePoliciesJSON / ResetByUID / CloseConnsForStack synchronously closes conn before returning.
	if r != nil {
		connID, tracked := r.TrackConnIfCurrent(stackID, uid, dec, policy, "DNS", dnsTarget, conn)
		if !tracked {
			return nil, ErrDnsFlowStale
		}
		defer r.UntrackConn(connID)
	} else if err := dctx.Err(); err != nil {
		return nil, err
	}

	if beforeFirstWrite != nil {
		beforeFirstWrite()
	}

	if r != nil && !r.decisionCurrent(uid, dec) {
		r.block(uid, dec, "uid_rule_gen_stale_pre_write")
		r.RecordEvent("DNS", uid, policy, dnsTarget, "DENY", "uid_rule_gen_stale_pre_write")
		return nil, ErrDnsFlowStale
	}

	if dl, ok := dctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	}

	frame := make([]byte, 2+len(query))
	binary.BigEndian.PutUint16(frame[:2], uint16(len(query)))
	copy(frame[2:], query)
	written, werr := conn.Write(frame)
	if r != nil {
		r.transfer(uid, dec, max(0, written-2), false)
	}
	if werr == nil && written != len(frame) {
		werr = io.ErrShortWrite
	}
	if err := werr; err != nil {
		if r != nil && !r.decisionCurrent(uid, dec) {
			return nil, ErrDnsFlowStale
		}
		return nil, wrapProxyTransportError(fmt.Errorf("dns-over-proxy write: %w", err))
	}

	var lenBuf [2]byte
	if _, err := io.ReadFull(conn, lenBuf[:]); err != nil {
		if r != nil && !r.decisionCurrent(uid, dec) {
			return nil, ErrDnsFlowStale
		}
		return nil, wrapProxyTransportError(fmt.Errorf("dns-over-proxy length read: %w", err))
	}
	respLen := int(binary.BigEndian.Uint16(lenBuf[:]))
	if respLen <= 0 || respLen > 65535 {
		return nil, fmt.Errorf("dns-over-proxy invalid response length: %d", respLen)
	}
	resp := make([]byte, respLen)
	if _, err := io.ReadFull(conn, resp); err != nil {
		if r != nil && !r.decisionCurrent(uid, dec) {
			return nil, ErrDnsFlowStale
		}
		return nil, wrapProxyTransportError(fmt.Errorf("dns-over-proxy body read: %w", err))
	}
	if r != nil && !r.decisionCurrent(uid, dec) {
		return nil, ErrDnsFlowStale
	}

	return clampDnsResponseTTL(resp, proxyDnsMaxTTL), nil
}

// skipDnsName advances offset past an RFC 1035 domain name (handling compression pointers).
func skipDnsName(wire []byte, off int) (int, bool) {
	for i := 0; i < 128; i++ {
		if off >= len(wire) {
			return off, false
		}
		l := int(wire[off])
		if l == 0 {
			return off + 1, true
		}
		if (l & 0xC0) == 0xC0 {
			if off+1 >= len(wire) {
				return off, false
			}
			return off + 2, true
		}
		if (l & 0xC0) != 0 {
			return off, false
		}
		off += 1 + l
	}
	return off, false
}

// clampDnsResponseTTL safely caps TTL fields of Answer/Authority/Additional RRs (excluding OPT=41)
// so apps re-resolve promptly when switching between Wi-Fi+Proxy and Cellular Direct.
func clampDnsResponseTTL(wire []byte, maxTTL uint32) []byte {
	if len(wire) < 12 {
		return wire
	}
	qdCount := int(binary.BigEndian.Uint16(wire[4:6]))
	anCount := int(binary.BigEndian.Uint16(wire[6:8]))
	nsCount := int(binary.BigEndian.Uint16(wire[8:10]))
	arCount := int(binary.BigEndian.Uint16(wire[10:12]))

	out := make([]byte, len(wire))
	copy(out, wire)

	off := 12
	for i := 0; i < qdCount; i++ {
		next, ok := skipDnsName(out, off)
		if !ok || next+4 > len(out) {
			return wire
		}
		off = next + 4 // QTYPE + QCLASS
	}

	totalRR := anCount + nsCount + arCount
	for i := 0; i < totalRR; i++ {
		next, ok := skipDnsName(out, off)
		if !ok || next+10 > len(out) {
			return out
		}
		rrType := binary.BigEndian.Uint16(out[next : next+2])
		ttlOff := next + 4
		rdLen := int(binary.BigEndian.Uint16(out[next+8 : next+10]))
		if rrType != 41 { // skip EDNS OPT pseudo-RR
			ttl := binary.BigEndian.Uint32(out[ttlOff : ttlOff+4])
			if ttl > maxTTL {
				binary.BigEndian.PutUint32(out[ttlOff:ttlOff+4], maxTTL)
			}
		}
		if next+10+rdLen > len(out) {
			return out
		}
		off = next + 10 + rdLen
	}
	return out
}

const (
	dnsTypeA    uint16 = 1
	dnsTypeAAAA uint16 = 28
)

// extractDnsFirstQType returns the QTYPE of the first question in an RFC 1035 DNS message.
func extractDnsFirstQType(wire []byte) (uint16, bool) {
	if len(wire) < 12 {
		return 0, false
	}
	qdCount := binary.BigEndian.Uint16(wire[4:6])
	if qdCount == 0 {
		return 0, false
	}
	next, ok := skipDnsName(wire, 12)
	if !ok || next+4 > len(wire) {
		return 0, false
	}
	return binary.BigEndian.Uint16(wire[next : next+2]), true
}

// buildEmptyDnsNoError synthesizes a valid RFC 1035 empty NOERROR reply echoing question #0.
// Used to suppress AAAA on IPv4-only direct links (or A on IPv6-only links without 464XLAT)
// so apps immediately connect via the supported IP family without Happy Eyeballs stalls.
func buildEmptyDnsNoError(query []byte) ([]byte, bool) {
	if len(query) < 12 {
		return nil, false
	}
	qdCount := binary.BigEndian.Uint16(query[4:6])
	if qdCount == 0 {
		return nil, false
	}
	endQ, ok := skipDnsName(query, 12)
	if !ok || endQ+4 > len(query) {
		return nil, false
	}
	qEnd := endQ + 4
	resp := make([]byte, qEnd)
	copy(resp[:2], query[:2]) // Transaction ID
	// QR=1, preserve OPCODE & RD, set RA=1, RCODE=0 (NOERROR)
	resp[2] = (query[2] & 0x79) | 0x80
	resp[3] = 0x80
	binary.BigEndian.PutUint16(resp[4:6], 1) // QDCOUNT = 1
	// ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
	copy(resp[12:qEnd], query[12:qEnd])
	return resp, true
}

// shouldSuppressDirectDnsQType returns true when a direct physical link is single-stack
// and the queried record family cannot be dialed over that physical link.
func shouldSuppressDirectDnsQType(phys PhysicalNet, qtype uint16) bool {
	if qtype == dnsTypeAAAA && phys.HasV4 && !phys.HasV6 {
		return true
	}
	if qtype == dnsTypeA && phys.HasV6 && !phys.HasV4 {
		return true
	}
	return false
}
