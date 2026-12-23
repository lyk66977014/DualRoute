//go:build !with_xray

package main

func buildXrayOutbound(cfg ProxyNodeConfig) Outbound {
	logWarn("Xray-core not compiled in this build (missing -tags with_xray); ignoring protocol=" + cfg.Protocol)
	return nil
}
