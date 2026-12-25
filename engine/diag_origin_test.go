package main

import (
	"context"
	"net"
	"strings"
	"testing"
)

func TestDiagOrigins(t *testing.T) {
	sessionTest(t)
	m := activeDiag()
	cfg := diagServer{"private.example", 443, "node-private"}
	ip := net.ParseIP("192.0.2.7")
	for _, s := range []string{"health_confirm", "node_probe", "health_recovery", "exit_probe"} {
		ctx := diagStreamRoot(diagPurpose(context.Background(), s, nil))
		ctx = diagServerCtx(ctx, cfg, "PRIVATE.EXAMPLE.", 443, ip)
		diagBind(ctx, KindWifi, 1, "bound", "tcp4", "192.0.2.7:443")
		r := reportTest(t)
		e := r.Events[len(r.Events)-1]
		if e.Source != s || e.Target != "node_match" || e.UID != 0 || e.Slot != m.token(cfg.node) || e.Flag != "" {
			t.Fatal(e)
		}
	}
	ctx := diagServerCtx(context.Background(), cfg, "wrong.example", 443, ip)
	diagBind(ctx, KindWifi, 1, "bound", "tcp4", "192.0.2.7:443")
	diagBind(context.Background(), KindWifi, 1, "bound", "udp4")
	diagIngress(1000, 17, "192.0.2.7", 53, true)
	r := reportTest(t)
	if r.Events[4].Flag != "server_difference" || r.Events[5].Source != "unknown" || r.Events[6].UID != 1000 || r.Events[6].Phase != "ingress" {
		t.Fatal("bad classification")
	}
	for _, raw := range []string{"private.example", "192.0.2.7", "node-private"} {
		if strings.Contains(diagCommand(4), raw) {
			t.Fatal("raw value")
		}
	}
}
func TestDiagBoundOriginIsolation(t *testing.T) {
	sessionTest(t)
	m := activeDiag()
	f := &diagFlow{m: m, base: diagEvent{UID: 1000, Flow: 1, Network: KindWifi, Handle: 4, Node: m.token("a")}}
	c := diagServerCtx(f.ctx(context.Background()), diagServer{"192.0.2.1", 443, "b"}, "192.0.2.1", 443, net.ParseIP("192.0.2.1"))
	diagBind(c, KindWifi, 4, "bound", "tcp4", "192.0.2.1:443")
	e := reportTest(t).Events[0]
	if e.Source != "app" || e.UID != 1000 || e.Flag != "node_mismatch" {
		t.Fatal(e)
	}
}
