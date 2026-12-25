package main

import "github.com/miekg/dns"

// Keep the shared TCP/cache answer intact. Only the UDP client needs TC.
func fitUDPResponse(query, answer []byte) []byte {
	if len(answer) <= 512 {
		return answer
	}
	var q dns.Msg
	if q.Unpack(query) != nil || len(q.Question) != 1 {
		return nil
	}
	limit := uint16(512)
	opt := q.IsEdns0()
	if opt != nil {
		limit = max(limit, min(opt.UDPSize(), 1232))
	}
	if len(answer) <= int(limit) {
		return answer
	}
	var a dns.Msg
	if a.Unpack(answer) != nil {
		return nil
	}
	tc := dns.Msg{MsgHdr: a.MsgHdr, Question: q.Question}
	tc.Truncated = true
	tc.AuthenticatedData = false
	if opt != nil {
		tc.SetEdns0(limit, opt.Do())
	}
	packet, err := tc.Pack()
	if err != nil || len(packet) > int(limit) {
		return nil
	}
	return packet
}
