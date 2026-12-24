package main

import (
	"context"
	"sync"
)

// Only this batch owns unbound nodes. Never insert them in the routing table.
type catalogProbe struct {
	Epoch    int64             `json:"probeEpoch"`
	Nodes    []ProxyNodeConfig `json:"proxyNodes"`
	URL      string            `json:"probeUrl"`
	Wifi     bool              `json:"wifi"`
	Cellular bool              `json:"cellular"`
}
type scopedProbeURL struct{}

func (r *Router) setProbeEpochLocked(epoch int64) {
	if epoch != r.probeEpoch || epoch == 0 {
		if r.probeCancel != nil {
			r.probeCancel()
			r.probeCancel = nil
		}
		r.probeEpoch = epoch
	}
}

func boundPaths(rules map[int]AppPolicyRule) map[PathHealthKey]bool {
	paths := make(map[PathHealthKey]bool)
	for _, rule := range rules {
		for kind, ref := range map[NetKind]OutboundRef{KindWifi: rule.WifiOutbound, KindCellular: rule.CellularOutbound} {
			if ref.Type == OutboundTypeProxy {
				for _, id := range ref.NodeIDs {
					paths[PathHealthKey{Kind: kind, NodeID: id}] = true
				}
			}
		}
	}
	return paths
}

func (m *PathHealthMonitor) pruneBindings(paths map[PathHealthKey]bool, active map[string]bool, prev, next map[string]ProxyNodeConfig, sameEpoch bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for k, e := range m.entries {
		old, had := prev[k.NodeID]
		// Preserve measurements for other group candidates across a re-ranking, never their timers.
		if sameEpoch && !had && !active[k.NodeID] && e.recoverCancel == nil {
			continue
		}
		if !active[k.NodeID] || !paths[k] || !had || old != next[k.NodeID] || e.catalogOnly {
			if e.confirmCancel != nil {
				e.confirmCancel()
			}
			if e.recoverCancel != nil {
				e.recoverCancel()
			}
			delete(m.entries, k)
		}
	}
}

// Synchronous on the Android IO dispatcher: re-rank only after the last response.
func (r *Router) probeCatalog(req catalogProbe, factory func(NetKind, PhysicalNet) PhysicalDialer) {
	r.mu.Lock()
	if req.Epoch == 0 || req.Epoch != r.probeEpoch {
		r.mu.Unlock()
		return
	}
	if r.probeCancel != nil {
		r.probeCancel()
	}
	ctx, cancel := context.WithCancel(context.WithValue(context.Background(), scopedProbeURL{}, req.URL))
	r.probeCancel = cancel
	ns, obs, configs := r.nets, r.outbounds, r.nodeConfigs
	paths := boundPaths(r.rules)
	r.mu.Unlock()
	defer cancel()
	provider := func(k NetKind) (PhysicalDialer, bool) {
		p, ok := r.PhysicalNetForKind(k)
		if !ok {
			return nil, false
		}
		return factory(k, p), true
	}
	sem := make(chan struct{}, maxProxyProbeConcurrency)
	var wg sync.WaitGroup
	defer wg.Wait()
	for _, cfg := range req.Nodes {
		if cfg.ID == "" || cfg.Host == "" || cfg.Port <= 0 || cfg.Port > 65535 {
			continue
		}
		for _, kind := range []NetKind{KindWifi, KindCellular} {
			pn := ns.Wifi
			if kind == KindCellular {
				pn = ns.Cellular
			}
			if pn.Handle == 0 {
				continue
			}
			bound := paths[PathHealthKey{Kind: kind, NodeID: cfg.ID}]
			if req.Wifi || req.Cellular {
				if (kind == KindWifi && !req.Wifi) || (kind == KindCellular && !req.Cellular) {
					continue
				}
			} else if !bound && (isInfoPlaceholderNode(cfg) || (kind == KindCellular && ns.Wifi.Handle != 0)) {
				continue
			}
			select {
			case <-ctx.Done():
				return
			case sem <- struct{}{}:
			}
			wg.Add(1)
			go func(c ProxyNodeConfig, k NetKind, p PhysicalNet, b bool) {
				defer wg.Done()
				r.activeProbes.Add(1)
				defer r.activeProbes.Add(-1)
				defer func() { <-sem }()
				if ctx.Err() != nil {
					return
				}
				ob := obs["node:"+c.ID]
				if b {
					if ob == nil || configs[c.ID] != c {
						return
					}
				} else {
					ob = buildOutboundFromConfig(c)
					if ob == nil {
						return
					}
					defer ob.Close()
				}
				r.health.probeContext(ctx, k, c.ID, factory(k, p), ob, provider, b, !req.Wifi && !req.Cellular)
			}(cfg, kind, pn, bound)
		}
	}
}
