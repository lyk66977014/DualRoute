package main

import (
	"encoding/binary"
	"sync/atomic"
)

// Per IP version and direction. Never store packet bytes or assume a UID for ICMP.
type wireStats struct {
	proto, icmp                                             [256]atomic.Uint64
	fragments, opaque, dns, dot, https, quic, syn, rst, fin atomic.Uint64
}
type wireReport struct {
	Protocols, ICMPTypes                                                map[int]uint64
	Fragments, Unparsed, Port53, Port853, TCP443, UDP443, SYN, RST, FIN uint64
}

func (w *wireStats) report(full bool) wireReport {
	r := wireReport{make(map[int]uint64), make(map[int]uint64), w.fragments.Load(), w.opaque.Load(), w.dns.Load(), w.dot.Load(), w.https.Load(), w.quic.Load(), w.syn.Load(), w.rst.Load(), w.fin.Load()}
	for i := 0; i < 256; i++ {
		if n := w.proto[i].Load(); n != 0 {
			r.Protocols[i] = n
		}
		if full {
			if n := w.icmp[i].Load(); n != 0 {
				r.ICMPTypes[i] = n
			}
		}
	}
	return r
}
func (w *wireStats) observe(p []byte) {
	if !w.parse(p) {
		w.opaque.Add(1)
	}
}
func (w *wireStats) parse(p []byte) bool {
	if len(p) == 0 {
		return false
	}
	var proto byte
	var off int
	switch p[0] >> 4 {
	case 4:
		if len(p) < 20 {
			return false
		}
		off = int(p[0]&15) * 4
		if off < 20 || off > len(p) {
			return false
		}
		proto = p[9]
		frag := binary.BigEndian.Uint16(p[6:])
		if frag&0x3fff != 0 {
			w.fragments.Add(1)
			if frag&0x1fff != 0 {
				w.proto[proto].Add(1)
				return true
			}
		}
	case 6:
		if len(p) < 40 {
			return false
		}
		off = 40
		proto = p[6]
		for n := 0; proto == 0 || proto == 43 || proto == 44 || proto == 60 || proto == 51; n++ {
			if n >= 16 || off+8 > len(p) {
				return false
			}
			size := (int(p[off+1]) + 1) * 8
			if proto == 51 {
				size = (int(p[off+1]) + 2) * 4
			}
			if proto == 44 {
				size = 8
				w.fragments.Add(1)
				if binary.BigEndian.Uint16(p[off+2:])&0xfff8 != 0 {
					w.proto[p[off]].Add(1)
					return true
				}
			}
			proto = p[off]
			off += size
			if off > len(p) {
				return false
			}
		}
	default:
		return false
	}
	w.proto[proto].Add(1)
	b := p[off:]
	switch proto {
	case 1, 58:
		if len(b) < 4 {
			return false
		}
		w.icmp[b[0]].Add(1)
	case 6, 17:
		if len(b) < 8 {
			return false
		}
		if proto == 6 {
			if len(b) < 20 {
				return false
			}
			if b[13]&2 != 0 {
				w.syn.Add(1)
			}
			if b[13]&4 != 0 {
				w.rst.Add(1)
			}
			if b[13]&1 != 0 {
				w.fin.Add(1)
			}
		}
		a, z := binary.BigEndian.Uint16(b), binary.BigEndian.Uint16(b[2:])
		if a == 53 || z == 53 {
			w.dns.Add(1)
		}
		if a == 853 || z == 853 {
			w.dot.Add(1)
		}
		if a == 443 || z == 443 {
			if proto == 17 {
				w.quic.Add(1)
			} else {
				w.https.Add(1)
			}
		}
	}
	return true
}
