package main

import (
	"context"
	"net"
	"strconv"
	"strings"
)

// Only session-local tokens and fixed labels may leave these helpers.
type diagMetaKey struct{}
type diagMeta struct {
	purpose, target, slot, endpoint string
}
type diagServer struct {
	host string
	port int
	node string
}

func meta(c context.Context) diagMeta { v, _ := c.Value(diagMetaKey{}).(diagMeta); return v }
func withMeta(c context.Context, v diagMeta) context.Context {
	return context.WithValue(c, diagMetaKey{}, v)
}
func diagPurpose(c context.Context, s string, ob Outbound) context.Context {
	m := activeDiag()
	if m == nil {
		return c
	}
	v := meta(c)
	v.purpose = s
	if ob != nil {
		v.slot = m.token(strings.TrimPrefix(ob.ID(), "node:"))
	}
	return withMeta(c, v)
}
func diagServerCtx(c context.Context, cfg diagServer, host string, port int, ip net.IP) context.Context {
	m := activeDiag()
	if m == nil {
		return c
	}
	v := meta(c)
	v.target = "xray_unverified"
	if cfg.node != "" {
		v.slot = m.token(cfg.node)
		same := strings.EqualFold(strings.TrimSuffix(host, "."), strings.TrimSuffix(cfg.host, ".")) || ip.Equal(net.ParseIP(cfg.host)) && ip != nil
		if same && port == cfg.port {
			v.target = "node_match"
		} else if net.ParseIP(cfg.host) != nil || net.ParseIP(host) == nil {
			v.target = "node_difference"
		}
	}
	v.endpoint = net.JoinHostPort(ip.String(), strconv.Itoa(port))
	return withMeta(c, v)
}
func diagResolver(c context.Context) context.Context {
	if activeDiag() == nil {
		return c
	}
	v := meta(c)
	v.target = "bootstrap_dns"
	v.endpoint = ""
	return withMeta(c, v)
}
func annotateBind(e *diagEvent, c context.Context, m *diagSession, address string) {
	v := meta(c)
	e.Source = v.purpose
	e.Target = v.target
	e.Slot = v.slot
	if e.Source == "" {
		switch {
		case e.UID > 0:
			e.Source = "app"
		case v.slot != "":
			e.Source = "node_no_uid"
		default:
			e.Source = "unknown"
		}
	}
	if e.Node != "" && e.Slot != "" && e.Node != e.Slot {
		e.Flag = "node_mismatch"
	}
	if e.Target == "node_difference" {
		e.Flag = "server_difference"
	}
	if v.endpoint != "" {
		if strings.HasPrefix(e.Reason, "tcp") && address != v.endpoint {
			e.Flag = "dial_target_difference"
		} else {
			address = v.endpoint
		}
	}
	if host, port, err := net.SplitHostPort(address); err == nil {
		e.Endpoint = m.token(address)
		if e.Target == "" {
			switch {
			case e.Resolver != "" && e.Resolver == m.token(host) && port == "53":
				e.Target = "resolver_match"
			case e.Peer != "" && e.Peer == m.token(host) && strconv.Itoa(e.Port) == port:
				e.Target = "peer_match"
			default:
				e.Target = "unverified"
			}
		}
	}
}
func diagIngress(uid, proto int, ip string, port int, retry bool) {
	m := activeDiag()
	if m == nil {
		return
	}
	e := diagEvent{UID: uid, Phase: "ingress", Port: port, Peer: m.token(ip), Family: 4, Proto: "UDP"}
	if proto == 6 {
		e.Proto = "TCP"
	}
	if strings.Contains(ip, ":") {
		e.Family = 6
	}
	if retry {
		e.Reason = "retry"
	}
	m.push(e)
}
func diagExit(c context.Context, p PhysicalDialer, ob Outbound, ip string, ipv6 bool) {
	m := activeDiag()
	if m == nil || p == nil || ob == nil {
		return
	}
	e := diagEvent{Phase: "exit_check", Network: p.NetKind(), Handle: p.NetHandle(), Node: m.token(strings.TrimPrefix(ob.ID(), "node:")), Source: "exit_probe", Family: 4, Reason: "no_reply"}
	if ipv6 {
		e.Family = 6
	}
	if addr := net.ParseIP(ip); addr != nil {
		e.Endpoint = m.token(addr.String())
		e.Reason = "verified_https"
		if (addr.To4() == nil) != ipv6 {
			e.Flag = "exit_family"
		}
	}
	m.push(e)
}
