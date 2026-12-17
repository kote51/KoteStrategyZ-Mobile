// SPDX-License-Identifier: MIT
// ADR: ADR-0004 — DIRECT TCP flows are bounded and pinned to one underlay generation.
package device

import (
	"errors"
	"net"
	"net/netip"
	"sync"
)

var (
	errKSZDirectFlowInvalid = errors.New("KSZ_DIRECT_FLOW_INVALID")
	errKSZDirectFlowLimit = errors.New("KSZ_DIRECT_FLOW_LIMIT")
	errKSZDirectFlowDuplicate = errors.New("KSZ_DIRECT_FLOW_DUPLICATE")
	errKSZDirectFlowClosed = errors.New("KSZ_DIRECT_FLOW_REGISTRY_CLOSED")
)

const kszDirectTCPMaxFlows = 128

type kszDirectTCPFlowKey struct {
	source netip.AddrPort
	destination netip.AddrPort
}

type kszDirectTCPFlow struct {
	generation uint64
	conn net.Conn
	cancel func()
	closeOnce sync.Once
}

func (f *kszDirectTCPFlow) close() {
	if f == nil { return }
	f.closeOnce.Do(func() {
		if f.cancel != nil { f.cancel() }
		if f.conn != nil { _ = f.conn.Close() }
	})
}

// kszDirectTCPFlowRegistry owns only registered DIRECT relay connections.
// A generation change invalidates flows; established TCP is never migrated.
type kszDirectTCPFlowRegistry struct {
	mu sync.Mutex
	flows map[kszDirectTCPFlowKey]*kszDirectTCPFlow
	max int
	closed bool
}

func newKSZDirectTCPFlowRegistry(max int) *kszDirectTCPFlowRegistry {
	if max <= 0 || max > kszDirectTCPMaxFlows { max = kszDirectTCPMaxFlows }
	return &kszDirectTCPFlowRegistry{flows: make(map[kszDirectTCPFlowKey]*kszDirectTCPFlow), max: max}
}

func (r *kszDirectTCPFlowRegistry) register(key kszDirectTCPFlowKey, generation uint64, conn net.Conn, cancel func()) error {
	if r == nil || !key.source.IsValid() || !key.destination.IsValid() || generation == 0 || conn == nil {
		return errKSZDirectFlowInvalid
	}
	flow := &kszDirectTCPFlow{generation: generation, conn: conn, cancel: cancel}
	r.mu.Lock()
	if r.closed {
		r.mu.Unlock()
		flow.close()
		return errKSZDirectFlowClosed
	}
	if _, exists := r.flows[key]; exists {
		r.mu.Unlock()
		flow.close()
		return errKSZDirectFlowDuplicate
	}
	if len(r.flows) >= r.max {
		r.mu.Unlock()
		flow.close()
		return errKSZDirectFlowLimit
	}
	r.flows[key] = flow
	r.mu.Unlock()
	return nil
}

func (r *kszDirectTCPFlowRegistry) get(key kszDirectTCPFlowKey, generation uint64) (net.Conn, bool) {
	if r == nil { return nil, false }
	r.mu.Lock()
	flow, ok := r.flows[key]
	if ok && (r.closed || flow.generation != generation) { ok = false }
	var conn net.Conn
	if ok { conn = flow.conn }
	r.mu.Unlock()
	return conn, ok
}

func (r *kszDirectTCPFlowRegistry) remove(key kszDirectTCPFlowKey) bool {
	if r == nil { return false }
	r.mu.Lock()
	flow, ok := r.flows[key]
	if ok { delete(r.flows, key) }
	r.mu.Unlock()
	if ok { flow.close() }
	return ok
}

// invalidateGeneration closes every flow not pinned to the current generation.
func (r *kszDirectTCPFlowRegistry) invalidateGeneration(current uint64) int {
	if r == nil { return 0 }
	r.mu.Lock()
	stale := make([]*kszDirectTCPFlow, 0)
	for key, flow := range r.flows {
		if current == 0 || flow.generation != current {
			delete(r.flows, key)
			stale = append(stale, flow)
		}
	}
	r.mu.Unlock()
	for _, flow := range stale { flow.close() }
	return len(stale)
}

func (r *kszDirectTCPFlowRegistry) close() {
	if r == nil { return }
	r.mu.Lock()
	if r.closed { r.mu.Unlock(); return }
	r.closed = true
	flows := make([]*kszDirectTCPFlow, 0, len(r.flows))
	for key, flow := range r.flows {
		delete(r.flows, key)
		flows = append(flows, flow)
	}
	r.mu.Unlock()
	for _, flow := range flows { flow.close() }
}
