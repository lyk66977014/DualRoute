package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Policy constants matching Kotlin AppNetworkPolicy.code
const (
	PolicySystemDefault = 0
	PolicyWifiOnly      = 1
	PolicyCellularOnly  = 2
	PolicyWifiFirst     = 3
	PolicyCellularFirst = 4
	PolicyBlockAll      = 5
)

type NetKind string

const (
	KindNone     NetKind = "NONE"
	KindWifi     NetKind = "WIFI"
	KindCellular NetKind = "CELLULAR"
	KindOther    NetKind = "OTHER"
)

const (
	DnsPhysicalDirect = "DIRECT"
	DnsOverProxy      = "PROXY"
)

type PhysicalNet struct {
	Handle uint64
	HasV4  bool
	HasV6  bool
	Dns    []string
}

type NetworkState struct {
	Wifi     PhysicalNet
	Cellular PhysicalNet
	Other    PhysicalNet
}

// ProxyNodeConfig mirrors Kotlin ProxyNodeConfig JSON payload (kept in RAM only while running).
type ProxyNodeConfig struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	Protocol   string `json:"protocol"` // "socks5" | "http" | "vless" | "hysteria2" | "shadowsocks" | "trojan" | "vmess"
	Host       string `json:"host"`
	Port       int    `json:"port"`
	Username   string `json:"username,omitempty"`
	Password   string `json:"password,omitempty"`
	UdpEnabled bool   `json:"udpEnabled"`

	// V0.6 Xray-core protocol parameters (all optional / omitempty)
	UUID            string `json:"uuid,omitempty"`
	Flow            string `json:"flow,omitempty"`            // e.g. "xtls-rprx-vision"
	Encryption      string `json:"encryption,omitempty"`      // VLESS "none", SS cipher/SS2022, VMess security
	Network         string `json:"network,omitempty"`         // "tcp" | "ws" | "grpc" | "xhttp" | "httpupgrade" | "hysteria"
	Security        string `json:"security,omitempty"`        // "none" | "tls" | "reality"
	SNI             string `json:"sni,omitempty"`             // TLS / REALITY / Hysteria2 serverName
	Fingerprint     string `json:"fingerprint,omitempty"`     // uTLS fingerprint e.g. "chrome"
	PublicKey       string `json:"publicKey,omitempty"`       // REALITY pbk
	ShortID         string `json:"shortId,omitempty"`         // REALITY sid
	SpiderX         string `json:"spiderX,omitempty"`         // REALITY spx
	ALPN            string `json:"alpn,omitempty"`            // comma-separated e.g. "h2,http/1.1"
	AllowInsecure   bool   `json:"allowInsecure,omitempty"`   // TLS skip verify (for legacy insecure=1 links)
	PinSHA256       string `json:"pinSha256,omitempty"`       // Xray v26 pinnedPeerCertSha256 (pcs / pinSHA256)
	TransportHost   string `json:"transportHost,omitempty"`   // WS / XHTTP / HTTPUpgrade Host
	TransportPath   string `json:"transportPath,omitempty"`   // WS / XHTTP / HTTPUpgrade path or gRPC serviceName
	TransportMode   string `json:"transportMode,omitempty"`   // XHTTP mode e.g. "auto" | "packet-up" | "stream-up"
	Hy2Obfs         string `json:"hy2Obfs,omitempty"`         // "salamander" | ""
	Hy2ObfsPassword string `json:"hy2ObfsPassword,omitempty"` // salamander password
	Hy2Ports        string `json:"hy2Ports,omitempty"`        // port hopping e.g. "20000-40000"
	Hy2UpMbps       int    `json:"hy2UpMbps,omitempty"`       // optional Brutal uplink Mbps
	Hy2DownMbps     int    `json:"hy2DownMbps,omitempty"`     // optional Brutal downlink Mbps
}

// OutboundRef holds a slot's egress mode and ordered primary+backup proxy node IDs.
type OutboundRef struct {
	Type    string   `json:"type,omitempty"`    // "DIRECT" | "PROXY"
	NodeIDs []string `json:"nodeIds,omitempty"` // ordered primary + backup node IDs
}

// AppPolicyRule holds a UID's base physical policy plus independent per-network outbound bindings.
type AppPolicyRule struct {
	Policy                 int         `json:"policy"`
	WifiOutbound           OutboundRef `json:"wifiOutbound,omitempty"`
	CellularOutbound       OutboundRef `json:"cellularOutbound,omitempty"`
	FallbackOnProxyFailure *bool       `json:"fallbackOnProxyFailure,omitempty"`
}

func (rule AppPolicyRule) AllowProxyFallback() bool {
	if rule.FallbackOnProxyFailure == nil {
		return true
	}
	return *rule.FallbackOnProxyFailure
}

// PoliciesEnvelope is the structured policy + proxy payload passed from Kotlin to Go.
type PoliciesEnvelope struct {
	LanBypass           bool                     `json:"lanBypass"`
	ProxyFeatureEnabled bool                     `json:"proxyFeatureEnabled"`
	ProxyDns            []string                 `json:"proxyDns,omitempty"`
	ProbeURL            string                   `json:"probeUrl,omitempty"`
	ProxyNodes          []ProxyNodeConfig        `json:"proxyNodes,omitempty"`
	Rules               map[string]AppPolicyRule `json:"rules"`
}

type RouteDecision struct {
	Allow       bool
	Kind        NetKind
	Handle      uint64
	PhysNet     PhysicalNet
	OutboundID  string
	OutboundGen uint64
	RuleGen     uint64
	NodeID      string
	PathKey     string
	DnsMode     string
	DnsServer   string
	IsLanBypass bool
	Reason      string
}

type TrackedConn struct {
	ID         uint64
	StackID    uint64
	UID        int
	RuleGen    uint64
	Handle     uint64
	Kind       NetKind
	Policy     int
	OutboundID string
	NodeID     string
	PathKey    string
	Closer     io.Closer
}

type inFlightDial struct {
	ID      uint64
	UID     int
	RuleGen uint64
	Cancel  context.CancelFunc
}

type RouteEvent struct {
	Time   int64  `json:"time"`
	Proto  string `json:"proto"`
	UID    int    `json:"uid"`
	Policy int    `json:"policy"`
	Target string `json:"target"`
	Result string `json:"result"`
	Reason string `json:"reason"`
}

type UidTrafficStats struct {
	WifiBytes     int64  `json:"wifiBytes"`
	CellularBytes int64  `json:"cellularBytes"`
	BlockedFlows  int64  `json:"blockedFlows"`
	LastExit      string `json:"lastExit"`
}

type EngineStats struct {
	Running       bool                           `json:"running"`
	ActiveTcp     int64                          `json:"activeTcp"`
	ActiveUdp     int64                          `json:"activeUdp"`
	WifiBytes     int64                          `json:"wifiBytes"`
	CellularBytes int64                          `json:"cellularBytes"`
	BlockedFlows  int64                          `json:"blockedFlows"`
	UidUnresolved int64                          `json:"uidUnresolved"`
	DnsWifiCount  int64                          `json:"dnsWifiCount"`
	DnsCellCount  int64                          `json:"dnsCellCount"`
	UidStats      map[string]UidTrafficStats     `json:"uidStats"`
	NodeHealth    map[string]ProxyHealthSnapshot `json:"nodeHealth"`
	RecentEvents  []RouteEvent                   `json:"recentEvents"`
}

type Router struct {
	mu                  sync.RWMutex
	nets                NetworkState
	rules               map[int]AppPolicyRule
	lanBypass           bool
	proxyFeatureEnabled bool
	proxyDns            []string
	outbounds           map[string]Outbound
	outboundGens        map[string]uint64
	nextOutboundGen     uint64
	uidRuleGens         map[int]uint64
	nodeConfigs         map[string]ProxyNodeConfig

	health *PathHealthMonitor

	connMu        sync.Mutex
	nextConnID    uint64
	conns         map[uint64]*TrackedConn
	nextDialID    uint64
	inFlightDials map[uint64]*inFlightDial
	connUidGens   map[int]uint64

	uidStatsMu sync.Mutex
	uidStats   map[int]*UidTrafficStats

	eventMu sync.Mutex
	events  []RouteEvent

	running       atomic.Bool
	activeTcp     atomic.Int64
	activeUdp     atomic.Int64
	wifiBytes     atomic.Int64
	cellularBytes atomic.Int64
	blockedFlows  atomic.Int64
	uidUnresolved atomic.Int64
	dnsWifiCount  atomic.Int64
	dnsCellCount  atomic.Int64
}

func NewRouter() *Router {
	r := &Router{
		rules:         make(map[int]AppPolicyRule),
		outbounds:     map[string]Outbound{OutboundIDDirect: defaultDirectOutbound},
		outboundGens:  make(map[string]uint64),
		uidRuleGens:   make(map[int]uint64),
		nodeConfigs:   make(map[string]ProxyNodeConfig),
		conns:         make(map[uint64]*TrackedConn),
		inFlightDials: make(map[uint64]*inFlightDial),
		connUidGens:   make(map[int]uint64),
		uidStats:      make(map[int]*UidTrafficStats),
		events:        make([]RouteEvent, 0, 80),
	}
	r.health = NewPathHealthMonitor(
		func(kind NetKind, nodeID string) {
			pathKey := string(kind) + ":node:" + nodeID
			r.ResetByPath(pathKey)
		},
		func(kind NetKind, nodeID string) {
			r.ResetConnectionsForNodeRecovery(kind, nodeID)
		},
	)
	return r
}

// OutboundFor returns the outbound for an explicit ID.
// Only OutboundIDDirect ("direct") resolves to direct dialing; a missing proxy ID NEVER falls back to direct.
func (r *Router) OutboundFor(id string) (Outbound, bool) {
	if id == OutboundIDDirect {
		return defaultDirectOutbound, true
	}
	if id == "" {
		return nil, false
	}
	r.mu.RLock()
	ob := r.outbounds[id]
	r.mu.RUnlock()
	if ob == nil {
		return nil, false
	}
	return ob, true
}

// OutboundForDecision resolves the outbound authorized by [dec], detecting both deleted
// and replaced proxy instances across concurrent hot policy updates.
func (r *Router) OutboundForDecision(dec RouteDecision) (Outbound, string, bool) {
	if dec.OutboundID == OutboundIDDirect {
		return defaultDirectOutbound, "", true
	}
	if dec.OutboundID == "" {
		return nil, "proxy_outbound_missing", false
	}
	r.mu.RLock()
	ob := r.outbounds[dec.OutboundID]
	gen := r.outboundGens[dec.OutboundID]
	r.mu.RUnlock()
	if ob == nil {
		return nil, "proxy_outbound_missing", false
	}
	if dec.OutboundGen != 0 && gen != dec.OutboundGen {
		return nil, "proxy_outbound_replaced", false
	}
	return ob, "", true
}

// ResolveFlowOutbound resolves the authorized outbound for a flow; checks both proxy outbound
// existence/generation (never falling back to direct) and per-UID rule generation (covering both
// explicit DIRECT and PROXY flows) so stale decisions can never initiate a new dial.
func (r *Router) ResolveFlowOutbound(
	protoLabel string,
	uid, policy int,
	dec RouteDecision,
	targetAddr string,
) (Outbound, bool) {
	ob, failReason, ok := r.OutboundForDecision(dec)
	if !ok || ob == nil {
		if failReason == "" {
			failReason = "proxy_outbound_missing"
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", failReason)
		return nil, false
	}
	if !r.IsFlowCurrent(uid, dec.RuleGen) {
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_stale")
		return nil, false
	}
	return ob, true
}

// IsFlowCurrent reports whether [ruleGen] still matches the active rule generation for [uid].
func (r *Router) IsFlowCurrent(uid int, ruleGen uint64) bool {
	r.connMu.Lock()
	cur := r.connUidGens[uid]
	r.connMu.Unlock()
	return ruleGen == cur
}

// BeginFlowDial atomically verifies [dec.RuleGen] for [uid] and registers a cancellable dial
// context so any concurrent rule update or UID reset immediately cancels the in-flight dial.
func (r *Router) BeginFlowDial(
	parent context.Context,
	uid, policy int,
	dec RouteDecision,
	protoLabel, targetAddr string,
) (context.Context, uint64, bool) {
	r.connMu.Lock()
	if dec.RuleGen != r.connUidGens[uid] {
		r.connMu.Unlock()
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_stale")
		return nil, 0, false
	}
	dialCtx, cancel := context.WithCancel(parent)
	r.nextDialID++
	id := r.nextDialID
	r.inFlightDials[id] = &inFlightDial{
		ID:      id,
		UID:     uid,
		RuleGen: dec.RuleGen,
		Cancel:  cancel,
	}
	r.connMu.Unlock()
	return dialCtx, id, true
}

// EndFlowDial unregisters an in-flight dial and releases its cancel context.
func (r *Router) EndFlowDial(dialID uint64) {
	if dialID == 0 {
		return
	}
	r.connMu.Lock()
	d := r.inFlightDials[dialID]
	delete(r.inFlightDials, dialID)
	r.connMu.Unlock()
	if d != nil && d.Cancel != nil {
		d.Cancel()
	}
}

func appPolicyRuleEqual(a, b AppPolicyRule) bool {
	if a.Policy != b.Policy || a.AllowProxyFallback() != b.AllowProxyFallback() {
		return false
	}
	if a.WifiOutbound.Type != b.WifiOutbound.Type || a.CellularOutbound.Type != b.CellularOutbound.Type {
		return false
	}
	if len(a.WifiOutbound.NodeIDs) != len(b.WifiOutbound.NodeIDs) || len(a.CellularOutbound.NodeIDs) != len(b.CellularOutbound.NodeIDs) {
		return false
	}
	for i := range a.WifiOutbound.NodeIDs {
		if a.WifiOutbound.NodeIDs[i] != b.WifiOutbound.NodeIDs[i] {
			return false
		}
	}
	for i := range a.CellularOutbound.NodeIDs {
		if a.CellularOutbound.NodeIDs[i] != b.CellularOutbound.NodeIDs[i] {
			return false
		}
	}
	return true
}

func stringSlicesEqual(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func ruleReferencesAnyNode(rule AppPolicyRule, nodeIDs map[string]bool) bool {
	if len(nodeIDs) == 0 {
		return false
	}
	for _, id := range rule.WifiOutbound.NodeIDs {
		if nodeIDs[id] {
			return true
		}
	}
	for _, id := range rule.CellularOutbound.NodeIDs {
		if nodeIDs[id] {
			return true
		}
	}
	return false
}

func ruleUsesProxy(rule AppPolicyRule) bool {
	return rule.WifiOutbound.Type == OutboundTypeProxy || rule.CellularOutbound.Type == OutboundTypeProxy
}

func ruleUsesWifi(rule AppPolicyRule) bool {
	switch rule.Policy {
	case PolicyWifiOnly, PolicyWifiFirst, PolicyCellularFirst, PolicySystemDefault:
		return true
	default:
		return false
	}
}

func (r *Router) PhysicalNetForKind(kind NetKind) (PhysicalNet, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	switch kind {
	case KindWifi:
		return r.nets.Wifi, r.nets.Wifi.Handle != 0
	case KindCellular:
		return r.nets.Cellular, r.nets.Cellular.Handle != 0
	case KindOther:
		return r.nets.Other, r.nets.Other.Handle != 0
	default:
		return PhysicalNet{}, false
	}
}

func buildOutboundFromConfig(cfg ProxyNodeConfig) Outbound {
	switch strings.ToLower(cfg.Protocol) {
	case "socks5":
		return NewSocks5Outbound(cfg)
	case "http", "https":
		return NewHttpConnectOutbound(cfg)
	case "vless", "hysteria2", "hy2", "shadowsocks", "ss", "trojan", "vmess":
		return buildXrayOutbound(cfg)
	default:
		return nil
	}
}

func (r *Router) UpdateNetworks(ns NetworkState) {
	r.mu.Lock()
	r.nets = ns
	r.mu.Unlock()
	logInfo(fmt.Sprintf("Networks updated: wifi=%d(v4=%v,v6=%v,dns=%v) cell=%d(v4=%v,v6=%v,dns=%v) other=%d",
		ns.Wifi.Handle, ns.Wifi.HasV4, ns.Wifi.HasV6, ns.Wifi.Dns,
		ns.Cellular.Handle, ns.Cellular.HasV4, ns.Cellular.HasV6, ns.Cellular.Dns,
		ns.Other.Handle))
}

// UpdatePoliciesJSON supports legacy {"10142": 2} and structured V0.5 envelope with proxy nodes & DNS.
func (r *Router) UpdatePoliciesJSON(raw string) {
	var env PoliciesEnvelope
	if err := json.Unmarshal([]byte(raw), &env); err == nil && env.Rules != nil {
		parsed := make(map[int]AppPolicyRule, len(env.Rules))
		for k, rule := range env.Rules {
			uid, convErr := strconv.Atoi(k)
			if convErr != nil || uid <= 0 {
				continue
			}
			if rule.WifiOutbound.Type == "" {
				rule.WifiOutbound.Type = OutboundTypeDirect
			}
			if rule.CellularOutbound.Type == "" {
				rule.CellularOutbound.Type = OutboundTypeDirect
			}
			parsed[uid] = rule
		}

		r.mu.RLock()
		prevCfgs := make(map[string]ProxyNodeConfig, len(r.nodeConfigs))
		for id, c := range r.nodeConfigs {
			prevCfgs[id] = c
		}
		prevOutbounds := make(map[string]Outbound, len(r.outbounds))
		for id, ob := range r.outbounds {
			prevOutbounds[id] = ob
		}
		prevGens := make(map[string]uint64, len(r.outboundGens))
		for id, g := range r.outboundGens {
			prevGens[id] = g
		}
		r.mu.RUnlock()

		newOutbounds := map[string]Outbound{OutboundIDDirect: defaultDirectOutbound}
		newOutboundGens := make(map[string]uint64)
		newNodeCfgs := make(map[string]ProxyNodeConfig)
		activeNodeIDs := make(map[string]bool)
		reusedCount := 0
		newlyBuiltKeys := make([]string, 0)

		if env.ProxyFeatureEnabled {
			for _, cfg := range env.ProxyNodes {
				if cfg.ID == "" || cfg.Host == "" || cfg.Port <= 0 || cfg.Port > 65535 {
					continue
				}
				obKey := "node:" + cfg.ID
				if prevCfg, ok := prevCfgs[cfg.ID]; ok && prevCfg == cfg {
					if existingOb := prevOutbounds[obKey]; existingOb != nil {
						newOutbounds[obKey] = existingOb
						newOutboundGens[obKey] = prevGens[obKey]
						newNodeCfgs[cfg.ID] = cfg
						activeNodeIDs[cfg.ID] = true
						reusedCount++
						continue
					}
				}
				if ob := buildOutboundFromConfig(cfg); ob != nil {
					newOutbounds[ob.ID()] = ob
					newlyBuiltKeys = append(newlyBuiltKeys, ob.ID())
					newNodeCfgs[cfg.ID] = cfg
					activeNodeIDs[cfg.ID] = true
				}
			}
		}

		r.mu.Lock()
		for _, obKey := range newlyBuiltKeys {
			r.nextOutboundGen++
			newOutboundGens[obKey] = r.nextOutboundGen
		}
		oldRules := r.rules
		oldLanBypass := r.lanBypass
		oldProxyEnabled := r.proxyFeatureEnabled
		oldProxyDns := r.proxyDns
		oldNodeCfgs := r.nodeConfigs
		oldOutbounds := r.outbounds

		changedNodes := make(map[string]bool)
		for id, oldCfg := range oldNodeCfgs {
			if newCfg, ok := newNodeCfgs[id]; !ok || newCfg != oldCfg {
				changedNodes[id] = true
			}
		}
		for id := range newNodeCfgs {
			if _, ok := oldNodeCfgs[id]; !ok {
				changedNodes[id] = true
			}
		}
		proxyDnsChanged := !stringSlicesEqual(oldProxyDns, env.ProxyDns)
		lanBypassChanged := oldLanBypass != env.LanBypass
		proxyToggled := oldProxyEnabled != env.ProxyFeatureEnabled

		changedUIDs := make(map[int]bool)
		for uid, oldR := range oldRules {
			newR, stillExists := parsed[uid]
			if !stillExists || !appPolicyRuleEqual(oldR, newR) ||
				(proxyToggled && (ruleUsesProxy(oldR) || ruleUsesProxy(newR))) ||
				(proxyDnsChanged && (ruleUsesProxy(oldR) || ruleUsesProxy(newR))) ||
				(lanBypassChanged && (ruleUsesWifi(oldR) || ruleUsesWifi(newR))) ||
				ruleReferencesAnyNode(oldR, changedNodes) ||
				ruleReferencesAnyNode(newR, changedNodes) {
				changedUIDs[uid] = true
			}
		}
		for uid := range parsed {
			if _, existed := oldRules[uid]; !existed {
				changedUIDs[uid] = true
			}
		}

		r.rules = parsed
		r.lanBypass = env.LanBypass
		r.proxyFeatureEnabled = env.ProxyFeatureEnabled
		r.proxyDns = append([]string(nil), env.ProxyDns...)
		r.outbounds = newOutbounds
		r.outboundGens = newOutboundGens
		r.nodeConfigs = newNodeCfgs

		var dialsToCancel []context.CancelFunc
		var connsToClose []io.Closer
		if len(changedUIDs) > 0 {
			r.connMu.Lock()
			for uid := range changedUIDs {
				r.uidRuleGens[uid]++
				newGen := r.uidRuleGens[uid]
				r.connUidGens[uid] = newGen
			}
			for id, d := range r.inFlightDials {
				if changedUIDs[d.UID] && d.RuleGen != r.connUidGens[d.UID] {
					dialsToCancel = append(dialsToCancel, d.Cancel)
					delete(r.inFlightDials, id)
				}
			}
			for id, tc := range r.conns {
				if changedUIDs[tc.UID] && tc.RuleGen != r.connUidGens[tc.UID] {
					connsToClose = append(connsToClose, tc.Closer)
					delete(r.conns, id)
				}
			}
			r.connMu.Unlock()
		}
		r.mu.Unlock()
		SetProbeURL(env.ProbeURL)

		for _, cancelFn := range dialsToCancel {
			cancelFn()
		}
		for _, c := range connsToClose {
			_ = c.Close()
		}

		keptInstances := make(map[Outbound]bool, len(newOutbounds))
		for _, ob := range newOutbounds {
			if ob != nil {
				keptInstances[ob] = true
			}
		}
		closedCount := 0
		for id, ob := range oldOutbounds {
			if id != OutboundIDDirect && ob != nil && !keptInstances[ob] {
				_ = ob.Close()
				closedCount++
			}
		}

		if !env.ProxyFeatureEnabled {
			r.health.StopAll()
		} else {
			r.health.Prune(activeNodeIDs)
		}

		logInfo(fmt.Sprintf("Policies updated (v6.1): %d UIDs, lanBypass=%v, proxyEnabled=%v, nodes=%d (reused=%d, closed=%d)",
			len(parsed), env.LanBypass, env.ProxyFeatureEnabled, len(newNodeCfgs), reusedCount, closedCount))
		return
	}

	// Fallback: legacy {"uid": policyCode}
	legacy := make(map[int]int)
	if err := json.Unmarshal([]byte(raw), &legacy); err != nil {
		logWarn("UpdatePoliciesJSON parse error: " + err.Error())
		return
	}
	parsed := make(map[int]AppPolicyRule, len(legacy))
	for uid, code := range legacy {
		parsed[uid] = AppPolicyRule{
			Policy:           code,
			WifiOutbound:     OutboundRef{Type: OutboundTypeDirect},
			CellularOutbound: OutboundRef{Type: OutboundTypeDirect},
		}
	}
	r.mu.Lock()
	oldRules := r.rules
	oldOutbounds := r.outbounds
	changedUIDs := make(map[int]bool)
	for uid, oldR := range oldRules {
		if newR, ok := parsed[uid]; !ok || !appPolicyRuleEqual(oldR, newR) {
			changedUIDs[uid] = true
		}
	}
	for uid := range parsed {
		if _, ok := oldRules[uid]; !ok {
			changedUIDs[uid] = true
		}
	}
	r.rules = parsed
	r.proxyFeatureEnabled = false
	r.outbounds = map[string]Outbound{OutboundIDDirect: defaultDirectOutbound}
	r.outboundGens = make(map[string]uint64)
	r.nodeConfigs = make(map[string]ProxyNodeConfig)
	var dialsToCancel []context.CancelFunc
	var connsToClose []io.Closer
	if len(changedUIDs) > 0 {
		r.connMu.Lock()
		for uid := range changedUIDs {
			r.uidRuleGens[uid]++
			r.connUidGens[uid] = r.uidRuleGens[uid]
		}
		for id, d := range r.inFlightDials {
			if changedUIDs[d.UID] && d.RuleGen != r.connUidGens[d.UID] {
				dialsToCancel = append(dialsToCancel, d.Cancel)
				delete(r.inFlightDials, id)
			}
		}
		for id, tc := range r.conns {
			if changedUIDs[tc.UID] && tc.RuleGen != r.connUidGens[tc.UID] {
				connsToClose = append(connsToClose, tc.Closer)
				delete(r.conns, id)
			}
		}
		r.connMu.Unlock()
	}
	r.mu.Unlock()
	for _, cancelFn := range dialsToCancel {
		cancelFn()
	}
	for _, c := range connsToClose {
		_ = c.Close()
	}
	for id, ob := range oldOutbounds {
		if id != OutboundIDDirect && ob != nil {
			_ = ob.Close()
		}
	}
	r.health.StopAll()
	logInfo(fmt.Sprintf("Policies updated (legacy): %d managed UIDs", len(parsed)))
}

func (r *Router) PolicyForUID(uid int) (int, bool) {
	r.mu.RLock()
	rule, ok := r.rules[uid]
	r.mu.RUnlock()
	return rule.Policy, ok
}

func supportsFamily(n PhysicalNet, isV6 bool) bool {
	if n.Handle == 0 {
		return false
	}
	if isV6 {
		return n.HasV6
	}
	return n.HasV4
}

func physHasAnyIP(n PhysicalNet) bool {
	return n.Handle != 0 && (n.HasV4 || n.HasV6)
}

func isVirtualTunDns(dstIP net.IP, dstPort int) bool {
	if dstPort != 53 || dstIP == nil {
		return false
	}
	s := dstIP.String()
	return s == "198.18.0.2" || s == "fd6e:6d65:7267::2"
}

func pickDns(n PhysicalNet, kind NetKind, isV6 bool) string {
	wantV6 := isV6
	if wantV6 && !n.HasV6 && n.HasV4 {
		wantV6 = false
	} else if !wantV6 && !n.HasV4 && n.HasV6 {
		wantV6 = true
	}
	for _, s := range n.Dns {
		ip := net.ParseIP(s)
		if ip == nil {
			continue
		}
		if wantV6 && ip.To4() == nil {
			return s
		}
		if !wantV6 && ip.To4() != nil {
			return s
		}
	}
	if kind == KindWifi {
		if wantV6 {
			return "2400:3200::1"
		}
		return "223.5.5.5"
	}
	if wantV6 {
		return "2606:4700:4700::1111"
	}
	return "1.1.1.1"
}

func pickProxyDns(proxyDns []string, isV6 bool) string {
	for _, s := range proxyDns {
		ip := net.ParseIP(s)
		if ip == nil {
			continue
		}
		if isV6 && ip.To4() == nil {
			return s
		}
		if !isV6 && ip.To4() != nil {
			return s
		}
	}
	// Default remote DNS over proxy TCP/53 (IPv4 works universally even if proxy node only tunnels IPv4)
	return "1.1.1.1"
}

func allowDirectDecision(kind NetKind, phys PhysicalNet, isV6 bool, reason string, isLan bool) RouteDecision {
	return RouteDecision{
		Allow:       true,
		Kind:        kind,
		Handle:      phys.Handle,
		PhysNet:     phys,
		OutboundID:  OutboundIDDirect,
		PathKey:     string(kind) + ":" + OutboundIDDirect,
		DnsMode:     DnsPhysicalDirect,
		DnsServer:   pickDns(phys, kind, isV6),
		IsLanBypass: isLan,
		Reason:      reason,
	}
}

type slotEval struct {
	ok          bool
	decision    RouteDecision
	proxyFailed bool
	physUp      bool
}

func (r *Router) evalSlot(
	kind NetKind,
	phys PhysicalNet,
	outRef OutboundRef,
	isV6 bool,
	anyFamily bool,
	proxyEnabled bool,
	proxyDns []string,
	outbounds map[string]Outbound,
	outboundGens map[string]uint64,
	directReason string,
	proxyReason string,
) slotEval {
	// Preserve explicit PROXY intent even when NodeIDs is empty (e.g., last node deleted,
	// empty subscription group, or restored rules before nodes are imported).
	// Never silently downgrade a PROXY slot to DIRECT on the same physical network.
	useProxy := proxyEnabled && outRef.Type == OutboundTypeProxy
	if !useProxy {
		if (anyFamily && physHasAnyIP(phys)) || supportsFamily(phys, isV6) {
			return slotEval{
				ok:       true,
				physUp:   true,
				decision: allowDirectDecision(kind, phys, isV6, directReason, false),
			}
		}
		return slotEval{ok: false, physUp: physHasAnyIP(phys)}
	}

	// Proxy slot: allowed even for IPv6 target on IPv4-only physical Wi-Fi!
	// STRICTLY never downgrades to DIRECT on the same physical network if proxy fails.
	if !physHasAnyIP(phys) {
		return slotEval{ok: false, physUp: false}
	}
	for _, nodeID := range outRef.NodeIDs {
		obID := "node:" + nodeID
		if outbounds[obID] == nil {
			continue
		}
		if r.health.IsHealthy(kind, nodeID) {
			return slotEval{
				ok:     true,
				physUp: true,
				decision: RouteDecision{
					Allow:       true,
					Kind:        kind,
					Handle:      phys.Handle,
					PhysNet:     phys,
					OutboundID:  obID,
					OutboundGen: outboundGens[obID],
					NodeID:      nodeID,
					PathKey:     string(kind) + ":" + obID,
					DnsMode:     DnsOverProxy,
					DnsServer:   pickProxyDns(proxyDns, isV6),
					Reason:      proxyReason,
				},
			}
		}
	}
	return slotEval{ok: false, proxyFailed: true, physUp: true}
}

func (r *Router) Decide(uid int, isV6 bool) (int, RouteDecision) {
	return r.DecideForFlow(uid, nil, 0, isV6)
}

func (r *Router) DecideForTarget(uid int, dstIP net.IP, isV6 bool) (int, RouteDecision) {
	return r.DecideForFlow(uid, dstIP, 0, isV6)
}

// DecideForFlow evaluates the 6 base physical policies composed with optional per-network proxy outbounds.
// Hard invariants:
// 1. A PROXY-bound slot NEVER silently downgrades to DIRECT on the same physical network.
// 2. When a preferred physical network IS UP (single-stack IPv4 or IPv6), an unsupported IP family
//    NEVER leaks/falls back to the secondary physical network (e.g., IPv6 on IPv4-only roaming SIM
//    must NEVER fall back to domestic dual-stack Wi-Fi).
func (r *Router) DecideForFlow(uid int, dstIP net.IP, dstPort int, isV6 bool) (int, RouteDecision) {
	if uid <= 0 {
		r.uidUnresolved.Add(1)
		r.blockedFlows.Add(1)
		return -1, RouteDecision{Allow: false, Kind: KindNone, Reason: "uid_unresolved_fail_closed"}
	}

	r.mu.RLock()
	rule, found := r.rules[uid]
	ruleGen := r.uidRuleGens[uid]
	ns := r.nets
	lanBypass := r.lanBypass
	proxyEnabled := r.proxyFeatureEnabled
	proxyDns := r.proxyDns
	outbounds := r.outbounds
	outboundGens := r.outboundGens
	r.mu.RUnlock()

	if !found {
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		return -1, RouteDecision{Allow: false, Kind: KindNone, RuleGen: ruleGen, Reason: "unmanaged_uid_in_tun_fail_closed"}
	}

	policy, dec := r.decideForFlowWithSnapshot(uid, rule, ns, lanBypass, proxyEnabled, proxyDns, outbounds, outboundGens, dstIP, dstPort, isV6)
	dec.RuleGen = ruleGen
	return policy, dec
}

func (r *Router) decideForFlowWithSnapshot(
	uid int,
	rule AppPolicyRule,
	ns NetworkState,
	lanBypass bool,
	proxyEnabled bool,
	proxyDns []string,
	outbounds map[string]Outbound,
	outboundGens map[string]uint64,
	dstIP net.IP,
	dstPort int,
	isV6 bool,
) (int, RouteDecision) {

	policy := rule.Policy
	virtualDns := isVirtualTunDns(dstIP, dstPort)
	wifiFamilyOK := (virtualDns && physHasAnyIP(ns.Wifi)) || supportsFamily(ns.Wifi, isV6)
	otherFamilyOK := (virtualDns && physHasAnyIP(ns.Other)) || supportsFamily(ns.Other, isV6)

	// Optional LAN bypass: strictly ONLY for policies that permit Wi-Fi, NEVER for BLOCK_ALL or CELLULAR_ONLY.
	if !virtualDns && lanBypass && dstIP != nil && isLanIP(dstIP) && wifiFamilyOK {
		switch policy {
		case PolicyWifiOnly, PolicyWifiFirst, PolicyCellularFirst, PolicySystemDefault:
			r.recordUidExit(uid, string(KindWifi))
			return policy, allowDirectDecision(KindWifi, ns.Wifi, isV6, "lan_bypass_wifi", true)
		}
	}

	switch policy {
	case PolicyBlockAll:
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "policy_block_all"}

	case PolicyWifiOnly:
		w := r.evalSlot(KindWifi, ns.Wifi, rule.WifiOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "wifi_only", "wifi_only_proxy")
		if w.ok {
			r.recordUidExit(uid, w.decision.exitLabel())
			return policy, w.decision
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		reason := "wifi_only_unavailable"
		if w.proxyFailed {
			reason = "wifi_proxy_unavailable"
		}
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: reason}

	case PolicyCellularOnly:
		c := r.evalSlot(KindCellular, ns.Cellular, rule.CellularOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "cellular_only", "cellular_only_proxy")
		if c.ok {
			r.recordUidExit(uid, c.decision.exitLabel())
			return policy, c.decision
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		reason := "cellular_only_unavailable"
		if c.proxyFailed {
			reason = "cellular_proxy_unavailable"
		}
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: reason}

	case PolicyWifiFirst:
		w := r.evalSlot(KindWifi, ns.Wifi, rule.WifiOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "wifi_first_primary", "wifi_first_proxy")
		if w.ok {
			r.recordUidExit(uid, w.decision.exitLabel())
			return policy, w.decision
		}
		if w.physUp && !w.proxyFailed {
			// Primary Wi-Fi is UP (single-stack); reject unsupported IP family fast instead of leaking to roaming Cellular!
			r.blockedFlows.Add(1)
			r.recordUidBlocked(uid)
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "wifi_first_family_unsupported"}
		}
		if w.proxyFailed && w.physUp && !rule.AllowProxyFallback() {
			r.blockedFlows.Add(1)
			r.recordUidBlocked(uid)
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "wifi_proxy_failed_no_fallback"}
		}
		fbDirectReason := "wifi_first_fallback_cell"
		fbProxyReason := "wifi_first_fallback_cell_proxy"
		if w.proxyFailed {
			fbDirectReason = "wifi_first_proxy_fallback_cell"
			fbProxyReason = "wifi_first_proxy_fallback_cell_proxy"
		}
		c := r.evalSlot(KindCellular, ns.Cellular, rule.CellularOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, fbDirectReason, fbProxyReason)
		if c.ok {
			r.recordUidExit(uid, c.decision.exitLabel())
			return policy, c.decision
		}
		if otherFamilyOK && !w.proxyFailed {
			r.recordUidExit(uid, string(KindOther))
			return policy, allowDirectDecision(KindOther, ns.Other, isV6, "wifi_first_fallback_other", false)
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "wifi_first_no_network"}

	case PolicyCellularFirst:
		c := r.evalSlot(KindCellular, ns.Cellular, rule.CellularOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "cell_first_primary", "cell_first_proxy")
		if c.ok {
			r.recordUidExit(uid, c.decision.exitLabel())
			return policy, c.decision
		}
		if c.physUp && !c.proxyFailed {
			// Primary Cellular is UP (e.g., IPv4-only roaming SIM); reject IPv6 fast so Happy Eyeballs
			// uses IPv4 on Cellular immediately instead of leaking IPv6 to domestic Wi-Fi!
			r.blockedFlows.Add(1)
			r.recordUidBlocked(uid)
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "cell_first_family_unsupported"}
		}
		if c.proxyFailed && c.physUp && !rule.AllowProxyFallback() {
			r.blockedFlows.Add(1)
			r.recordUidBlocked(uid)
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "cell_proxy_failed_no_fallback"}
		}
		fbDirectReason := "cell_first_fallback_wifi"
		fbProxyReason := "cell_first_fallback_wifi_proxy"
		if c.proxyFailed {
			fbDirectReason = "cell_first_proxy_fallback_wifi"
			fbProxyReason = "cell_first_proxy_fallback_wifi_proxy"
		}
		w := r.evalSlot(KindWifi, ns.Wifi, rule.WifiOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, fbDirectReason, fbProxyReason)
		if w.ok {
			r.recordUidExit(uid, w.decision.exitLabel())
			return policy, w.decision
		}
		if otherFamilyOK && !c.proxyFailed {
			r.recordUidExit(uid, string(KindOther))
			return policy, allowDirectDecision(KindOther, ns.Other, isV6, "cell_first_fallback_other", false)
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "cell_first_no_network"}

	default:
		if wifiFamilyOK {
			r.recordUidExit(uid, string(KindWifi))
			return policy, allowDirectDecision(KindWifi, ns.Wifi, isV6, "default_shared_uid_wifi", false)
		}
		if (virtualDns && physHasAnyIP(ns.Cellular)) || supportsFamily(ns.Cellular, isV6) {
			r.recordUidExit(uid, string(KindCellular))
			return policy, allowDirectDecision(KindCellular, ns.Cellular, isV6, "default_shared_uid_cell", false)
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "default_no_network"}
	}
}

func (d RouteDecision) exitLabel() string {
	if d.NodeID != "" {
		return string(d.Kind) + "_PROXY"
	}
	return string(d.Kind)
}

func (r *Router) TrackConn(uid int, dec RouteDecision, policy int, closer io.Closer) uint64 {
	return r.TrackConnForStack(0, uid, dec, policy, closer)
}

func (r *Router) TrackConnForStack(stackID uint64, uid int, dec RouteDecision, policy int, closer io.Closer) uint64 {
	r.connMu.Lock()
	r.nextConnID++
	id := r.nextConnID
	r.conns[id] = &TrackedConn{
		ID:         id,
		StackID:    stackID,
		UID:        uid,
		RuleGen:    dec.RuleGen,
		Handle:     dec.Handle,
		Kind:       dec.Kind,
		Policy:     policy,
		OutboundID: dec.OutboundID,
		NodeID:     dec.NodeID,
		PathKey:    dec.PathKey,
		Closer:     closer,
	}
	r.connMu.Unlock()
	return id
}

// TrackConnIfCurrent atomically verifies [dec.RuleGen] before registering [closer].
// If a newer rule took effect while the dial was in flight, [closer] is closed immediately
// and NOT registered, preventing late-returning dials from forwarding after a reset.
func (r *Router) TrackConnIfCurrent(
	stackID uint64,
	uid int,
	dec RouteDecision,
	policy int,
	protoLabel, targetAddr string,
	closer io.Closer,
) (uint64, bool) {
	r.connMu.Lock()
	if dec.RuleGen != r.connUidGens[uid] {
		r.connMu.Unlock()
		if closer != nil {
			_ = closer.Close()
		}
		r.blockedFlows.Add(1)
		r.recordUidBlocked(uid)
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_stale_post_dial")
		return 0, false
	}
	r.nextConnID++
	id := r.nextConnID
	r.conns[id] = &TrackedConn{
		ID:         id,
		StackID:    stackID,
		UID:        uid,
		RuleGen:    dec.RuleGen,
		Handle:     dec.Handle,
		Kind:       dec.Kind,
		Policy:     policy,
		OutboundID: dec.OutboundID,
		NodeID:     dec.NodeID,
		PathKey:    dec.PathKey,
		Closer:     closer,
	}
	r.connMu.Unlock()
	return id, true
}

// CloseConnsForStack closes only active/idle connections owned by the specified TunStack
// instance so handover tears down the superseded stack's sockets and unblocks relay goroutines
// without interrupting connections already established on the replacement TunStack.
func (r *Router) CloseConnsForStack(stackID uint64) int {
	if stackID == 0 {
		return 0
	}
	var toClose []io.Closer
	r.connMu.Lock()
	for id, tc := range r.conns {
		if tc.StackID == stackID {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	for _, c := range toClose {
		_ = c.Close()
	}
	if len(toClose) > 0 {
		logInfo(fmt.Sprintf("Closed %d connections owned by superseded stack=%d", len(toClose), stackID))
	}
	return len(toClose)
}

func (r *Router) TrackedConnCountForStack(stackID uint64) int {
	r.connMu.Lock()
	defer r.connMu.Unlock()
	n := 0
	for _, tc := range r.conns {
		if tc.StackID == stackID {
			n++
		}
	}
	return n
}

func (r *Router) UntrackConn(id uint64) {
	r.connMu.Lock()
	delete(r.conns, id)
	r.connMu.Unlock()
}

func (r *Router) ResetByNetwork(oldHandle uint64) int {
	if oldHandle == 0 {
		return 0
	}
	var toClose []io.Closer
	r.connMu.Lock()
	for id, tc := range r.conns {
		if tc.Handle == oldHandle {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	for _, c := range toClose {
		_ = c.Close()
	}
	if len(toClose) > 0 {
		logInfo(fmt.Sprintf("Reset %d connections bound to handle=%d", len(toClose), oldHandle))
	}
	return len(toClose)
}

func (r *Router) ResetByPath(pathKey string) int {
	if pathKey == "" {
		return 0
	}
	var toClose []io.Closer
	r.connMu.Lock()
	for id, tc := range r.conns {
		if tc.PathKey == pathKey {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	for _, c := range toClose {
		_ = c.Close()
	}
	if len(toClose) > 0 {
		logInfo(fmt.Sprintf("Reset %d connections bound to path=%s", len(toClose), pathKey))
	}
	return len(toClose)
}

// ResetFallbackForRecoveredKind resets active connections currently sitting on a non-preferred fallback network.
func (r *Router) ResetFallbackForRecoveredKind(recoveredKind NetKind) int {
	targetPolicy := -1
	switch recoveredKind {
	case KindWifi:
		targetPolicy = PolicyWifiFirst
	case KindCellular:
		targetPolicy = PolicyCellularFirst
	default:
		return 0
	}
	var toClose []io.Closer
	r.connMu.Lock()
	for id, tc := range r.conns {
		if tc.Policy == targetPolicy && tc.Kind != recoveredKind {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	for _, c := range toClose {
		_ = c.Close()
	}
	if len(toClose) > 0 {
		logInfo(fmt.Sprintf("Migrated %d fallback connections back to recovered %s", len(toClose), recoveredKind))
	}
	return len(toClose)
}

// ResetConnectionsForNodeRecovery resets fallback connections (either on another physical network
// or on a lower-priority backup node) for UIDs whose rule prefers (kind, recoveredNodeID).
// Active connections already on a higher-priority node (smaller index in NodeIDs) are NEVER reset.
func (r *Router) ResetConnectionsForNodeRecovery(kind NetKind, recoveredNodeID string) int {
	targetPath := string(kind) + ":node:" + recoveredNodeID
	type uidRecoveryTarget struct {
		recoveredIdx int
		nodeOrder    []string
	}
	r.mu.RLock()
	affected := make(map[int]uidRecoveryTarget)
	for uid, rule := range r.rules {
		var ref OutboundRef
		if kind == KindWifi && (rule.Policy == PolicyWifiFirst || rule.Policy == PolicyWifiOnly) {
			ref = rule.WifiOutbound
		} else if kind == KindCellular && (rule.Policy == PolicyCellularFirst || rule.Policy == PolicyCellularOnly) {
			ref = rule.CellularOutbound
		}
		if ref.Type == OutboundTypeProxy {
			for idx, nid := range ref.NodeIDs {
				if nid == recoveredNodeID {
					orderCopy := append([]string(nil), ref.NodeIDs...)
					affected[uid] = uidRecoveryTarget{
						recoveredIdx: idx,
						nodeOrder:    orderCopy,
					}
					break
				}
			}
		}
	}
	r.mu.RUnlock()

	if len(affected) == 0 {
		return 0
	}

	var toClose []io.Closer
	r.connMu.Lock()
	for id, tc := range r.conns {
		info, ok := affected[tc.UID]
		if !ok || tc.PathKey == targetPath {
			continue
		}
		shouldReset := false
		if tc.Kind != kind {
			// Sitting on a fallback physical network -> migrate back to preferred network+node.
			shouldReset = true
		} else {
			// Same physical network: only reset if current node has worse (higher) priority index
			// than recoveredNodeID, or is not in the configured priority list.
			curIdx := -1
			for idx, nid := range info.nodeOrder {
				if nid == tc.NodeID {
					curIdx = idx
					break
				}
			}
			if curIdx == -1 || curIdx > info.recoveredIdx {
				shouldReset = true
			}
		}
		if shouldReset {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	for _, c := range toClose {
		_ = c.Close()
	}
	if len(toClose) > 0 {
		logInfo(fmt.Sprintf("Migrated %d fallback connections back to recovered proxy %s", len(toClose), targetPath))
	}
	return len(toClose)
}

const maxProxyProbeConcurrency = 6

func isInfoPlaceholderNode(cfg ProxyNodeConfig) bool {
	if cfg.Host == "0.0.0.0" ||
		((cfg.Host == "127.0.0.1" || cfg.Host == "::1" || strings.EqualFold(cfg.Host, "localhost")) &&
			(cfg.Port == 53 || cfg.Port == 1 || cfg.Port == 80)) {
		return true
	}
	n := cfg.Name
	for _, kw := range []string{"剩余流量", "流量剩余", "套餐到期", "到期时间", "过期时间", "距离下次重置", "更新订阅", "最新官网", "官网:"} {
		if strings.Contains(n, kw) {
			return true
		}
	}
	return false
}

func (r *Router) ProbeAllConfiguredNodes(physFactory func(NetKind, PhysicalNet) PhysicalDialer) {
	go r.probeNodeSetSync(physFactory, nil)
}

// ProbeSelectedNodes probes only the specified proxy node IDs (e.g., candidates of a single ProxyGroup).
func (r *Router) ProbeSelectedNodes(physFactory func(NetKind, PhysicalNet) PhysicalDialer, nodeIDs []string) {
	if len(nodeIDs) == 0 {
		return
	}
	filter := make(map[string]bool, len(nodeIDs))
	for _, id := range nodeIDs {
		if id != "" {
			filter[id] = true
		}
	}
	if len(filter) == 0 {
		return
	}
	go r.probeNodeSetSync(physFactory, filter)
}

func (r *Router) probeAllConfiguredNodesSync(physFactory func(NetKind, PhysicalNet) PhysicalDialer) {
	r.probeNodeSetSync(physFactory, nil)
}

func (r *Router) probeNodeSetSync(physFactory func(NetKind, PhysicalNet) PhysicalDialer, filterIDs map[string]bool) {
	r.mu.RLock()
	if !r.proxyFeatureEnabled || len(r.nodeConfigs) == 0 {
		r.mu.RUnlock()
		return
	}
	boundPairs := make(map[PathHealthKey]bool)
	for _, rule := range r.rules {
		if rule.WifiOutbound.Type == OutboundTypeProxy {
			for _, nid := range rule.WifiOutbound.NodeIDs {
				if filterIDs == nil || filterIDs[nid] {
					boundPairs[PathHealthKey{Kind: KindWifi, NodeID: nid}] = true
				}
			}
		}
		if rule.CellularOutbound.Type == OutboundTypeProxy {
			for _, nid := range rule.CellularOutbound.NodeIDs {
				if filterIDs == nil || filterIDs[nid] {
					boundPairs[PathHealthKey{Kind: KindCellular, NodeID: nid}] = true
				}
			}
		}
	}

	pairs := make(map[PathHealthKey]bool, len(boundPairs)+len(r.nodeConfigs))
	for pk := range boundPairs {
		pairs[pk] = true
	}
	for nid, cfg := range r.nodeConfigs {
		if filterIDs != nil && !filterIDs[nid] {
			continue
		}
		if isInfoPlaceholderNode(cfg) && !boundPairs[PathHealthKey{Kind: KindWifi, NodeID: nid}] && !boundPairs[PathHealthKey{Kind: KindCellular, NodeID: nid}] {
			continue
		}
		if r.nets.Wifi.Handle != 0 {
			pairs[PathHealthKey{Kind: KindWifi, NodeID: nid}] = true
		} else if r.nets.Cellular.Handle != 0 {
			pairs[PathHealthKey{Kind: KindCellular, NodeID: nid}] = true
		}
	}

	outbounds := make(map[string]Outbound, len(r.outbounds))
	for k, v := range r.outbounds {
		outbounds[k] = v
	}
	nodeCfgs := make(map[string]ProxyNodeConfig, len(r.nodeConfigs))
	for k, v := range r.nodeConfigs {
		nodeCfgs[k] = v
	}
	ns := r.nets
	r.mu.RUnlock()

	physProvider := func(k NetKind) (PhysicalDialer, bool) {
		p, ok := r.PhysicalNetForKind(k)
		if !ok {
			return nil, false
		}
		return physFactory(k, p), true
	}

	// Order bound pairs FIRST so active nodes on HomeScreen update latency + V4/V6 exit IP within ~1-2s.
	orderedPairs := make([]PathHealthKey, 0, len(pairs))
	for pk := range boundPairs {
		if pairs[pk] {
			orderedPairs = append(orderedPairs, pk)
		}
	}
	for pk := range pairs {
		if !boundPairs[pk] {
			orderedPairs = append(orderedPairs, pk)
		}
	}

	sem := make(chan struct{}, maxProxyProbeConcurrency)
	var wg sync.WaitGroup
	for _, pk := range orderedPairs {
		cfg, hasCfg := nodeCfgs[pk.NodeID]
		if !hasCfg {
			continue
		}
		var pn PhysicalNet
		switch pk.Kind {
		case KindWifi:
			pn = ns.Wifi
		case KindCellular:
			pn = ns.Cellular
		}
		if pn.Handle == 0 {
			continue
		}
		isBound := boundPairs[pk]
		warmOb := outbounds["node:"+pk.NodeID]
		if isBound && warmOb == nil {
			continue
		}
		phys := physFactory(pk.Kind, pn)

		wg.Add(1)
		sem <- struct{}{}
		go func(key PathHealthKey, nodeCfg ProxyNodeConfig, bound bool, warm Outbound, p PhysicalDialer) {
			defer wg.Done()
			defer func() { <-sem }()
			if bound {
				r.health.ProbeNode(key.Kind, key.NodeID, p, warm, physProvider, true)
				return
			}
			// Unbound node: probe with an ephemeral Outbound and immediately Close() it so
			// probing large subscriptions never leaves idle Xray-core instances pinned in RAM.
			ephem := buildOutboundFromConfig(nodeCfg)
			if ephem == nil {
				return
			}
			defer func() { _ = ephem.Close() }()
			r.health.ProbeNode(key.Kind, key.NodeID, p, ephem, physProvider, false)
		}(pk, cfg, isBound, warmOb, phys)
	}
	wg.Wait()
}

func (r *Router) ResetByUID(uid int) int {
	var dialsToCancel []context.CancelFunc
	var toClose []io.Closer
	r.mu.Lock()
	r.uidRuleGens[uid]++
	newGen := r.uidRuleGens[uid]
	r.connMu.Lock()
	r.connUidGens[uid] = newGen
	for id, d := range r.inFlightDials {
		if d.UID == uid {
			dialsToCancel = append(dialsToCancel, d.Cancel)
			delete(r.inFlightDials, id)
		}
	}
	for id, tc := range r.conns {
		if tc.UID == uid {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	r.mu.Unlock()
	for _, cancelFn := range dialsToCancel {
		cancelFn()
	}
	for _, c := range toClose {
		_ = c.Close()
	}
	if len(toClose) > 0 || len(dialsToCancel) > 0 {
		logInfo(fmt.Sprintf("Reset %d connections and cancelled %d in-flight dials for uid=%d", len(toClose), len(dialsToCancel), uid))
	}
	return len(toClose)
}

func (r *Router) CloseAllConns() {
	var dialsToCancel []context.CancelFunc
	var toClose []io.Closer
	r.connMu.Lock()
	for id, d := range r.inFlightDials {
		dialsToCancel = append(dialsToCancel, d.Cancel)
		delete(r.inFlightDials, id)
	}
	for id, tc := range r.conns {
		toClose = append(toClose, tc.Closer)
		delete(r.conns, id)
	}
	r.connMu.Unlock()
	for _, cancelFn := range dialsToCancel {
		cancelFn()
	}
	for _, c := range toClose {
		_ = c.Close()
	}
}

func (r *Router) RecordEvent(proto string, uid, policy int, target, result, reason string) {
	ev := RouteEvent{
		Time:   time.Now().UnixMilli(),
		Proto:  proto,
		UID:    uid,
		Policy: policy,
		Target: target,
		Result: result,
		Reason: reason,
	}
	r.eventMu.Lock()
	if len(r.events) >= 80 {
		copy(r.events, r.events[1:])
		r.events[len(r.events)-1] = ev
	} else {
		r.events = append(r.events, ev)
	}
	r.eventMu.Unlock()
}

func (r *Router) AddBytes(kind NetKind, n int64) {
	r.AddBytesForUID(0, kind, n)
}

func (r *Router) AddBytesForUID(uid int, kind NetKind, n int64) {
	if n <= 0 {
		return
	}
	switch kind {
	case KindWifi:
		r.wifiBytes.Add(n)
	case KindCellular:
		r.cellularBytes.Add(n)
	}
	if uid > 0 {
		r.uidStatsMu.Lock()
		st := r.uidStats[uid]
		if st == nil {
			st = &UidTrafficStats{}
			r.uidStats[uid] = st
		}
		if kind == KindWifi {
			st.WifiBytes += n
			if !strings.HasPrefix(st.LastExit, "WIFI") {
				st.LastExit = string(KindWifi)
			}
		} else if kind == KindCellular {
			st.CellularBytes += n
			if !strings.HasPrefix(st.LastExit, "CELLULAR") {
				st.LastExit = string(KindCellular)
			}
		}
		r.uidStatsMu.Unlock()
	}
}

func (r *Router) recordUidExit(uid int, exit string) {
	if uid <= 0 {
		return
	}
	r.uidStatsMu.Lock()
	st := r.uidStats[uid]
	if st == nil {
		st = &UidTrafficStats{}
		r.uidStats[uid] = st
	}
	st.LastExit = exit
	r.uidStatsMu.Unlock()
}

func (r *Router) recordUidBlocked(uid int) {
	if uid <= 0 {
		return
	}
	r.uidStatsMu.Lock()
	st := r.uidStats[uid]
	if st == nil {
		st = &UidTrafficStats{}
		r.uidStats[uid] = st
	}
	st.BlockedFlows++
	if st.LastExit == "" {
		st.LastExit = "DENY"
	}
	r.uidStatsMu.Unlock()
}

func (r *Router) StatsJSON() string {
	r.eventMu.Lock()
	evCopy := make([]RouteEvent, len(r.events))
	copy(evCopy, r.events)
	r.eventMu.Unlock()

	r.uidStatsMu.Lock()
	uidCopy := make(map[string]UidTrafficStats, len(r.uidStats))
	for uid, st := range r.uidStats {
		uidCopy[strconv.Itoa(uid)] = *st
	}
	r.uidStatsMu.Unlock()

	stats := EngineStats{
		Running:       r.running.Load(),
		ActiveTcp:     r.activeTcp.Load(),
		ActiveUdp:     r.activeUdp.Load(),
		WifiBytes:     r.wifiBytes.Load(),
		CellularBytes: r.cellularBytes.Load(),
		BlockedFlows:  r.blockedFlows.Load(),
		UidUnresolved: r.uidUnresolved.Load(),
		DnsWifiCount:  r.dnsWifiCount.Load(),
		DnsCellCount:  r.dnsCellCount.Load(),
		UidStats:      uidCopy,
		NodeHealth:    r.health.Snapshots(),
		RecentEvents:  evCopy,
	}
	b, _ := json.Marshal(stats)
	return string(b)
}
