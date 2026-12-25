package main

import "github.com/miekg/dns"

// Remove IPv6 address hints without discarding IPv4 hints or HTTP/3 ALPN.
// A record that requires ipv6hint cannot be used after removing it.
func filterProxyAnswer(wire []byte) []byte {
	var m dns.Msg
	if m.Unpack(wire) != nil {
		return nil
	}
	changed := false
	clean := func(records []dns.RR) []dns.RR {
		out := records[:0]
		for _, rr := range records {
			var sb *dns.SVCB
			switch v := rr.(type) {
			case *dns.AAAA:
				changed = true
				continue
			case *dns.HTTPS:
				sb = &v.SVCB
			case *dns.SVCB:
				sb = v
			}
			if sb != nil {
				skip := false
				keep := sb.Value[:0]
				for _, kv := range sb.Value {
					if kv.Key() == dns.SVCB_IPV6HINT {
						changed = true
						continue
					}
					if mandatory, ok := kv.(*dns.SVCBMandatory); ok {
						for _, key := range mandatory.Code {
							if key == dns.SVCB_IPV6HINT {
								skip = true
							}
						}
					}
					keep = append(keep, kv)
				}
				if skip {
					changed = true
					continue
				}
				sb.Value = keep
			}
			out = append(out, rr)
		}
		return out
	}
	m.Answer = clean(m.Answer)
	m.Ns = clean(m.Ns)
	m.Extra = clean(m.Extra)
	if !changed {
		return wire
	}
	m.AuthenticatedData = false
	m.Compress = true
	out, err := m.Pack()
	if err != nil || len(out) > 65535 {
		return nil
	}
	return out
}
