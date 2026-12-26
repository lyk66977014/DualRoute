//go:build android

package main

/*
#include <stdint.h>
*/
import "C"

import (
	"encoding/json"
	"runtime/debug"
	"sync"
)

func init() {
	// Guard Android VpnService (especially HyperOS LMK) against Go heap spikes during heavy traffic or bulk probes.
	debug.SetMemoryLimit(64 << 20)
}

var (
	engineMu  sync.Mutex
	globalRt  = func() *Router { r := NewRouter(); r.recheckFactory = newAndroidPhysicalDialer; return r }()
	globalTun *TunStack
)

//export goStartEngine
func goStartEngine(tunFd C.int, mtu C.int) C.int {
	diagMark("start_request")
	engineMu.Lock()
	oldTun := globalTun
	ts, err := StartTunStack(globalRt, int(tunFd), int(mtu))
	if err != nil {
		// Android has already handed over routes to the new TUN when rebuilding; tear down the
		// obsolete stack cleanly so no stale goroutines or old dup FDs remain leaked.
		globalTun = nil
		engineMu.Unlock()
		if oldTun != nil {
			oldTun.Stop()
		}
		logWarn("StartTunStack failed: " + err.Error())
		diagMark("tun_failed")
		return -1
	}
	diagMark("tun_ready")
	globalTun = ts
	engineMu.Unlock()

	if oldTun != nil {
		oldTun.StopForHandover()
	}
	return 0
}

//export goStopEngine
func goStopEngine() {
	diagMark("stop_request")
	engineMu.Lock()
	ts := globalTun
	globalTun = nil
	engineMu.Unlock()

	if ts != nil {
		ts.Stop()
		diagMark("tun_stopped")
	}
}

func decodeLinkDNS(raw string, p *PhysicalNet) {
	var cfg struct {
		Explicit bool
		Servers  []string
	}
	if json.Unmarshal([]byte(raw), &cfg) == nil {
		p.Dns, p.ExplicitDNS = cfg.Servers, cfg.Explicit
	} else if json.Unmarshal([]byte(raw), &p.Dns) != nil {
		p.ExplicitDNS = true
		p.Dns = nil
	}
}

//export goUpdateNetworks
func goUpdateNetworks(
	wifiHandle C.uint64_t, wifiV4 C.int, wifiV6 C.int, wifiDnsJson *C.char,
	cellHandle C.uint64_t, cellV4 C.int, cellV6 C.int, cellDnsJson *C.char,
	otherHandle C.uint64_t, otherV4 C.int, otherV6 C.int,
) {
	ns := NetworkState{
		Wifi: PhysicalNet{
			Handle: uint64(wifiHandle),
			HasV4:  wifiV4 != 0,
			HasV6:  wifiV6 != 0,
		},
		Cellular: PhysicalNet{
			Handle: uint64(cellHandle),
			HasV4:  cellV4 != 0,
			HasV6:  cellV6 != 0,
		},
		Other: PhysicalNet{
			Handle: uint64(otherHandle),
			HasV4:  otherV4 != 0,
			HasV6:  otherV6 != 0,
		},
	}
	decodeLinkDNS(C.GoString(wifiDnsJson), &ns.Wifi)
	decodeLinkDNS(C.GoString(cellDnsJson), &ns.Cellular)
	globalRt.UpdateNetworks(ns)
	diagMark("networks")
}

//export goUpdatePolicies
func goUpdatePolicies(policiesJson *C.char) {
	globalRt.UpdatePoliciesJSON(C.GoString(policiesJson))
	diagMark("policies")
}

//export goResetConnectionsForNetwork
func goResetConnectionsForNetwork(oldHandle C.uint64_t) {
	globalRt.ResetByNetwork(uint64(oldHandle))
	diagMark("reset_network")
}

//export goResetConnectionsForUid
func goResetConnectionsForUid(uid C.int) {
	globalRt.ResetByUID(int(uid))
	diagMark("reset_uid")
}

//export goResetFallbackForRecoveredKind
func goResetFallbackForRecoveredKind(kind *C.char) {
	globalRt.ResetFallbackForRecoveredKind(NetKind(C.GoString(kind)))
}

//export goProbeCatalog
func goProbeCatalog(payload *C.char) {
	var req catalogProbe
	if json.Unmarshal([]byte(C.GoString(payload)), &req) == nil {
		globalRt.probeCatalog(req, newAndroidPhysicalDialer)
	}
}

//export goGetStatsJson
func goGetStatsJson() *C.char {
	return C.CString(jniSafeJSON(globalRt.StatsJSON()))
}

func main() {}

//export goDiagnostic
func goDiagnostic(cmd C.int) *C.char { return C.CString(jniSafeJSON(diagCommand(int(cmd)))) }
