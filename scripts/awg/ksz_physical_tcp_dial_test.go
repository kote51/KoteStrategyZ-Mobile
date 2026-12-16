// ADR: ADR-0004 — physical socket binding occurs before TCP connect and retains Go-owned FD lifecycle.
// SPDX-License-Identifier: MIT
package device

import (
	"context"
	"net"
	"testing"
	"time"
)

func TestKSZPhysicalTCPDialBindsBeforeConnect(t *testing.T) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil { t.Fatal(err) }
	defer listener.Close()

	device := &Device{}
	if err := device.SetPhysicalNetworkSelection(1234, 9); err != nil { t.Fatal(err) }
	called := make(chan struct{}, 1)
	SetPhysicalSocketBinder(func(fd int, networkID int32, generation uint64) int32 {
		if fd < 0 || networkID != 1234 || generation != 9 {
			t.Errorf("unexpected bind args fd=%d network=%d generation=%d", fd, networkID, generation)
			return -1
		}
		called <- struct{}{}
		return 0
	})
	t.Cleanup(func() { SetPhysicalSocketBinder(nil) })

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	conn, err := device.DialPhysicalNetworkContext(ctx, "tcp4", listener.Addr().String())
	if err != nil { t.Fatalf("physical TCP dial failed: %v", err) }
	defer conn.Close()
	select {
	case <-called:
	default:
		t.Fatal("physical socket binder was not called before connect")
	}
	accepted, err := listener.Accept()
	if err != nil { t.Fatal(err) }
	accepted.Close()
}

func TestKSZPhysicalTCPDialRejectsUnsupportedNetwork(t *testing.T) {
	_, err := (&Device{}).DialPhysicalNetworkContext(context.Background(), "udp", "127.0.0.1:53")
	if err == nil { t.Fatal("UDP must not use the TCP physical dial helper") }
}
