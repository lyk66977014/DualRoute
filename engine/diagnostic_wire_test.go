package main

import "testing"

func TestDiagProtocols(t *testing.T) {
	var w wireStats
	p := make([]byte, 64)
	p[0] = 0x45
	p[9] = 1
	p[20] = 8
	w.observe(p)
	p[0] = 0x60
	p[6] = 0
	p[40] = 58
	p[48] = 128
	w.observe(p)
	p[6] = 44
	p[40] = 17
	p[51] = 53
	w.observe(p)
	p[6] = 50
	w.observe(p)
	p[6] = 6
	p[42] = 1
	p[43] = 187
	p[53] = 2
	w.observe(p)
	r := w.report(true)
	if r.ICMPTypes[8] != 1 || r.ICMPTypes[128] != 1 || r.Protocols[50] != 1 || r.Fragments != 1 || r.Port53 != 1 || r.TCP443 != 1 || r.SYN != 1 || r.Unparsed != 0 {
		t.Fatal(r)
	}
	for i := 0; i <= len(p); i++ {
		for _, id := range []byte{0, 6, 17, 43, 44, 51, 58, 60} {
			p[6] = id
			w.observe(p[:i])
		}
	}
}
