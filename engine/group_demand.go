package main

import (
	"context"
	"sync/atomic"
	"time"
)

// Membership is immutable for the snapshot. The monitor lock protects sampling
// and paused work. Only real traffic (including denied requests) renews demand.
type groupDemand struct {
	kind     NetKind
	ids      []string
	auto     bool
	activity *atomic.Int64
	sampled  int64
	last     atomic.Int64
	scanned  int64
}

type pendingRecovery struct {
	ob       Outbound
	provider func(NetKind) (PhysicalDialer, bool)
}

const groupIdleSeconds = 300

func (g *groupDemand) touch() {
	if g != nil {
		g.last.Store(time.Now().Unix())
	}
}

// A path shared with an independent single-node binding must keep its own recovery.
func (m *PathHealthMonitor) configureGroupsLocked(rules map[int]AppPolicyRule, obs map[string]Outbound, cfgs map[string]ProxyNodeConfig) {
	previous := map[*atomic.Int64]*groupDemand{}
	for _, list := range m.groups {
		for _, g := range list {
			previous[g.activity] = g
		}
	}
	m.groups = make(map[PathHealthKey][]*groupDemand)
	singles := map[PathHealthKey]bool{}
	seen := map[*atomic.Int64]*groupDemand{}
	for uid, rule := range rules {
		bind := func(kind NetKind, ref *OutboundRef) {
			if ref.Type != OutboundTypeProxy {
				return
			}
			if ref.activity == nil {
				for _, id := range ref.NodeIDs {
					singles[PathHealthKey{kind, id}] = true
				}
				return
			}
			g := seen[ref.activity]
			if g == nil {
				// A skipped member has no health entry. Do not mistake it for a
				// healthy sibling or mutate the persisted policy's full membership.
				ids := make([]string, 0, len(ref.NodeIDs))
				for _, id := range ref.NodeIDs {
					if obs["node:"+id] == nil || proxyRestricted(cfgs[id].Host, m.proxyIPv4Only) {
						continue
					}
					ids = append(ids, id)
				}
				g = &groupDemand{kind: kind, ids: ids, auto: ref.AutoGroup, activity: ref.activity, sampled: ref.activity.Load()}
				if old := previous[ref.activity]; old != nil {
					// Preserve demand from ongoing fallback streams across URL-test reordering.
					g = old
					g.ids = ids
					g.auto = ref.AutoGroup
				}
				seen[ref.activity] = g
				for _, id := range ids {
					k := PathHealthKey{kind, id}
					m.groups[k] = append(m.groups[k], g)
				}
			}
			ref.demand = g
		}
		bind(KindWifi, &rule.WifiOutbound)
		bind(KindCellular, &rule.CellularOutbound)
		rules[uid] = rule
	}
	for k := range singles {
		delete(m.groups, k)
		if e := m.entries[k]; e != nil && e.paused != nil {
			if time.Since(e.confirmedAt) >= groupIdleSeconds*time.Second {
				e.confirmedAt = time.Time{}
			}
			m.queueRecoveryLocked(k, e, e.paused.ob, e.paused.provider)
		}
	}
}

func (m *PathHealthMonitor) needsRecoveryLocked(k PathHealthKey) bool {
	groups := m.groups[k]
	if len(groups) == 0 {
		return true
	}
	for _, g := range groups {
		if count := g.activity.Load(); count != g.sampled {
			g.sampled = count
			g.touch()
		}
		if time.Now().Unix()-g.last.Load() >= groupIdleSeconds {
			continue
		}
		// Automatic groups retest failed members on the next scheduled URL test.
		// Ordered groups still need to recover candidates ahead of the active one.
		needed := true
		for _, id := range g.ids {
			if !g.auto && id == k.NodeID {
				break
			}
			e := m.entries[PathHealthKey{k.Kind, id}]
			if e == nil || e.state == HealthHealthy || e.state == HealthDegraded {
				needed = false
				break
			}
		}
		if needed {
			return true
		}
	}
	return false
}

func (m *PathHealthMonitor) queueRecoveryLocked(k PathHealthKey, e *healthEntry, ob Outbound, provider func(NetKind) (PhysicalDialer, bool)) {
	if e.recoverCancel != nil || provider == nil {
		return
	}
	if !m.needsRecoveryLocked(k) {
		e.paused = &pendingRecovery{ob, provider}
		return
	}
	e.paused = nil
	ctx, cancel := context.WithCancel(context.Background())
	e.recoverCancel = cancel
	m.scheduleLocked(&scheduledRecovery{ctx: ctx, key: k, ob: ob, provider: provider, entry: e})
	// If the last usable member just failed, siblings paused during a previous
	// healthy interval also need fresh confirmation before fallback is permitted.
	for _, g := range m.groups[k] {
		if g.auto && g.scanned != 0 {
			g.scanned = 0
		}
	}
}

func (m *PathHealthMonitor) noteDemand(g *groupDemand) {
	g.touch()
	m.mu.Lock()
	defer m.mu.Unlock()
	now := time.Now().Unix()
	if g.scanned == now {
		return
	}
	g.scanned = now
	for _, id := range g.ids {
		k := PathHealthKey{g.kind, id}
		if e := m.entries[k]; e != nil && e.paused != nil {
			if time.Since(e.confirmedAt) >= groupIdleSeconds*time.Second {
				e.confirmedAt = time.Time{}
			}
			m.queueRecoveryLocked(k, e, e.paused.ob, e.paused.provider)
		}
	}
}
