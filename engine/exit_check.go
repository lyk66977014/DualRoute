package main

import (
	"context"
	"time"
)

// Observations never feed the health state machine or the group ranking.
type exitCheck struct {
	handle, gen, epoch uint64
	cancel             context.CancelFunc
	state              string
	at                 int64
	result             proxyExitInfo
}

var exitSlots = make(chan struct{}, 3)

// Router lock precedes health lock, as in network updates.
func (r *Router) syncExits() {
	r.mu.Lock()
	defer r.mu.Unlock()
	wanted := map[PathHealthKey]PhysicalNet{}
	if r.running.Load() && r.proxyFeatureEnabled && r.recheckFactory != nil {
		for _, rule := range r.rules {
			// Inspect only the primary slot or the authorized replacement.
			kind, p, ref := KindWifi, r.nets.Wifi, rule.WifiOutbound
			switch rule.Policy {
			case PolicyCellularOnly, PolicyCellularFirst:
				kind, p, ref = KindCellular, r.nets.Cellular, rule.CellularOutbound
			case PolicyWifiOnly, PolicyWifiFirst:
			default:
				continue
			}
			slot := r.evalSlot(kind, p, ref, false, true, true, r.proxyDns, r.outbounds, r.outboundGens, "", "")
			if !slot.ok && (rule.Policy == PolicyWifiFirst || rule.Policy == PolicyCellularFirst) {
				if slot.physUp && (!slot.proxyFailed || !rule.AllowProxyFallback() || r.waiting(kind, ref, r.outbounds)) {
					continue
				}
				if kind == KindWifi {
					kind, p, ref = KindCellular, r.nets.Cellular, rule.CellularOutbound
				} else {
					kind, p, ref = KindWifi, r.nets.Wifi, rule.WifiOutbound
				}
				slot = r.evalSlot(kind, p, ref, false, true, true, r.proxyDns, r.outbounds, r.outboundGens, "", "")
			}
			if slot.ok && slot.decision.NodeID != "" {
				wanted[PathHealthKey{Kind: kind, NodeID: slot.decision.NodeID}] = proxyTransport(p, r.proxyIPv4Only)
			}
		}
	}
	for k, c := range r.exitChecks {
		if p, ok := wanted[k]; !ok || p.Handle != c.handle || r.outboundGens["node:"+k.NodeID] != c.gen || uint64(r.probeEpoch) != c.epoch {
			c.cancel()
			delete(r.exitChecks, k)
		}
	}
	for k, p := range wanted {
		if r.exitChecks[k] != nil {
			continue
		}
		if r.exitChecks == nil {
			r.exitChecks = make(map[PathHealthKey]*exitCheck)
		}
		ctx, cancel := context.WithCancel(context.Background())
		key := "node:" + k.NodeID
		c := &exitCheck{handle: p.Handle, gen: r.outboundGens[key], epoch: uint64(r.probeEpoch), state: "checking", cancel: cancel}
		r.exitChecks[k] = c
		go r.checkExit(ctx, k, c, r.recheckFactory(k.Kind, p), r.outbounds[key], r.proxyIPv4Only)
	}
}

func (r *Router) checkExit(ctx context.Context, k PathHealthKey, c *exitCheck, p PhysicalDialer, ob Outbound, v4 bool) {
	defer c.cancel()
	for attempt := 0; attempt < 2; attempt++ {
		if attempt > 0 {
			select {
			case <-ctx.Done():
				return
			case <-time.After(30 * time.Second):
			}
		}
		select {
		case <-ctx.Done():
			return
		case exitSlots <- struct{}{}:
		}
		if ctx.Err() != nil {
			<-exitSlots
			return
		}
		ex := func() proxyExitInfo {
			if x, ok := ob.(interface{ temporaryExitOutbound() Outbound }); ok {
				tmp := x.temporaryExitOutbound()
				defer tmp.Close()
				return probeProxyExit(ctx, p, tmp, v4)
			}
			return probeProxyExit(ctx, p, ob, v4)
		}()
		<-exitSlots
		r.mu.Lock()
		if r.exitChecks[k] != c || ctx.Err() != nil {
			r.mu.Unlock()
			return
		}
		c.at = time.Now().UnixMilli()
		if ex.hasV4 || ex.hasV6 {
			c.state = "ok"
			c.result = ex
			r.mu.Unlock()
			return
		}
		c.state = "retry"
		if attempt == 1 {
			c.state = "failed"
		}
		r.mu.Unlock()
	}
}
func (r *Router) mergeExitsLocked(live map[string]ProxyHealthSnapshot) {
	for k, c := range r.exitChecks {
		key := k.PathKey()
		s := live[key]
		s.PathKey = key
		s.Kind = string(k.Kind)
		s.NodeID = k.NodeID
		s.ExitState = c.state
		s.ExitAt = c.at
		s.ExitChecked = c.state == "ok"
		s.ExitIPv4 = c.result.exitIPv4
		s.ExitIPv6 = c.result.exitIPv6
		s.ExitLoc = c.result.exitLoc
		s.HasV4 = c.result.hasV4
		s.HasV6 = c.result.hasV6
		live[key] = s
	}
}
