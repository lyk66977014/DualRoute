package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"slices"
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
	Handle      uint64
	HasV4       bool
	HasV6       bool
	ExplicitDNS bool
	Dns         []string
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
	AutoGroup bool `json:"autoGroup,omitempty"`
	demand    *groupDemand
	Binding   string `json:"binding,omitempty"`
	activity  *atomic.Int64
	boundAt   time.Time
	Type      string   `json:"type,omitempty"`    // "DIRECT" | "PROXY"
	NodeIDs   []string `json:"nodeIds,omitempty"` // ordered primary + backup node IDs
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
	ProxyIPv4Only           bool                     `json:"proxyIPv4Only,omitempty"`
	FallbackWaitSec         int                      `json:"fallbackWaitSec"`
	ProbeEpoch              int64                    `json:"probeEpoch"`
	LanBypass               bool                     `json:"lanBypass"`
	ResetFallbackOnRecovery *bool                    `json:"resetFallbackOnRecovery,omitempty"`
	ProxyFeatureEnabled     bool                     `json:"proxyFeatureEnabled"`
	ExplicitProxyDNS        bool                     `json:"explicitProxyDns,omitempty"`
	ProxyDns                []string                 `json:"proxyDns,omitempty"`
	ProbeURL                string                   `json:"probeUrl,omitempty"`
	ProxyNodes              []ProxyNodeConfig        `json:"proxyNodes,omitempty"`
	Rules                   map[string]AppPolicyRule `json:"rules"`
}

type RouteDecision struct {
	trace          *diagFlow
	statsStack     uint64
	statsPort      int
	statsProto     string
	ProxyIPv4Only  bool
	fallbackDemand *groupDemand
	activity       *atomic.Int64
	revoked        *atomic.Bool
	Allow          bool
	Kind           NetKind
	Handle         uint64
	PhysNet        PhysicalNet
	OutboundID     string
	OutboundGen    uint64
	RuleGen        uint64
	NodeID         string
	PathKey        string
	DnsMode        string
	DnsServer      string
	IsLanBypass    bool
	IsV6           bool
	VirtualDNS     bool
	Reason         string
}

type TrackedConn struct {
	dns         bool
	IsLanBypass bool
	ID          uint64
	StackID     uint64
	UID         int
	RuleGen     uint64
	Handle      uint64
	Kind        NetKind
	Policy      int
	OutboundID  string
	NodeID      string
	PathKey     string
	IsV6        bool
	VirtualDNS  bool
	Closer      io.Closer
}

type inFlightDial struct {
	StackID uint64
	route   routeKey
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
	LastExitAt      int64  `json:"lastExitAt"`
	LastBlockReason string `json:"lastBlockReason"`
	LastBlockProto  string `json:"lastBlockProto"`
	LastBlockIsV6   bool   `json:"lastBlockIsV6"`
	LastBlockPort   int    `json:"lastBlockPort"`
	LastBlockAt     int64  `json:"lastBlockAt"`
	WifiBytes       int64  `json:"wifiBytes"`
	CellularBytes   int64  `json:"cellularBytes"`
	BlockedFlows    int64  `json:"blockedFlows"`
	LastExit        string `json:"lastExit"`
}

type EngineStats struct {
	GroupActivity      map[string]int64               `json:"groupActivity,omitempty"`
	ProxyOutboundCount int                            `json:"proxyOutboundCount"`
	ActiveProbes       int64                          `json:"activeProbes"`
	Running            bool                           `json:"running"`
	ActiveTcp          int64                          `json:"activeTcp"`
	ActiveUdp          int64                          `json:"activeUdp"`
	WifiBytes          int64                          `json:"wifiBytes"`
	CellularBytes      int64                          `json:"cellularBytes"`
	BlockedFlows       int64                          `json:"blockedFlows"`
	UidUnresolved      int64                          `json:"uidUnresolved"`
	DnsWifiCount       int64                          `json:"dnsWifiCount"`
	DnsCellCount       int64                          `json:"dnsCellCount"`
	UidStats           map[string]UidTrafficStats     `json:"uidStats"`
	ManualResults      map[string]ProxyHealthSnapshot `json:"manualResults,omitempty"`
	ProxyExits         map[string]ProxyHealthSnapshot `json:"proxyExits"`
	NodeHealth         map[string]ProxyHealthSnapshot `json:"nodeHealth"`
	RecentEvents       []RouteEvent                   `json:"recentEvents"`
}

type Router struct {
	proxyIPv4Only        bool
	recheckFactory       func(NetKind, PhysicalNet) PhysicalDialer
	groupActivity        map[string]*atomic.Int64
	activeProbes         atomic.Int64
	exitChecks           map[PathHealthKey]*exitCheck
	manualResults        map[string]ProxyHealthSnapshot
	probeEpoch           int64
	probeCancel          context.CancelFunc
	mu                   sync.RWMutex
	nets                 NetworkState
	rules                map[int]AppPolicyRule
	lanBypass            bool
	disableRecoveryReset bool
	proxyFeatureEnabled  bool
	explicitProxyDNS     bool
	proxyDns             []string
	outbounds            map[string]Outbound
	outboundGens         map[string]uint64
	nextOutboundGen      uint64
	uidRuleGens          map[int]uint64
	nodeConfigs          map[string]ProxyNodeConfig

	health *PathHealthMonitor

	tickets        map[routeKey]*atomic.Bool
	connMu         sync.Mutex
	nextConnID     uint64
	conns          map[uint64]*TrackedConn
	nextDialID     uint64
	inFlightDials  map[uint64]*inFlightDial
	connUidGens    map[int]uint64
	retiredThrough uint64 // monotonically increasing TUN IDs, protected by connMu

	statsStack uint64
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
		connUidGens:   make(map[int]uint64), tickets: make(map[routeKey]*atomic.Bool),
		uidStats: make(map[int]*UidTrafficStats),
		events:   make([]RouteEvent, 0, 80),
	}
	r.health = NewPathHealthMonitor(nil, nil)
	r.health.notify = func(k PathHealthKey, e *healthEntry, healthy bool) {
		defer r.syncExits()
		if healthy {
			r.reconcileRoutes(k.Kind, k.NodeID, false, k, e)
			return
		}
		r.mu.Lock()
		if !r.currentHealthLocked(k, e, false) {
			r.mu.Unlock()
			return
		}
		retired := r.retireLocked(func(key routeKey) bool { return key.path == k.PathKey() })
		r.mu.Unlock()
		retired.finish()
		r.reconcileRoutes(k.Kind, "", true, k, e)
	}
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
		r.block(uid, dec, failReason)
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", failReason)
		return nil, false
	}
	if !r.decisionCurrent(uid, dec) {
		r.block(uid, dec, "uid_rule_gen_stale")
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
func (r *Router) BeginFlowDial(parent context.Context, uid, policy int, dec RouteDecision, protoLabel, targetAddr string) (context.Context, uint64, bool) {
	return r.beginStackDial(0, parent, uid, policy, dec, protoLabel, targetAddr)
}
func (r *Router) beginStackDial(stackID uint64,
	parent context.Context,
	uid, policy int,
	dec RouteDecision,
	protoLabel, targetAddr string,
) (context.Context, uint64, bool) {
	r.connMu.Lock()
	if parent.Err() != nil || (stackID != 0 && stackID <= r.retiredThrough) || dec.expired() || dec.RuleGen != r.connUidGens[uid] {
		r.connMu.Unlock()
		r.block(uid, dec, "uid_rule_gen_stale")
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_stale")
		return nil, 0, false
	}
	dialCtx, cancel := context.WithCancel(parent)
	r.nextDialID++
	id := r.nextDialID
	r.inFlightDials[id] = &inFlightDial{StackID: stackID, route: dec.key(uid),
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

// Only a same-session automatic reordering with the same selected node is inert.
// Compare both rankings against one health snapshot without mutating demand.
func (r *Router) sameAutomaticRankingLocked(a, b AppPolicyRule) bool {
	if a.Policy != b.Policy || a.AllowProxyFallback() != b.AllowProxyFallback() {
		return false
	}
	r.health.mu.Lock()
	defer r.health.mu.Unlock()
	same := func(x, y OutboundRef, k NetKind, p PhysicalNet) bool {
		if x.Type != y.Type || x.AutoGroup != y.AutoGroup || x.Binding != y.Binding {
			return false
		}
		if slices.Equal(x.NodeIDs, y.NodeIDs) {
			return true
		}
		if !x.AutoGroup || x.Type != OutboundTypeProxy || !strings.HasPrefix(x.Binding, "group:") {
			return false
		}
		left, right := slices.Clone(x.NodeIDs), slices.Clone(y.NodeIDs)
		slices.Sort(left)
		slices.Sort(right)
		first := func(ids []string) string {
			for _, id := range ids {
				if r.outbounds["node:"+id] != nil && r.proxyReachableLocked(r.nodeConfigs[id].Host, p) && r.health.isHealthyLocked(k, id) {
					return id
				}
			}
			return ""
		}
		return slices.Equal(left, right) && first(x.NodeIDs) == first(y.NodeIDs)
	}
	return same(a.WifiOutbound, b.WifiOutbound, KindWifi, r.nets.Wifi) && same(a.CellularOutbound, b.CellularOutbound, KindCellular, r.nets.Cellular)
}

func appPolicyRuleEqual(a, b AppPolicyRule) bool {
	if a.WifiOutbound.AutoGroup != b.WifiOutbound.AutoGroup || a.CellularOutbound.AutoGroup != b.CellularOutbound.AutoGroup || a.WifiOutbound.Binding != b.WifiOutbound.Binding || a.CellularOutbound.Binding != b.CellularOutbound.Binding || a.Policy != b.Policy || a.AllowProxyFallback() != b.AllowProxyFallback() {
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

// Filter a copy, never the network shared by direct and proxy traffic.
func proxyTransport(n PhysicalNet, only4 bool) PhysicalNet {
	if only4 {
		n.HasV6 = false
	}
	return n
}

func (r *Router) proxyReachableLocked(host string, n PhysicalNet) bool {
	p := proxyTransport(n, r.proxyIPv4Only)
	return physHasAnyIP(p) && proxyReachable(host, p)
}

func (r *Router) proxyNetForKind(kind NetKind) (PhysicalNet, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	switch kind {
	case KindWifi:
		p := proxyTransport(r.nets.Wifi, r.proxyIPv4Only)
		return p, physHasAnyIP(p)
	case KindCellular:
		p := proxyTransport(r.nets.Cellular, r.proxyIPv4Only)
		return p, physHasAnyIP(p)
	case KindOther:
		p := proxyTransport(r.nets.Other, r.proxyIPv4Only)
		return p, physHasAnyIP(p)
	default:
		return PhysicalNet{}, false
	}
}

// Reject unknown security options before an outbound can open a socket.
func validProxySecurity(cfg ProxyNodeConfig) bool {
	sec := strings.ToLower(strings.TrimSpace(cfg.Security))
	switch strings.ToLower(cfg.Protocol) {
	case "https":
		return sec == "" || sec == "tls"
	case "http":
		return sec == "" || sec == "none" || sec == "tls"
	case "socks5":
		return sec == "" || sec == "none"
	case "hysteria2", "hy2":
		return sec == "" || sec == "tls" || sec == "none" // always TLS internally
	default:
		return sec == "" || sec == "none" || sec == "tls" || sec == "reality"
	}
}

func buildOutboundFromConfig(cfg ProxyNodeConfig) Outbound {
	if !validProxySecurity(cfg) {
		return nil
	}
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
	mask := func(p PhysicalNet) PhysicalNet { return proxyTransport(p, r.proxyIPv4Only) }
	if linkChanged(mask(r.nets.Wifi), mask(ns.Wifi)) || linkChanged(mask(r.nets.Cellular), mask(ns.Cellular)) {
		if r.probeCancel != nil {
			r.probeCancel()
		}
		r.manualResults = nil
		r.resetNetworksLocked(r.nets, ns)
		defer r.syncExits()
	}
	old := r.nets
	r.nets = ns
	var retired retirements
	var releases []func()
	if lostCapability(old.Wifi, ns.Wifi) || lostCapability(old.Cellular, ns.Cellular) || lostCapability(old.Other, ns.Other) {
		retired = r.retireLocked(func(k routeKey) bool {
			switch k.kind {
			case KindWifi:
				return invalidPath(k, r.nodeConfigs[k.node].Host, proxyTransport(old.Wifi, k.node != "" && r.proxyIPv4Only), proxyTransport(ns.Wifi, k.node != "" && r.proxyIPv4Only))
			case KindCellular:
				return invalidPath(k, r.nodeConfigs[k.node].Host, proxyTransport(old.Cellular, k.node != "" && r.proxyIPv4Only), proxyTransport(ns.Cellular, k.node != "" && r.proxyIPv4Only))
			case KindOther:
				return invalidPath(k, r.nodeConfigs[k.node].Host, proxyTransport(old.Other, k.node != "" && r.proxyIPv4Only), proxyTransport(ns.Other, k.node != "" && r.proxyIPv4Only))
			}
			return false
		})
		releases = r.updateInstancesLocked()
	}
	r.mu.Unlock()
	retired.finish()
	for _, release := range releases {
		release()
	}
	// Enforce hard limits immediately. Voluntary return to an available
	// preferred network still waits for the Android stabilization callback.
	if linkChanged(old.Wifi, ns.Wifi) && physHasAnyIP(ns.Wifi) {
		r.resetDisallowedFallback(KindWifi)
	}
	if linkChanged(old.Cellular, ns.Cellular) && physHasAnyIP(ns.Cellular) {
		r.resetDisallowedFallback(KindCellular)
	}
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
		familyChanged := r.proxyIPv4Only != env.ProxyIPv4Only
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
				if prevCfg, ok := prevCfgs[cfg.ID]; ok && !familyChanged && prevCfg == cfg {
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
		proxyDnsChanged := r.explicitProxyDNS != env.ExplicitProxyDNS || r.proxyIPv4Only != env.ProxyIPv4Only || !stringSlicesEqual(oldProxyDns, env.ProxyDns)
		lanBypassChanged := oldLanBypass != env.LanBypass
		proxyToggled := oldProxyEnabled != env.ProxyFeatureEnabled

		changedUIDs := make(map[int]bool)
		for uid, oldR := range oldRules {
			newR, stillExists := parsed[uid]
			if !stillExists || (!appPolicyRuleEqual(oldR, newR) && (env.ProbeEpoch == 0 || env.ProbeEpoch != r.probeEpoch || !r.sameAutomaticRankingLocked(oldR, newR))) ||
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

		r.bindSlotsLocked(parsed, oldRules, changedNodes)
		defer r.syncExits()
		sameEpoch := !familyChanged && env.ProbeEpoch != 0 && env.ProbeEpoch == r.probeEpoch
		r.setProbeEpochLocked(env.ProbeEpoch)
		r.rules = parsed
		r.lanBypass = env.LanBypass
		r.disableRecoveryReset = env.ResetFallbackOnRecovery != nil && !*env.ResetFallbackOnRecovery
		r.proxyFeatureEnabled = env.ProxyFeatureEnabled
		r.proxyIPv4Only = env.ProxyIPv4Only
		r.explicitProxyDNS = env.ExplicitProxyDNS
		r.proxyDns = append([]string(nil), env.ProxyDns...)
		r.outbounds = newOutbounds
		r.outboundGens = newOutboundGens
		r.nodeConfigs = newNodeCfgs
		releases := r.updateInstancesLocked()

		var dialsToCancel []context.CancelFunc
		var connsToClose []io.Closer
		if len(changedUIDs) > 0 {
			r.connMu.Lock()
			r.clearTicketsLocked(changedUIDs)
			for uid := range changedUIDs {
				r.uidRuleGens[uid]++
				r.uidStatsMu.Lock()
				delete(r.uidStats, uid)
				r.uidStatsMu.Unlock()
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
		r.health.mu.Lock()
		r.health.proxyIPv4Only = env.ProxyIPv4Only
		r.health.probeAddressBlocked = env.ProxyIPv4Only && ipv6ProbeAddress(env.ProbeURL)
		r.health.fallbackWait = time.Duration(max(0, min(86400, env.FallbackWaitSec))) * time.Second
		r.health.mu.Unlock()
		SetProbeURL(env.ProbeURL)
		if !env.ProxyFeatureEnabled {
			r.health.StopAll()
		} else {
			paths := boundPaths(parsed)
			if familyChanged {
				r.health.StopAll()
			}
			r.health.pruneBindings(paths, activeNodeIDs, prevCfgs, newNodeCfgs, sameEpoch)
			r.health.mu.Lock()
			r.markMissingFamiliesLocked(r.nets, paths)
			r.health.configureGroupsLocked(parsed, r.outbounds, r.nodeConfigs)
			r.health.mu.Unlock()
		}
		r.mu.Unlock()

		for _, cancelFn := range dialsToCancel {
			cancelFn()
		}
		for _, c := range connsToClose {
			_ = c.Close()
		}

		for _, release := range releases {
			release()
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

		if env.ProxyFeatureEnabled {
			paths := boundPaths(parsed)

			for _, ob := range newOutbounds {
				if owned, ok := ob.(interface{ releaseUnusedPaths(map[PathHealthKey]bool) }); ok {
					owned.releaseUnusedPaths(paths)
				}
			}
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
	r.disableRecoveryReset = false
	r.setProbeEpochLocked(0)
	r.groupActivity = nil
	r.proxyFeatureEnabled = false
	r.outbounds = map[string]Outbound{OutboundIDDirect: defaultDirectOutbound}
	r.outboundGens = make(map[string]uint64)
	r.nodeConfigs = make(map[string]ProxyNodeConfig)
	var dialsToCancel []context.CancelFunc
	var connsToClose []io.Closer
	if len(changedUIDs) > 0 {
		r.connMu.Lock()
		r.clearTicketsLocked(changedUIDs)
		for uid := range changedUIDs {
			r.uidRuleGens[uid]++
			r.uidStatsMu.Lock()
			delete(r.uidStats, uid)
			r.uidStatsMu.Unlock()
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

func configuredDNS(servers []string, want6, v4, v6 bool) string {
	var alternate string
	for _, s := range servers {
		ip := net.ParseIP(s)
		if ip == nil {
			continue
		}
		six := ip.To4() == nil
		if (six && !v6) || (!six && !v4) {
			continue
		}
		if six == want6 {
			return s
		}
		if alternate == "" {
			alternate = s
		}
	}
	return alternate
}

func pickDns(n PhysicalNet, kind NetKind, isV6 bool) string {
	if n.ExplicitDNS {
		return configuredDNS(n.Dns, isV6, n.HasV4, n.HasV6)
	}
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
	familyRestricted bool // A denied proxy transport cannot authorize direct egress on OTHER.
	ok               bool
	decision         RouteDecision
	proxyFailed      bool
	physUp           bool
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
	useProxy := outRef.Type == OutboundTypeProxy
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
	if !proxyEnabled {
		return slotEval{proxyFailed: true, physUp: true}
	}
	if directReason != "" && outRef.demand != nil {
		r.health.noteDemand(outRef.demand)
	}
	restricted, eligible := false, false
	for _, nodeID := range outRef.NodeIDs {
		if (r.proxyIPv4Only && !phys.HasV4) || proxyRestricted(r.nodeConfigs[nodeID].Host, r.proxyIPv4Only) {
			restricted = true
			continue
		}
		eligible = true
		obID := "node:" + nodeID
		if outbounds[obID] == nil || !r.proxyReachableLocked(r.nodeConfigs[nodeID].Host, phys) {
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
	if restricted && !eligible {
		return slotEval{physUp: true, familyRestricted: true}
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
//  1. A PROXY-bound slot NEVER silently downgrades to DIRECT on the same physical network.
//  2. When a preferred physical network IS UP (single-stack IPv4 or IPv6), an unsupported IP family
//     NEVER leaks/falls back to the secondary physical network (e.g., IPv6 on IPv4-only roaming SIM
//     must NEVER fall back to domestic dual-stack Wi-Fi).
func (r *Router) DecideForFlow(uid int, dstIP net.IP, dstPort int, isV6 bool) (int, RouteDecision) {
	return r.decidePacket(0, "", uid, dstIP, dstPort, isV6)
}

func (r *Router) decidePacket(stack uint64, proto string, uid int, dstIP net.IP, dstPort int, isV6 bool) (policy int, dec RouteDecision) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	defer func() {
		dec.statsStack, dec.statsPort, dec.statsProto, dec.IsV6 = stack, dstPort, proto, isV6
		if m := activeDiag(); m != nil {
			dec.trace = m.decision(uid, policy, proto, dstIP, dstPort, isV6, r.rules[uid], r.nets, dec, r.proxyIPv4Only)
		}
		if !dec.Allow {
			r.blockLocked(uid, dec, dec.Reason)
		}
	}()

	if uid <= 0 {
		r.uidUnresolved.Add(1)
		return -1, RouteDecision{Allow: false, Kind: KindNone, Reason: "uid_unresolved_fail_closed"}
	}

	rule, found := r.rules[uid]
	ruleGen := r.uidRuleGens[uid]
	ns := r.nets
	lanBypass := r.lanBypass
	proxyEnabled := r.proxyFeatureEnabled
	proxyDns := r.proxyDns
	outbounds := r.outbounds
	outboundGens := r.outboundGens

	if !found {
		return -1, RouteDecision{Allow: false, Kind: KindNone, RuleGen: ruleGen, Reason: "unmanaged_uid_in_tun_fail_closed"}
	}

	policy, dec = r.decideForFlowWithSnapshot(uid, rule, ns, lanBypass, proxyEnabled, proxyDns, outbounds, outboundGens, dstIP, dstPort, isV6)
	if r.proxyIPv4Only && dec.Allow && dec.DnsMode == DnsOverProxy {
		dec.ProxyIPv4Only = true
		dec.PhysNet = proxyTransport(dec.PhysNet, true)
		// Decide on the configured path first: rejecting a destination must never
		// be interpreted as proxy failure or permission to try another network.
		if isV6 && dstPort != 53 {
			return policy, RouteDecision{RuleGen: ruleGen, Reason: "proxy_ipv6_target_disabled"}
		}
		if dstPort == 53 {
			// A virtual IPv6 resolver can still carry queries to the IPv4 proxy DNS.
			// Never substitute a public resolver for an explicit IPv6-only list.
			dec.DnsServer = ""
			if len(proxyDns) == 0 && !r.explicitProxyDNS {
				dec.DnsServer = pickProxyDns(nil, false)
			}
			for _, server := range proxyDns {
				if net.ParseIP(server).To4() != nil {
					dec.DnsServer = server
					break
				}
			}
			if dec.DnsServer == "" {
				return policy, RouteDecision{RuleGen: ruleGen, Reason: "proxy_dns_no_ipv4"}
			}
		}
	}
	if dec.Allow && dstPort == 53 {
		if dec.DnsMode == DnsOverProxy && r.explicitProxyDNS {
			// A remote resolver is reached inside the tunnel, independent of the outer IP.
			dec.DnsServer = configuredDNS(proxyDns, isV6, true, !r.proxyIPv4Only)
		}
		if dec.DnsServer == "" {
			return policy, RouteDecision{RuleGen: ruleGen, Reason: "configured_dns_unavailable"}
		}
	}
	dec.RuleGen = ruleGen
	dec.IsV6 = isV6
	dec.VirtualDNS = isVirtualTunDns(dstIP, dstPort)
	if dec.Allow {
		r.issueTicket(uid, &dec)
		if !dec.IsLanBypass {
			if policy == PolicyWifiFirst && dec.Kind != KindWifi {
				dec.fallbackDemand = rule.WifiOutbound.demand
			}
			if policy == PolicyCellularFirst && dec.Kind != KindCellular {
				dec.fallbackDemand = rule.CellularOutbound.demand
			}
		}
		if dec.NodeID != "" {
			switch dec.Kind {
			case KindWifi:
				dec.activity = rule.WifiOutbound.activity
			case KindCellular:
				dec.activity = rule.CellularOutbound.activity
			}
			if dec.activity != nil {
				dec.activity.Add(1)
			}
		}
	}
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

	// Optional LAN bypass: strictly ONLY for policies that permit Wi-Fi, NEVER for BLOCK_ALL or CELLULAR_ONLY.
	if !virtualDns && dstPort != 53 && dstPort != 853 && lanBypass && dstIP != nil && isLanIP(dstIP) && wifiFamilyOK {
		switch policy {
		case PolicyWifiOnly, PolicyWifiFirst, PolicyCellularFirst, PolicySystemDefault:
			return policy, allowDirectDecision(KindWifi, ns.Wifi, isV6, "lan_bypass_wifi", true)
		}
	}

	switch policy {
	case PolicyBlockAll:
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "policy_block_all"}

	case PolicyWifiOnly:
		w := r.evalSlot(KindWifi, ns.Wifi, rule.WifiOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "wifi_only", "wifi_only_proxy")
		if w.ok {
			return policy, w.decision
		}
		reason := "wifi_only_unavailable"
		if w.proxyFailed {
			reason = "wifi_proxy_unavailable"
		}
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: reason}

	case PolicyCellularOnly:
		c := r.evalSlot(KindCellular, ns.Cellular, rule.CellularOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "cellular_only", "cellular_only_proxy")
		if c.ok {
			return policy, c.decision
		}
		reason := "cellular_only_unavailable"
		if c.proxyFailed {
			reason = "cellular_proxy_unavailable"
		}
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: reason}

	case PolicyWifiFirst:
		w := r.evalSlot(KindWifi, ns.Wifi, rule.WifiOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "wifi_first_primary", "wifi_first_proxy")
		if w.ok {
			return policy, w.decision
		}
		if w.physUp && !w.proxyFailed {
			// Primary Wi-Fi is UP (single-stack); reject unsupported IP family fast instead of leaking to roaming Cellular!
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "wifi_first_family_unsupported"}
		}
		if w.proxyFailed && w.physUp && !rule.AllowProxyFallback() {
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "wifi_proxy_failed_no_fallback"}
		}
		if w.proxyFailed && w.physUp && r.waiting(KindWifi, rule.WifiOutbound, outbounds) {
			return policy, RouteDecision{Kind: KindNone, Reason: "proxy_fallback_wait"}
		}
		fbDirectReason := "wifi_first_fallback_cell"
		fbProxyReason := "wifi_first_fallback_cell_proxy"
		if w.proxyFailed {
			fbDirectReason = "wifi_first_proxy_fallback_cell"
			fbProxyReason = "wifi_first_proxy_fallback_cell_proxy"
		}
		c := r.evalSlot(KindCellular, ns.Cellular, rule.CellularOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, fbDirectReason, fbProxyReason)
		if c.ok {
			return policy, c.decision
		}
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "wifi_first_no_network"}

	case PolicyCellularFirst:
		c := r.evalSlot(KindCellular, ns.Cellular, rule.CellularOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, "cell_first_primary", "cell_first_proxy")
		if c.ok {
			return policy, c.decision
		}
		if c.physUp && !c.proxyFailed {
			// Primary Cellular is UP (e.g., IPv4-only roaming SIM); reject IPv6 fast so Happy Eyeballs
			// uses IPv4 on Cellular immediately instead of leaking IPv6 to domestic Wi-Fi!
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "cell_first_family_unsupported"}
		}
		if c.proxyFailed && c.physUp && !rule.AllowProxyFallback() {
			return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "cell_proxy_failed_no_fallback"}
		}
		if c.proxyFailed && c.physUp && r.waiting(KindCellular, rule.CellularOutbound, outbounds) {
			return policy, RouteDecision{Kind: KindNone, Reason: "proxy_fallback_wait"}
		}
		fbDirectReason := "cell_first_fallback_wifi"
		fbProxyReason := "cell_first_fallback_wifi_proxy"
		if c.proxyFailed {
			fbDirectReason = "cell_first_proxy_fallback_wifi"
			fbProxyReason = "cell_first_proxy_fallback_wifi_proxy"
		}
		w := r.evalSlot(KindWifi, ns.Wifi, rule.WifiOutbound, isV6, virtualDns, proxyEnabled, proxyDns, outbounds, outboundGens, fbDirectReason, fbProxyReason)
		if w.ok {
			return policy, w.decision
		}
		return policy, RouteDecision{Allow: false, Kind: KindNone, Reason: "cell_first_no_network"}

	default:
		if wifiFamilyOK {
			return policy, allowDirectDecision(KindWifi, ns.Wifi, isV6, "default_shared_uid_wifi", false)
		}
		if (virtualDns && physHasAnyIP(ns.Cellular)) || supportsFamily(ns.Cellular, isV6) {
			return policy, allowDirectDecision(KindCellular, ns.Cellular, isV6, "default_shared_uid_cell", false)
		}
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
	if stackID != 0 && stackID <= r.retiredThrough {
		r.connMu.Unlock()
		if closer != nil {
			_ = closer.Close()
		}
		return 0
	}
	r.nextConnID++
	id := r.nextConnID
	r.conns[id] = &TrackedConn{IsLanBypass: dec.IsLanBypass,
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
		IsV6:       dec.IsV6,
		VirtualDNS: dec.VirtualDNS,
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
	if (stackID != 0 && stackID <= r.retiredThrough) || dec.expired() || dec.RuleGen != r.connUidGens[uid] {
		r.connMu.Unlock()
		if closer != nil {
			_ = closer.Close()
		}
		r.block(uid, dec, "uid_rule_gen_stale_post_dial")
		r.RecordEvent(protoLabel, uid, policy, targetAddr, "DENY", "uid_rule_gen_stale_post_dial")
		return 0, false
	}
	r.nextConnID++
	id := r.nextConnID
	r.conns[id] = &TrackedConn{dns: protoLabel == "DNS", IsLanBypass: dec.IsLanBypass,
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
		IsV6:       dec.IsV6,
		VirtualDNS: dec.VirtualDNS,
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
	var cancels []context.CancelFunc
	r.connMu.Lock()
	r.retiredThrough = max(r.retiredThrough, stackID)
	for id, d := range r.inFlightDials {
		if d.StackID == stackID {
			cancels = append(cancels, d.Cancel)
			delete(r.inFlightDials, id)
		}
	}
	for id, tc := range r.conns {
		if tc.StackID == stackID {
			toClose = append(toClose, tc.Closer)
			delete(r.conns, id)
		}
	}
	r.connMu.Unlock()
	for _, cancel := range cancels {
		cancel()
	}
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
	r.mu.Lock()
	retired := r.retireLocked(func(k routeKey) bool { return k.handle == oldHandle })
	r.mu.Unlock()
	return retired.finish()
}

func (r *Router) ResetByPath(pathKey string) int {
	if pathKey == "" {
		return 0
	}
	r.mu.Lock()
	retired := r.retireLocked(func(k routeKey) bool { return k.path == pathKey })
	r.mu.Unlock()
	return retired.finish()
}

func (r *Router) ResetFallbackForRecoveredKind(kind NetKind) int {
	return r.resetRecoveredConnections(kind, "")
}

// ResetConnectionsForNodeRecovery also handles lower-priority nodes on the same physical network.
func (r *Router) ResetConnectionsForNodeRecovery(kind NetKind, nodeID string) int {
	if nodeID == "" {
		return 0
	}
	return r.resetRecoveredConnections(kind, nodeID)
}

func (r *Router) resetDisallowedFallback(kind NetKind) int {
	return r.reconcileRoutes(kind, "", true, PathHealthKey{}, nil)
}
func (r *Router) resetRecoveredConnections(kind NetKind, nodeID string) int {
	return r.reconcileRoutes(kind, nodeID, false, PathHealthKey{}, nil)
}
func (r *Router) currentHealthLocked(k PathHealthKey, e *healthEntry, healthy bool) bool {
	r.health.mu.Lock()
	defer r.health.mu.Unlock()
	return r.health.entries[k] == e && ((healthy && e.state == HealthHealthy) || (!healthy && e.state == HealthUnhealthy))
}

func (r *Router) reconcileRoutes(kind NetKind, nodeID string, onlyIllegal bool, key PathHealthKey, expected *healthEntry) int {
	r.mu.Lock()
	if expected != nil && !r.currentHealthLocked(key, expected, !onlyIllegal) {
		r.mu.Unlock()
		return 0
	}
	if nodeID != "" && (r.disableRecoveryReset || !r.proxyFeatureEnabled) {
		r.mu.Unlock()
		return 0
	}
	var phys PhysicalNet
	var priorityPolicy, onlyPolicy int
	switch kind {
	case KindWifi:
		phys, priorityPolicy, onlyPolicy = r.nets.Wifi, PolicyWifiFirst, PolicyWifiOnly
	case KindCellular:
		phys, priorityPolicy, onlyPolicy = r.nets.Cellular, PolicyCellularFirst, PolicyCellularOnly
	default:
		r.mu.Unlock()
		return 0
	}
	if !physHasAnyIP(phys) || (nodeID != "" && (r.outbounds["node:"+nodeID] == nil || !r.health.IsHealthy(kind, nodeID))) {
		r.mu.Unlock()
		return 0
	}

	retired := r.retireMatchingLocked(func(k routeKey, established bool) bool {
		rule, ok := r.rules[k.uid]
		if !ok || k.gen != r.uidRuleGens[k.uid] || k.lan || (rule.Policy != priorityPolicy && (nodeID == "" || rule.Policy != onlyPolicy)) {
			return false
		}
		ref := rule.WifiOutbound
		if kind == KindCellular {
			ref = rule.CellularOutbound
		}
		if nodeID == "" {
			if k.kind == kind {
				return false
			}
			preferred := r.evalSlot(kind, phys, ref, k.v6, k.virtual, r.proxyFeatureEnabled, r.proxyDns, r.outbounds, r.outboundGens, "", "")
			if preferred.ok {
				return !onlyIllegal && !r.disableRecoveryReset
			}
			// The recovery preference never authorizes a now-forbidden fallback.
			if !preferred.physUp {
				return false
			}
			if !preferred.proxyFailed || !rule.AllowProxyFallback() {
				return true
			}
			if !r.waiting(kind, ref, r.outbounds) {
				return false
			}
			// Only grandfather registered data flows during validation of a real path.
			return !established || !slices.ContainsFunc(ref.NodeIDs, func(id string) bool {
				return r.outbounds["node:"+id] != nil && r.proxyReachableLocked(r.nodeConfigs[id].Host, phys)
			})
		}
		recovered := slices.Index(ref.NodeIDs, nodeID)
		if ref.Type != OutboundTypeProxy || recovered < 0 {
			return false
		}
		current := slices.Index(ref.NodeIDs, k.node)
		return k.kind != kind || current < 0 || current > recovered
	})
	r.mu.Unlock()
	return retired.finish()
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

func (r *Router) ResetByUID(uid int) int {
	var dialsToCancel []context.CancelFunc
	var toClose []io.Closer
	r.mu.Lock()
	r.uidRuleGens[uid]++
	r.uidStatsMu.Lock()
	delete(r.uidStats, uid)
	r.uidStatsMu.Unlock()
	newGen := r.uidRuleGens[uid]
	r.connMu.Lock()
	r.clearTicketsLocked(map[int]bool{uid: true})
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
	r.clearTicketsLocked(nil)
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
		} else if kind == KindCellular {
			st.CellularBytes += n
		}
		r.uidStatsMu.Unlock()
	}
}

// Lock order: router, then stats. Late completions from retired rules/stacks
// cannot repopulate a replacement session. No endpoint addresses are retained.
func (r *Router) resetSession(stack uint64) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.uidStatsMu.Lock()
	defer r.uidStatsMu.Unlock()
	r.statsStack = stack
	clear(r.uidStats)
	r.uidUnresolved.Store(0)
	r.blockedFlows.Store(0)
	r.wifiBytes.Store(0)
	r.cellularBytes.Store(0)
	r.dnsWifiCount.Store(0)
	r.dnsCellCount.Store(0)
}
func (r *Router) transfer(uid int, d RouteDecision, n int, firstReply bool) {
	if n <= 0 || d.expired() {
		return
	}
	// If a fallback wait elapsed without a network callback, the first response
	// on that path is also evidence to recompute the current exit.
	refresh := false
	defer func() {
		if refresh {
			r.syncExits()
		}
	}()
	r.mu.RLock()
	defer r.mu.RUnlock()
	if d.statsStack != r.statsStack || d.RuleGen != r.uidRuleGens[uid] || d.expired() {
		return
	}
	r.AddBytesForUID(uid, d.Kind, int64(n))
	if firstReply && uid > 0 {
		r.uidStatsMu.Lock()
		st := r.uidStats[uid]
		if d.NodeID != "" && r.running.Load() && r.exitChecks[PathHealthKey{d.Kind, d.NodeID}] == nil && d.fallbackDemand != nil {
			refresh = true
		}
		st.LastExit = d.exitLabel()
		st.LastExitAt = time.Now().UnixMilli()
		r.uidStatsMu.Unlock()
	}
}
func (r *Router) block(uid int, d RouteDecision, reason string) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if d.RuleGen == r.uidRuleGens[uid] {
		r.blockLocked(uid, d, reason)
	}
}
func (r *Router) blockLocked(uid int, d RouteDecision, reason string) {
	if d.statsStack != r.statsStack {
		return
	}
	r.blockedFlows.Add(1)
	if uid <= 0 {
		return
	}
	r.uidStatsMu.Lock()
	defer r.uidStatsMu.Unlock()
	st := r.uidStats[uid]
	if st == nil {
		st = &UidTrafficStats{}
		r.uidStats[uid] = st
	}
	st.BlockedFlows++
	st.LastBlockReason, st.LastBlockProto, st.LastBlockIsV6, st.LastBlockPort, st.LastBlockAt = reason, d.statsProto, d.IsV6, d.statsPort, time.Now().UnixMilli()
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

	r.mu.RLock()
	measured := r.manualResults
	live := r.health.Snapshots()
	exits := make(map[string]ProxyHealthSnapshot, len(r.exitChecks))
	r.mergeExitsLocked(exits)
	count := len(r.nodeConfigs)
	activity := make(map[string]int64, len(r.groupActivity))
	for key, counter := range r.groupActivity {
		activity[key] = counter.Load()
	}
	r.mu.RUnlock()
	stats := EngineStats{GroupActivity: activity, ManualResults: measured,
		ProxyOutboundCount: count,
		ActiveProbes:       r.activeProbes.Load(),
		Running:            r.running.Load(),
		ActiveTcp:          r.activeTcp.Load(),
		ActiveUdp:          r.activeUdp.Load(),
		WifiBytes:          r.wifiBytes.Load(),
		CellularBytes:      r.cellularBytes.Load(),
		BlockedFlows:       r.blockedFlows.Load(),
		UidUnresolved:      r.uidUnresolved.Load(),
		DnsWifiCount:       r.dnsWifiCount.Load(),
		DnsCellCount:       r.dnsCellCount.Load(),
		UidStats:           uidCopy,
		NodeHealth:         live, ProxyExits: exits,
		RecentEvents: evCopy,
	}
	b, _ := json.Marshal(stats)
	return string(b)
}
