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
	SetPhysicalSocketVerifier(func(fd int, networkID int32, generation uint64) int32 {
		if fd < 0 || networkID != 1234 || generation != 9 {
			t.Errorf("unexpected source verification args fd=%d network=%d generation=%d", fd, networkID, generation)
			return -1
		}
		return 0
	})
	t.Cleanup(func() { SetPhysicalSocketVerifier(nil) })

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


func TestKSZPhysicalTCPDialUsesCapturedGenerationForPostConnectVerification(t *testing.T) {
    device := &Device{}
    if err := device.SetPhysicalNetworkSelection(1234, 7); err != nil { t.Fatal(err) }
    listener, err := net.Listen("tcp4", "127.0.0.1:0")
    if err != nil { t.Fatal(err) }
    defer listener.Close()
    accepted := make(chan struct{})
    go func() { conn, e := listener.Accept(); if e == nil { _ = conn.Close(); close(accepted) } }()
    verifiedID, verifiedGeneration := int32(-1), uint64(0)
    SetPhysicalSocketVerifier(func(_ int, networkID int32, generation uint64) int32 {
        verifiedID, verifiedGeneration = networkID, generation
        if err := device.SetPhysicalNetworkSelection(5678, 8); err != nil { t.Errorf("handover update failed: %v", err) }
        return 0
    })
    t.Cleanup(func() { SetPhysicalSocketVerifier(nil) })
    conn, err := net.Dial("tcp4", listener.Addr().String())
    if err != nil { t.Fatal(err) }
    defer conn.Close()
    err = device.VerifyPhysicalNetworkSocketForSelection(conn, 1234, 7)
    if err == nil { t.Fatal("socket must be rejected when underlay changes before post-connect verification") }
    if verifiedID != 1234 || verifiedGeneration != 7 {
        t.Fatalf("verification used mutable selection instead of captured generation: network=%d generation=%d", verifiedID, verifiedGeneration)
    }
    if verifiedID == 5678 || verifiedGeneration == 8 { t.Fatal("verification silently migrated to the new underlay") }
}

func TestKSZPhysicalTCPDialRejectsUnsupportedNetwork(t *testing.T) {
	_, err := (&Device{}).DialPhysicalNetworkContext(context.Background(), "udp", "127.0.0.1:53")
	if err == nil { t.Fatal("UDP must not use the TCP physical dial helper") }
}

func TestKSZPhysicalTCPDialRejectsUnverifiedSourceAddress(t *testing.T) {
    device := &Device{}
    if err := device.SetPhysicalNetworkSelection(1234, 7); err != nil { t.Fatal(err) }
    listener, err := net.Listen("tcp", "127.0.0.1:0")
    if err != nil { t.Fatal(err) }
    defer listener.Close()
    accepted := make(chan struct{})
    go func() { conn, e := listener.Accept(); if e == nil { _ = conn.Close(); close(accepted) } }()
    SetPhysicalSocketVerifier(func(int, int32, uint64) int32 { return -6 })
    t.Cleanup(func() { SetPhysicalSocketVerifier(nil) })
    conn, err := device.DialPhysicalNetworkContext(context.Background(), "tcp", listener.Addr().String())
    if err == nil || conn != nil { t.Fatal("unverified local source address must reject and close the connection") }
}


func TestKSZPhysicalTCPDialRequiresContext(t *testing.T) {
	device := &Device{}
	if _, err := device.DialPhysicalNetworkContext(nil, "tcp4", "127.0.0.1:1"); err == nil || err.Error() != "KSZ_DIRECT_TCP_CONTEXT_REQUIRED" {
		t.Fatalf("nil context must be rejected explicitly, got %v", err)
	}
}

func TestKSZPhysicalTCPDialRequiresSelectedPhysicalNetwork(t *testing.T) {
	device := &Device{}
	if _, err := device.DialPhysicalNetworkContext(context.Background(), "tcp4", "127.0.0.1:1"); err == nil {
		t.Fatal("dial without a published physical Network must fail closed")
	}
}

func TestKSZPhysicalTCPDialHonorsCancellationBeforeSocketCreation(t *testing.T) {
	device := &Device{}
	if err := device.SetPhysicalNetworkSelection(1234, 10); err != nil { t.Fatal(err) }
	binderCalled := false
	SetPhysicalSocketBinder(func(int, int32, uint64) int32 {
		binderCalled = true
		return 0
	})
	t.Cleanup(func() { SetPhysicalSocketBinder(nil) })
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if conn, err := device.DialPhysicalNetworkContext(ctx, "tcp4", "127.0.0.1:1"); err == nil || conn != nil {
		t.Fatalf("canceled dial must not return a connection: conn=%v err=%v", conn, err)
	}
	if binderCalled {
		t.Fatal("canceled dial unexpectedly created/bound a socket")
	}
}
