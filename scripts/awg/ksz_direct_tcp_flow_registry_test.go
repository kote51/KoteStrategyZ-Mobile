// SPDX-License-Identifier: MIT
// ADR: ADR-0004 — generation-pinned DIRECT TCP flow ownership.
package device

import (
	"errors"
	"net"
	"net/netip"
	"sync/atomic"
	"testing"
)

func testKSZDirectFlowKey() kszDirectTCPFlowKey {
	return kszDirectTCPFlowKey{
		source: netip.MustParseAddrPort("10.0.0.2:40000"),
		destination: netip.MustParseAddrPort("203.0.113.8:443"),
	}
}

func TestKSZDirectTCPFlowRegistryPinsGeneration(t *testing.T) {
	r := newKSZDirectTCPFlowRegistry(2)
	local, remote := net.Pipe()
	defer remote.Close()
	key := testKSZDirectFlowKey()
	if err := r.register(key, 17, local, nil); err != nil { t.Fatal(err) }
	if got, ok := r.get(key, 17); !ok || got != local { t.Fatal("flow must be available only in its captured generation") }
	if _, ok := r.get(key, 18); ok { t.Fatal("flow must not be visible in a newer underlay generation") }
	if !r.remove(key) { t.Fatal("registered flow was not removed") }
	if _, ok := r.get(key, 17); ok { t.Fatal("removed flow remained visible") }
}

func TestKSZDirectTCPFlowRegistryInvalidatesAndClosesStaleGeneration(t *testing.T) {
	r := newKSZDirectTCPFlowRegistry(4)
	local, remote := net.Pipe()
	defer remote.Close()
	var canceled atomic.Int32
	key := testKSZDirectFlowKey()
	if err := r.register(key, 4, local, func() { canceled.Add(1) }); err != nil { t.Fatal(err) }
	if n := r.invalidateGeneration(5); n != 1 { t.Fatalf("invalidated=%d, want 1", n) }
	if canceled.Load() != 1 { t.Fatalf("cancel called %d times, want 1", canceled.Load()) }
	if _, ok := r.get(key, 4); ok { t.Fatal("stale flow survived generation change") }
	if _, err := local.Write([]byte("x")); err == nil { t.Fatal("stale socket was not closed") }
	if n := r.invalidateGeneration(5); n != 0 { t.Fatalf("second invalidation removed %d flows", n) }
	if canceled.Load() != 1 { t.Fatal("flow cancellation was not exactly once") }
}

func TestKSZDirectTCPFlowRegistryBoundsAndRejectsDuplicate(t *testing.T) {
	r := newKSZDirectTCPFlowRegistry(1)
	first, firstPeer := net.Pipe()
	defer firstPeer.Close()
	key := testKSZDirectFlowKey()
	if err := r.register(key, 1, first, nil); err != nil { t.Fatal(err) }

	duplicate, duplicatePeer := net.Pipe()
	defer duplicatePeer.Close()
	if err := r.register(key, 1, duplicate, nil); !errors.Is(err, errKSZDirectFlowDuplicate) { t.Fatalf("duplicate error=%v", err) }
	if _, err := duplicate.Write([]byte("x")); err == nil { t.Fatal("rejected duplicate socket ownership was not closed") }

	second, secondPeer := net.Pipe()
	defer secondPeer.Close()
	secondKey := kszDirectTCPFlowKey{source: netip.MustParseAddrPort("10.0.0.2:40001"), destination: key.destination}
	if err := r.register(secondKey, 1, second, nil); !errors.Is(err, errKSZDirectFlowLimit) { t.Fatalf("limit error=%v", err) }
	if _, err := second.Write([]byte("x")); err == nil { t.Fatal("over-limit socket was not closed") }
	r.close()
}

func TestKSZDirectTCPFlowRegistryCloseIsIdempotent(t *testing.T) {
	r := newKSZDirectTCPFlowRegistry(2)
	local, remote := net.Pipe()
	defer remote.Close()
	var canceled atomic.Int32
	if err := r.register(testKSZDirectFlowKey(), 9, local, func() { canceled.Add(1) }); err != nil { t.Fatal(err) }
	r.close()
	r.close()
	if canceled.Load() != 1 { t.Fatalf("cancel called %d times, want 1", canceled.Load()) }
	if _, err := local.Write([]byte("x")); err == nil { t.Fatal("registry close did not close socket") }
	if err := r.register(testKSZDirectFlowKey(), 10, local, nil); !errors.Is(err, errKSZDirectFlowClosed) { t.Fatalf("closed registry error=%v", err) }
}

func TestKSZDirectTCPFlowRegistryRejectsInvalidFlow(t *testing.T) {
	r := newKSZDirectTCPFlowRegistry(2)
	local, remote := net.Pipe()
	defer remote.Close()
	if err := r.register(kszDirectTCPFlowKey{}, 1, local, nil); !errors.Is(err, errKSZDirectFlowInvalid) { t.Fatalf("invalid key error=%v", err) }
	if err := r.register(testKSZDirectFlowKey(), 0, local, nil); !errors.Is(err, errKSZDirectFlowInvalid) { t.Fatalf("zero generation error=%v", err) }
}
