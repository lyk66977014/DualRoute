//go:build android

package main

/*
#cgo android LDFLAGS: -landroid -llog
#include "jni_bridge.h"
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"fmt"
	"net"
	"strings"
	"syscall"
	"unsafe"
)

// Android VPN default TCP send buffer is ~110 KB, capping uploads on high-BDP links.
const tcpSendBuf = 4 << 20

func logInfo(msg string) {
	cs := C.CString(msg)
	C.dr_log_info(cs)
	C.free(unsafe.Pointer(cs))
}

func logWarn(msg string) {
	cs := C.CString(msg)
	C.dr_log_warn(cs)
	C.free(unsafe.Pointer(cs))
}

func protectFd(fd int) bool {
	return C.dr_protect_fd(C.int(fd)) != 0
}

func resolveOwnerUid(proto int, srcIP string, srcPort int, dstIP string, dstPort int) int {
	cSrc := C.CString(srcIP)
	cDst := C.CString(dstIP)
	uid := int(C.dr_resolve_owner_uid(C.int(proto), cSrc, C.int(srcPort), cDst, C.int(dstPort)))
	C.free(unsafe.Pointer(cSrc))
	C.free(unsafe.Pointer(cDst))
	return uid
}

// makeDialControl creates a net.Dialer / net.ListenConfig Control callback that protects the
// socket from the VPN tunnel and pins it directly to the target Android physical Network handle.
func makeDialControl(netHandle uint64, ctx context.Context, kind NetKind) func(network, address string, c syscall.RawConn) error {
	return func(network, address string, c syscall.RawConn) error {
		var opErr error
		phase := "control_error"
		if activeDiag() != nil {
			defer func() { diagBind(ctx, kind, netHandle, phase, network, address) }()
		}
		if err := c.Control(func(fd uintptr) {
			if !protectFd(int(fd)) {
				phase = "protect_error"
				opErr = fmt.Errorf("VpnService.protect failed for fd=%d", fd)
				return
			}
			if rc := int(C.dr_bind_sock_to_network(C.uint64_t(netHandle), C.int(fd))); rc != 0 {
				phase = "bind_error"
				opErr = fmt.Errorf("android_setsocknetwork(handle=%d) errno=%d (%v)", netHandle, rc, syscall.Errno(rc))
				return
			}
			phase = "bound"
			if strings.HasPrefix(network, "tcp") {
				_ = syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_SNDBUF, tcpSendBuf)
			}
		}); err != nil {
			return err
		}
		return opErr
	}
}

// androidPhysicalDialer implements PhysicalDialer pinned strictly to one Android Network handle.
type androidPhysicalDialer struct {
	kind NetKind
	net  PhysicalNet
}

func newAndroidPhysicalDialer(kind NetKind, phys PhysicalNet) PhysicalDialer {
	return &androidPhysicalDialer{kind: kind, net: phys}
}

func (d *androidPhysicalDialer) NetKind() NetKind     { return d.kind }
func (d *androidPhysicalDialer) NetHandle() uint64    { return d.net.Handle }
func (d *androidPhysicalDialer) DnsServers() []string { return d.net.Dns }
func (d *androidPhysicalDialer) explicitDNS() bool    { return d.net.ExplicitDNS }
func (d *androidPhysicalDialer) HasV4() bool          { return d.net.HasV4 }
func (d *androidPhysicalDialer) HasV6() bool          { return d.net.HasV6 }

func (d *androidPhysicalDialer) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	if d.net.Handle == 0 {
		return nil, fmt.Errorf("physical network %s has handle=0", d.kind)
	}
	dialer := net.Dialer{
		Timeout: dialTimeout,
		Control: makeDialControl(d.net.Handle, ctx, d.kind),
	}
	return dialer.DialContext(ctx, network, addr)
}

func (d *androidPhysicalDialer) ListenPacket(ctx context.Context, network string) (net.PacketConn, error) {
	if d.net.Handle == 0 {
		return nil, fmt.Errorf("physical network %s has handle=0", d.kind)
	}
	lc := net.ListenConfig{
		Control: makeDialControl(d.net.Handle, ctx, d.kind),
	}
	bindAddr := "0.0.0.0:0"
	if strings.HasSuffix(network, "6") {
		bindAddr = "[::]:0"
	}
	return lc.ListenPacket(ctx, network, bindAddr)
}

func (d *androidPhysicalDialer) ResolveIP(ctx context.Context, host string, preferV6 bool) ([]net.IP, error) {
	return resolveViaPhysicalDialer(ctx, d, host, preferV6)
}
