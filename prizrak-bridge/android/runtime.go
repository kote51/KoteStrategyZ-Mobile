//go:build android && cgo

// Package main exposes the isolated Android Prizrak process C ABI.
package main

/*
#include <stdlib.h>
int KSZAndroidProtectBindSocket(int fd);
int KSZAndroidVerifySocketSource(int fd);
*/
import "C"

import (
	"fmt"
	"sync"
	"syscall"
	"unsafe"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
)

const maxConfigBytes = 1 << 20

var (
	runtimeMu sync.Mutex
	running bool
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

// androidSocketVerifier runs only after DialContext has connected the socket,
// when getsockname() can prove the actual physical source address.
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
func KSZPrizrakCoreStart(configPtr *C.char, configLen C.int) *C.char {
	if configPtr == nil || configLen <= 0 || int(configLen) > maxConfigBytes {
		return C.CString("invalid or oversized config")
	}
	data := C.GoBytes(unsafe.Pointer(configPtr), configLen)
	runtimeMu.Lock()
	defer runtimeMu.Unlock()
	if running {
		return C.CString("Prizrak Core is already running")
	}
	cfg, err := config.Parse(data)
	if err != nil {
		return C.CString(fmt.Sprintf("parse config: %v", err))
	}
	if cfg.General == nil || !cfg.General.Tun.Enable || cfg.General.Tun.FileDescriptor <= 0 {
		return C.CString("Android TUN must be enabled with a valid file-descriptor")
	}
	// The callback rejects requests until the service publishes a physical
	// Network. There is deliberately no process-default-network fallback.
	dialer.DefaultSocketHook = androidSocketHook
	dialer.DefaultSocketVerifier = androidSocketVerifier
	if err = hub.Parse(data); err != nil {
		shutdownErr := executor.Shutdown()
		dialer.DefaultSocketHook = nil
		dialer.DefaultSocketVerifier = nil
		if shutdownErr != nil {
			return C.CString(fmt.Sprintf("start Core: %v; cleanup: %v", err, shutdownErr))
		}
		return C.CString(fmt.Sprintf("start Core: %v", err))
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

//export KSZPrizrakCoreFreeString
func KSZPrizrakCoreFreeString(value *C.char) {
	if value != nil {
		C.free(unsafe.Pointer(value))
	}
}

func main() {}
