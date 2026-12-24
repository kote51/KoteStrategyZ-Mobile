//go:build cgo

// Package main exposes a narrow C ABI for the isolated Android Prizrak process.
// Socket creation remains fail-closed until the JNI underlay callback is installed.
package main

/*
#include <stdint.h>
#include <stdlib.h>
*/
import "C"

import (
	"errors"
	"fmt"
	"strings"
	"sync"
	"unsafe"

	"github.com/metacubex/mihomo/component/dialer"\n\t"syscall"
	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
)

const maxConfigBytes = 1 << 20

var (
	runtimeMu sync.Mutex
	running bool
)

func failClosedSocketHook(network, address string, _ interface{ Control(func(uintptr)) error }) error {
	return errors.New("KSZ Prizrak underlay socket callback is not installed")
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
	// Until JNI registers protect()+bindSocket(), no Core outbound socket may
	// silently escape through Android's process-default route.
	dialer.DefaultSocketHook = func(network, address string, _ syscall.RawConn) error {
		return fmt.Errorf("KSZ Prizrak underlay callback unavailable for %s", network)
	}
	if err = hub.Parse(data); err != nil {
		executor.Shutdown()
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
	executor.Shutdown()
	running = false
	dialer.DefaultSocketHook = nil
	return nil
}

//export KSZPrizrakCoreFreeString
func KSZPrizrakCoreFreeString(value *C.char) {
	if value != nil { C.free(unsafe.Pointer(value)) }
}

func main() {}
