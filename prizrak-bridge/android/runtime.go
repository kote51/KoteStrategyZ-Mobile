//go:build android && cgo

// Package main exposes the dedicated Android Prizrak process C ABI.
package main

/*
#include <stdlib.h>
int KSZAndroidProtectBindSocket(int fd);
int KSZAndroidVerifySocketSource(int fd);
*/
import "C"

import (
	"encoding/json"
	"fmt"
	"net/netip"
	"sort"
	"sync"
	"syscall"
	"unsafe"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/dialer"
	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	"github.com/metacubex/mihomo/tunnel"
)

const maxConfigBytes = 2 << 20

var (
	runtimeMu sync.Mutex
	running   bool
)

func androidSocketHook(network, address string, raw syscall.RawConn) error {
	if raw == nil {
		return fmt.Errorf("KSZ Prizrak: missing raw socket control for %s %s", network, address)
	}
	var callbackErr error
	if err := raw.Control(func(fd uintptr) {
		result := C.KSZAndroidProtectBindSocket(C.int(fd))
		if result != 0 {
			callbackErr = fmt.Errorf("KSZ Prizrak protect/bind failed (%d) for %s %s", int(result), network, address)
		}
	}); err != nil {
		return fmt.Errorf("KSZ Prizrak socket control: %w", err)
	}
	return callbackErr
}

// androidSocketVerifier runs only after DialContext has connected the socket.
func androidSocketVerifier(raw syscall.RawConn) error {
	if raw == nil {
		return fmt.Errorf("KSZ Prizrak: missing raw socket control for source verification")
	}
	var callbackErr error
	if err := raw.Control(func(fd uintptr) {
		result := C.KSZAndroidVerifySocketSource(C.int(fd))
		if result != 0 {
			callbackErr = fmt.Errorf("KSZ Prizrak post-connect source verification failed (%d)", int(result))
		}
	}); err != nil {
		return fmt.Errorf("KSZ Prizrak source verification control: %w", err)
	}
	return callbackErr
}

//export KSZPrizrakCoreStart
func KSZPrizrakCoreStart(configPtr *C.char, configLen C.int, tunFD C.int) *C.char {
	if configPtr == nil || configLen <= 0 || int(configLen) > maxConfigBytes {
		return C.CString("invalid or oversized config")
	}
	// File descriptor zero is valid; only negative values are invalid.
	if tunFD < 0 {
		return C.CString("invalid Android TUN descriptor")
	}
	data := C.GoBytes(unsafe.Pointer(configPtr), configLen)
	runtimeMu.Lock()
	defer runtimeMu.Unlock()
	if running {
		return C.CString("Prizrak Core is already running")
	}

	// config.Parse accepts the Mihomo/Clash YAML and JSON forms. Modify the
	// parsed object rather than rewriting the provider's source text in Kotlin.
	cfg, err := config.Parse(data)
	if err != nil {
		return C.CString(fmt.Sprintf("parse Mihomo config: %v", err))
	}
	if cfg.General == nil {
		return C.CString("Mihomo config has no General section")
	}
	if cfg.DNS == nil || !cfg.DNS.Enable {
		return C.CString("Mihomo DNS must be enabled; Android routes DNS through the Core TUN resolver")
	}
	tun := &cfg.General.Tun
	tun.Enable = true
	tun.Stack = constant.TunSystem
	tun.FileDescriptor = int(tunFD)
	tun.MTU = 1500
	tun.AutoRoute = false
	tun.AutoDetectInterface = false
	tun.AutoRedirect = false
	tun.Inet4Address = []netip.Prefix{netip.MustParsePrefix("10.77.0.1/30")}
	tun.Inet6Address = []netip.Prefix{netip.MustParsePrefix("fd77:77::1/126")}
	if len(tun.DNSHijack) == 0 {
		tun.DNSHijack = []string{"0.0.0.0:53"}
	}

	// No process-default-network fallback: sockets fail closed until Android
	// has registered a validated physical Network with the JNI binder.
	dialer.DefaultSocketHook = androidSocketHook
	dialer.DefaultSocketVerifier = androidSocketVerifier
	if err := executor.ApplyConfig(cfg, true); err != nil {
		// ApplyConfig may have partially initialized Core state. Tear it down
		// before returning ownership of the failed start to the Android caller.
		shutdownErr := executor.Shutdown()
		dialer.DefaultSocketHook = nil
		dialer.DefaultSocketVerifier = nil
		if shutdownErr != nil {
			return C.CString(fmt.Sprintf("apply Core config: %v; rollback shutdown: %v", err, shutdownErr))
		}
		return C.CString(fmt.Sprintf("apply Core config: %v", err))
	}
	// The config apply call must succeed and the patched listener must publish
	// an enabled TUN before Android reports the VPN as running.
	if !listener.GetTunConf().Enable {
		shutdownErr := executor.Shutdown()
		dialer.DefaultSocketHook = nil
		dialer.DefaultSocketVerifier = nil
		if shutdownErr != nil {
			return C.CString(fmt.Sprintf("Mihomo TUN adapter did not start; rollback shutdown: %v", shutdownErr))
		}
		return C.CString("Mihomo TUN adapter failed to start; check the profile and Android TUN descriptor")
	}
	running = true
	return nil
}

//export KSZPrizrakCoreStop
func KSZPrizrakCoreStop() *C.char {
	runtimeMu.Lock()
	defer runtimeMu.Unlock()
	if !running {
		return C.CString("Prizrak Core is not running")
	}
	if err := executor.Shutdown(); err != nil {
		return C.CString(fmt.Sprintf("shutdown Core: %v", err))
	}
	running = false
	dialer.DefaultSocketHook = nil
	dialer.DefaultSocketVerifier = nil
	return nil
}

//export KSZPrizrakCoreProxyGroups
func KSZPrizrakCoreProxyGroups() *C.char {
	runtimeMu.Lock()
	defer runtimeMu.Unlock()
	if !running {
		return C.CString("{\"error\":\"Prizrak Core is not running\"}")
	}
	proxies := tunnel.Proxies()
	names := make([]string, 0, len(proxies))
	for name, proxy := range proxies {
		if proxy.Type() == constant.Selector {
			names = append(names, name)
		}
	}
	sort.Strings(names)
	groups := make(map[string]json.RawMessage, len(names))
	for _, name := range names {
		proxy := proxies[name]
		data, err := proxy.MarshalJSON()
		if err != nil {
			continue
		}
		groups[name] = data
	}
	data, err := json.Marshal(groups)
	if err != nil {
		return C.CString("{\"error\":\"could not encode proxy groups\"}")
	}
	return C.CString(string(data))
}

//export KSZPrizrakCoreSelectProxy
func KSZPrizrakCoreSelectProxy(groupPtr, nodePtr *C.char) *C.char {
	if groupPtr == nil || nodePtr == nil {
		return C.CString("Missing proxy group or node")
	}
	group := C.GoString(groupPtr)
	node := C.GoString(nodePtr)
	runtimeMu.Lock()
	defer runtimeMu.Unlock()
	if !running {
		return C.CString("Prizrak Core is not running")
	}
	proxy, ok := tunnel.Proxies()[group]
	if !ok || proxy.Type() != constant.Selector {
		return C.CString("Proxy group not found or is not selectable")
	}
	selector, ok := proxy.Adapter().(outboundgroup.SelectAble)
	if !ok {
		return C.CString("Proxy group does not support manual selection")
	}
	if err := selector.Set(node); err != nil {
		return C.CString(err.Error())
	}
	return nil
}

//export KSZPrizrakCoreFreeString
func KSZPrizrakCoreFreeString(value *C.char) {
	if value != nil {
		C.free(unsafe.Pointer(value))
	}
}

func main() {}
