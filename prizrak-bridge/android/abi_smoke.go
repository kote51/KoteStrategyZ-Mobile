//go:build prizrak_abi_smoke && cgo

// Package main is an ABI-only Android build probe. It deliberately does not
// start Core or accept a TUN descriptor; runtime entry points are added only
// after the JNI/socket-protection and descriptor-ownership paths are proven.
package main

/*
#include <stdint.h>
*/
import "C"

import (
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
)

var (
	_ = hub.Parse
	_ = executor.Shutdown
)

//export KSZPrizrakCoreABIVersion
func KSZPrizrakCoreABIVersion() C.int { return 1 }

func main() {}
