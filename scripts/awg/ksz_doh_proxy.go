// SPDX-License-Identifier: MIT
// KSZ UDP DNS interception and fail-closed DNS-over-HTTPS forwarding.
// DoH bootstrap sockets are deliberately unprotected so Android routes them
// through the active VPN. The dialer uses literal bootstrap IPs; it never
// resolves the DoH hostname through system DNS.
package device

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"sync"
	"time"
)

const (
	kszDoHMaxDNS = 4096
	kszDoHTimeout = 8 * time.Second
	kszDoHAttemptTimeout = 2 * time.Second
	kszDoHProviderBackoff = 1 * time.Second
	kszDoHProviderMaxBackoff = 5 * time.Minute
	kszDoHProbeInterval = 60 * time.Second
	kszDoHProbeInitialDelay = 15 * time.Second
)

type kszDoHProvider struct {
	id string
	host string
	url string
	bootstrap []string
}

var kszDoHProviders = []kszDoHProvider{
	{id: "cloudflare", host: "cloudflare-dns.com", url: "https://cloudflare-dns.com/dns-query", bootstrap: []string{"1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"}},
	{id: "google", host: "dns.google", url: "https://dns.google/dns-query", bootstrap: []string{"8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"}},
}

type kszDoHProviderHealth struct {
	failures int
	retryAfter time.Time
	latency time.Duration
	lastSuccess time.Time
	lastFailure time.Time
}

const kszDoHHistoryLimit = 64

// kszDoHHealthEvent is a bounded, in-memory audit record. It intentionally
// contains provider IDs and timing only; DNS names, payloads and user data
// are never retained.
type kszDoHHealthEvent struct {
	At time.Time
	Provider string
	Outcome string
	Reason string
	Latency time.Duration
	Failures int
	RetryAfter time.Time
	ActiveProvider string
	Switched bool
}

type kszDoHProviderManager struct {
	mu sync.Mutex
	health map[string]kszDoHProviderHealth
	active string
	history []kszDoHHealthEvent
}

func (m *kszDoHProviderManager) recordLocked(event kszDoHHealthEvent) {
	if m == nil { return }
	event.ActiveProvider = m.active
	if len(m.history) == kszDoHHistoryLimit {
		copy(m.history, m.history[1:])
		m.history = m.history[:len(m.history)-1]
	}
	m.history = append(m.history, event)
}

// historySnapshot returns a copy so callers cannot mutate manager state.
func (m *kszDoHProviderManager) historySnapshot() []kszDoHHealthEvent {
	if m == nil { return nil }
	m.mu.Lock()
	defer m.mu.Unlock()
	return append([]kszDoHHealthEvent(nil), m.history...)
}

func newKSZDoHProviderManager() *kszDoHProviderManager {
	m := &kszDoHProviderManager{health: make(map[string]kszDoHProviderHealth, len(kszDoHProviders))}
	for _, provider := range kszDoHProviders { m.health[provider.id] = kszDoHProviderHealth{} }
	return m
}

func (m *kszDoHProviderManager) selectProvider(now time.Time, excluded map[string]bool) *kszDoHProvider {
	if m == nil { return nil }
	m.mu.Lock()
	defer m.mu.Unlock()
	var selected *kszDoHProvider
	var selectedHealth kszDoHProviderHealth
	for i := range kszDoHProviders {
		provider := &kszDoHProviders[i]
		state := m.health[provider.id]
		if excluded[provider.id] || state.retryAfter.After(now) { continue }
		if provider.id == m.active { return provider }
		if selected == nil || state.failures < selectedHealth.failures ||
			(state.failures == selectedHealth.failures && state.latency > 0 &&
				(selectedHealth.latency == 0 || state.latency < selectedHealth.latency)) {
			selected, selectedHealth = provider, state
		}
	}
	return selected
}

func (m *kszDoHProviderManager) reportFailure(providerID string, now time.Time) {
	if m == nil { return }
	m.mu.Lock()
	defer m.mu.Unlock()
	state := m.health[providerID]
	previousActive := m.active
	state.failures++
	if state.failures > 30 { state.failures = 30 }
	state.lastFailure = now
	shift := state.failures - 1
	if shift > 8 { shift = 8 }
	backoff := kszDoHProviderBackoff * time.Duration(1<<shift)
	if backoff > kszDoHProviderMaxBackoff { backoff = kszDoHProviderMaxBackoff }
	state.retryAfter = now.Add(backoff)
	m.health[providerID] = state
	if m.active == providerID { m.active = "" }
	m.recordLocked(kszDoHHealthEvent{At: now, Provider: providerID, Outcome: "failure", Reason: "live_query_or_probe_failed", Failures: state.failures, RetryAfter: state.retryAfter, Switched: previousActive != m.active})
}

func (m *kszDoHProviderManager) reportSuccess(providerID string, latency time.Duration) {
	if m == nil { return }
	m.mu.Lock()
	defer m.mu.Unlock()
	previousActive := m.active
	state := m.health[providerID]
	state.failures = 0
	state.retryAfter = time.Time{}
	state.latency = latency
	state.lastSuccess = time.Now()
	m.health[providerID] = state
	m.active = providerID
	m.recordLocked(kszDoHHealthEvent{At: state.lastSuccess, Provider: providerID, Outcome: "success", Reason: "live_dns_query", Latency: latency, Switched: previousActive != m.active})
}

// reportProbeFailure applies a failed background probe only if no newer live
// DNS success has already demonstrated that the provider is healthy. The probe
// start time is used as the observation boundary because completion order can
// differ from request order.
func (m *kszDoHProviderManager) reportProbeFailure(providerID string, started, finished time.Time) bool {
	if m == nil { return false }
	m.mu.Lock()
	defer m.mu.Unlock()
	state := m.health[providerID]
	if !state.lastSuccess.IsZero() && !state.lastSuccess.Before(started) {
		m.recordLocked(kszDoHHealthEvent{At: finished, Provider: providerID, Outcome: "probe_failure_ignored", Reason: "newer_live_dns_success", Failures: state.failures, RetryAfter: state.retryAfter})
		return false
	}
	previousActive := m.active
	state.failures++
	if state.failures > 30 { state.failures = 30 }
	state.lastFailure = finished
	shift := state.failures - 1
	if shift > 8 { shift = 8 }
	backoff := kszDoHProviderBackoff * time.Duration(1<<shift)
	if backoff > kszDoHProviderMaxBackoff { backoff = kszDoHProviderMaxBackoff }
	state.retryAfter = finished.Add(backoff)
	m.health[providerID] = state
	if m.active == providerID { m.active = "" }
	m.recordLocked(kszDoHHealthEvent{At: finished, Provider: providerID, Outcome: "probe_failure", Reason: "background_health_probe_failed", Failures: state.failures, RetryAfter: state.retryAfter, Switched: previousActive != m.active})
	return true
}

// reportProbeSuccess refreshes endpoint health without taking ownership of the
// active resolver. A delayed probe must not erase a newer live-query failure.
func (m *kszDoHProviderManager) reportProbeSuccess(providerID string, started, finished time.Time, latency time.Duration) bool {
	if m == nil { return false }
	m.mu.Lock()
	defer m.mu.Unlock()
	state := m.health[providerID]
	if !state.lastFailure.IsZero() && !state.lastFailure.Before(started) {
		m.recordLocked(kszDoHHealthEvent{At: finished, Provider: providerID, Outcome: "probe_success_ignored", Reason: "newer_live_dns_failure", Failures: state.failures, RetryAfter: state.retryAfter})
		return false
	}
	state.failures = 0
	state.retryAfter = time.Time{}
	state.latency = latency
	state.lastSuccess = finished
	m.health[providerID] = state
	m.recordLocked(kszDoHHealthEvent{At: finished, Provider: providerID, Outcome: "probe_success", Reason: "background_health_probe", Latency: latency})
	return true
}

func kszIsDoHBootstrapIP(ip netip.Addr) bool {
	for _, provider := range kszDoHProviders {
		for _, literal := range provider.bootstrap {
			candidate, err := netip.ParseAddr(literal)
			if err == nil && candidate == ip.Unmap() { return true }
		}
	}
	return false
}

// kszIsInternalDNSForwardingExempt reserves the exact DoH bootstrap endpoints
// for the AWG-owned resolver transport. The transparent DIRECT forwarder must
// consult this before accepting a new TCP flow; otherwise its own DoH socket
// could be captured and recursively dialed. Because bootstrap IPs can be
// shared, this intentionally keeps every TCP/443 flow to those exact IPs on
// AWG rather than guessing which process owns a packet.
func kszIsInternalDNSForwardingExempt(destination netip.Addr, destinationPort uint16) bool {
	return destinationPort == 443 && kszIsDoHBootstrapIP(destination)
}

type kszDNSPacket struct {
	ipVersion int
	ipHeaderLen int
	ipPayloadEnd int
	udpOffset int
	dnsOffset int
	dnsEnd int
	source [16]byte
	destination [16]byte
}


// kszDoHRouteProof correlates a connected DoH socket with its outbound SYN
// observed at the AWG TUN boundary. AllowedIPs configuration alone is not
// treated as proof that Android actually routed the socket into this tunnel.
const kszDoHRouteProofTTL = 5 * time.Second
const kszDoHRouteProofMaxEntries = 256

type kszDoHRouteProofKey struct {
	source netip.Addr
	sourcePort uint16
	destination netip.Addr
	destinationPort uint16
}

type kszDoHRouteProof struct {
	mu sync.Mutex
	observed map[kszDoHRouteProofKey]time.Time
}

func (p *kszDoHRouteProof) prune(now time.Time) {
	for key, expires := range p.observed {
		if !expires.After(now) { delete(p.observed, key) }
	}
}

func (p *kszDoHRouteProof) observe(packet []byte, now time.Time) {
	if len(packet) < 40 { return }
	version := packet[0] >> 4
	var tcpOffset, totalLen int
	var source, destination netip.Addr
	var sourceOK, destinationOK bool
	switch version {
	case 4:
		headerLen := int(packet[0]&0x0f) * 4
		totalLen = int(binary.BigEndian.Uint16(packet[2:4]))
		if headerLen < 20 || totalLen < headerLen+20 || totalLen > len(packet) || packet[9] != 6 { return }
		// The initial SYN must be a complete, unfragmented IPv4/TCP header.
		if binary.BigEndian.Uint16(packet[6:8])&0x3fff != 0 { return }
		tcpOffset = headerLen
		source, sourceOK = netip.AddrFromSlice(packet[12:16])
		destination, destinationOK = netip.AddrFromSlice(packet[16:20])
	case 6:
		totalLen = 40 + int(binary.BigEndian.Uint16(packet[4:6]))
		if totalLen < 60 || totalLen > len(packet) || packet[6] != 6 { return }
		// Only a direct IPv6/TCP header is admitted as route proof. Extension
		// and fragment headers are rejected rather than parsed ambiguously.
		tcpOffset = 40
		source, sourceOK = netip.AddrFromSlice(packet[8:24])
		destination, destinationOK = netip.AddrFromSlice(packet[24:40])
	default:
		return
	}
	tcpHeaderLen := int(packet[tcpOffset+12]>>4) * 4
	if tcpHeaderLen < 20 || tcpOffset+tcpHeaderLen > totalLen { return }
	if binary.BigEndian.Uint16(packet[tcpOffset+2:tcpOffset+4]) != 443 { return }
	flags := packet[tcpOffset+13]
	if flags&0x02 == 0 || flags&0x10 != 0 { return } // SYN set, ACK clear.
	if !sourceOK || !destinationOK || !kszIsDoHBootstrapIP(destination) { return }
	key := kszDoHRouteProofKey{
		source: source.Unmap(),
		sourcePort: binary.BigEndian.Uint16(packet[tcpOffset:tcpOffset+2]),
		destination: destination.Unmap(),
		destinationPort: 443,
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.observed == nil { p.observed = make(map[kszDoHRouteProofKey]time.Time) }
	p.prune(now)
	if _, exists := p.observed[key]; !exists && len(p.observed) >= kszDoHRouteProofMaxEntries { return }
	p.observed[key] = now.Add(kszDoHRouteProofTTL)
}

func (p *kszDoHRouteProof) confirm(local, remote net.Addr, now time.Time) bool {
	localTCP, localOK := local.(*net.TCPAddr)
	remoteTCP, remoteOK := remote.(*net.TCPAddr)
	if !localOK || !remoteOK || localTCP.Port < 1 || localTCP.Port > 65535 || remoteTCP.Port != 443 { return false }
	source, sourceOK := netip.AddrFromSlice(localTCP.IP)
	destination, destinationOK := netip.AddrFromSlice(remoteTCP.IP)
	if !sourceOK || !destinationOK { return false }
	source, destination = source.Unmap(), destination.Unmap()
	if !kszIsDoHBootstrapIP(destination) { return false }
	key := kszDoHRouteProofKey{source: source, sourcePort: uint16(localTCP.Port), destination: destination, destinationPort: uint16(remoteTCP.Port)}
	p.mu.Lock()
	defer p.mu.Unlock()
	p.prune(now)
	expires, ok := p.observed[key]
	if !ok || !expires.After(now) { return false }
	delete(p.observed, key) // A proof is consumed by exactly one socket.
	return true
}

type kszDoHRouteProofContextKey struct{}

func (device *Device) kszObserveDoHBootstrapPacket(packet []byte) {
	device.kszDoHRouteProof.observe(packet, time.Now())
}

func kszParseUDPDNSQuery(p []byte) (kszDNSPacket, bool) {
	var out kszDNSPacket
	if len(p) < 28 { return out, false }
	switch p[0] >> 4 {
	case 4:
		h := int(p[0]&15)*4
		total := int(binary.BigEndian.Uint16(p[2:4]))
		if h < 20 || total > len(p) || total < h+8+12 || p[9] != 17 { return out, false }
		// Any IPv4 fragmentation requires reassembly; leave it on the ordinary AWG path.
		if binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 { return out, false }
		out.ipVersion, out.ipHeaderLen, out.ipPayloadEnd = 4, h, total
		copy(out.source[:4], p[12:16]); copy(out.destination[:4], p[16:20])
	case 6:
		total := 40 + int(binary.BigEndian.Uint16(p[4:6]))
		if len(p) < total || total < 60 { return out, false }
		next, offset, count := p[6], 40, 0
		// Walk only Hop-by-Hop and Destination Options. Fragment, Routing,
		// AH, ESP and unknown headers are deliberately not intercepted.
		for next == 0 || next == 60 {
			if count >= 8 || offset+2 > total { return out, false }
			extLen := (int(p[offset+1])+1)*8
			if extLen < 8 || offset+extLen > total { return out, false }
			next, offset = p[offset], offset+extLen
			count++
		}
		if next != 17 || offset+8+12 > total { return out, false }
		out.ipVersion, out.ipHeaderLen, out.ipPayloadEnd = 6, offset, total
		copy(out.source[:], p[8:24]); copy(out.destination[:], p[24:40])
	default:
		return out, false
	}
	out.udpOffset = out.ipHeaderLen
	if out.udpOffset+8+12 > out.ipPayloadEnd { return out, false }
	if binary.BigEndian.Uint16(p[out.udpOffset+2:out.udpOffset+4]) != 53 { return out, false }
	udpLen := int(binary.BigEndian.Uint16(p[out.udpOffset+4:out.udpOffset+6]))
	if udpLen < 20 || out.udpOffset+udpLen > out.ipPayloadEnd { return out, false }
	out.dnsOffset = out.udpOffset+8
	out.dnsEnd = out.udpOffset+udpLen
	dns := p[out.dnsOffset:out.dnsEnd]
	if !kszValidateDNSQuery(dns) { return out, false }
	return out, true
}

// kszDNSName decodes a DNS name while bounding compression-pointer traversal.
// It returns the next byte after the encoded name and a canonical, lower-case name.
func kszDNSName(msg []byte, start int) (int, string, bool) {
	if start < 0 || start >= len(msg) { return 0, "", false }
	pos, next, jumped, steps := start, 0, false, 0
	labels := make([]byte, 0, 64)
	for {
		if pos >= len(msg) || steps > 128 { return 0, "", false }
		steps++
		n := int(msg[pos])
		if n&0xc0 == 0xc0 {
			if pos+1 >= len(msg) { return 0, "", false }
			target := ((n & 0x3f) << 8) | int(msg[pos+1])
			// Compression pointers must point backward; this also prevents loops.
			if target < 12 || target >= pos || target >= len(msg) { return 0, "", false }
			if !jumped { next = pos + 2; jumped = true }
			pos = target
			continue
		}
		if n&0xc0 != 0 || n > 63 { return 0, "", false }
		pos++
		if n == 0 {
			if !jumped { next = pos }
			if len(labels) >= 255 { return 0, "", false }
			labels = append(labels, 0)
			return next, string(labels), true
		}
		if pos+n > len(msg) || len(labels)+n+2 > 255 { return 0, "", false }
		labels = append(labels, byte(n))
		for _, c := range msg[pos:pos+n] {
			if c >= 'A' && c <= 'Z' { c += 'a' - 'A' }
			labels = append(labels, c)
		}
		pos += n
	}
}

type kszDNSQuestion struct { name string; qtype, qclass uint16 }

func kszDNSQuestions(msg []byte) ([]kszDNSQuestion, int, bool) {
	if len(msg) < 12 { return nil, 0, false }
	count := int(binary.BigEndian.Uint16(msg[4:6]))
	if count < 1 || count > 16 { return nil, 0, false }
	questions := make([]kszDNSQuestion, 0, count)
	pos := 12
	for i := 0; i < count; i++ {
		next, name, ok := kszDNSName(msg, pos)
		if !ok || next+4 > len(msg) { return nil, 0, false }
		questions = append(questions, kszDNSQuestion{name: name, qtype: binary.BigEndian.Uint16(msg[next:next+2]), qclass: binary.BigEndian.Uint16(msg[next+2:next+4])})
		pos = next + 4
	}
	return questions, pos, true
}

// kszDNSMessageEnd validates all counted sections and rejects trailing or
// truncated bytes. RDATA is opaque but its declared length must be in bounds.
func kszDNSMessageEnd(msg []byte) (int, bool) {
	if len(msg) < 12 { return 0, false }
	_, pos, ok := kszDNSQuestions(msg)
	if !ok { return 0, false }
	counts := []int{int(binary.BigEndian.Uint16(msg[6:8])), int(binary.BigEndian.Uint16(msg[8:10])), int(binary.BigEndian.Uint16(msg[10:12]))}
	for _, count := range counts {
		for i := 0; i < count; i++ {
			next, _, valid := kszDNSName(msg, pos)
			if !valid || next+10 > len(msg) { return 0, false }
			rdlen := int(binary.BigEndian.Uint16(msg[next+8:next+10]))
			pos = next + 10
			if rdlen > len(msg)-pos { return 0, false }
			pos += rdlen
		}
	}
	if pos != len(msg) { return 0, false }
	return pos, true
}

func kszValidateDNSQuery(msg []byte) bool {
	if len(msg) < 12 || len(msg) > kszDoHMaxDNS || msg[2]&0x80 != 0 { return false }
	// The reserved Z bit must be clear; AD/CD remain permitted.
	if binary.BigEndian.Uint16(msg[2:4])&0x0040 != 0 { return false }
	_, ok := kszDNSMessageEnd(msg)
	return ok
}

func kszValidateDNSResponse(query, response []byte) bool {
	if !kszValidateDNSQuery(query) || len(response) < 12 || len(response) > kszDoHMaxDNS { return false }
	qflags := binary.BigEndian.Uint16(query[2:4])
	rflags := binary.BigEndian.Uint16(response[2:4])
	if rflags&0x8000 == 0 || rflags&0x0040 != 0 { return false }
	if binary.BigEndian.Uint16(query[:2]) != binary.BigEndian.Uint16(response[:2]) { return false }
	if (qflags&0x7800) != (rflags&0x7800) { return false }
	qQuestions, _, qok := kszDNSQuestions(query)
	rQuestions, _, rok := kszDNSQuestions(response)
	if !qok || !rok || len(qQuestions) != len(rQuestions) { return false }
	for i := range qQuestions {
		if qQuestions[i] != rQuestions[i] { return false }
	}
	_, ok := kszDNSMessageEnd(response)
	return ok
}

func kszDNSQuestionEnd(msg []byte) (int, bool) {
	_, end, ok := kszDNSQuestions(msg)
	return end, ok
}

func kszTruncateDNSResponse(msg []byte, maxPayload int) ([]byte, bool) {
	end, ok := kszDNSQuestionEnd(msg)
	if !ok || maxPayload < 12 || end > maxPayload { return nil, false }
	out := append([]byte(nil), msg[:end]...)
	out[2] |= 0x02
	binary.BigEndian.PutUint16(out[6:8], 0)
	binary.BigEndian.PutUint16(out[8:10], 0)
	binary.BigEndian.PutUint16(out[10:12], 0)
	return out, true
}

func kszChecksum(data []byte) uint16 {
	var sum uint32
	for len(data) >= 2 { sum += uint32(binary.BigEndian.Uint16(data[:2])); data = data[2:] }
	if len(data) == 1 { sum += uint32(data[0]) << 8 }
	for sum>>16 != 0 { sum = (sum & 0xffff) + (sum >> 16) }
	return ^uint16(sum)
}

func kszBuildDNSReply(original, dns []byte) ([]byte, bool) {
	meta, ok := kszParseUDPDNSQuery(original)
	if !ok || len(dns) < 12 || len(dns) > kszDoHMaxDNS || dns[2]&0x80 == 0 { return nil, false }
	out := make([]byte, meta.ipHeaderLen+8+len(dns))
	copy(out[:meta.ipHeaderLen+8], original[:meta.ipHeaderLen+8])
	copy(out[meta.dnsOffset:], dns)
	// Reverse IP addresses and UDP ports.
	if meta.ipVersion == 4 {
		copy(out[12:16], original[16:20]); copy(out[16:20], original[12:16])
		binary.BigEndian.PutUint16(out[2:4], uint16(len(out)))
		out[10], out[11] = 0, 0
		binary.BigEndian.PutUint16(out[10:12], kszChecksum(out[:meta.ipHeaderLen]))
	} else {
		copy(out[8:24], original[24:40]); copy(out[24:40], original[8:24])
		binary.BigEndian.PutUint16(out[4:6], uint16(len(out)-40))
	}
	binary.BigEndian.PutUint16(out[meta.udpOffset:meta.udpOffset+2], 53)
	binary.BigEndian.PutUint16(out[meta.udpOffset+2:meta.udpOffset+4], binary.BigEndian.Uint16(original[meta.udpOffset:meta.udpOffset+2]))
	binary.BigEndian.PutUint16(out[meta.udpOffset+4:meta.udpOffset+6], uint16(8+len(dns)))
	out[meta.udpOffset+6], out[meta.udpOffset+7] = 0, 0
	var pseudo []byte
	if meta.ipVersion == 4 {
		pseudo = make([]byte, 12+8+len(dns))
		copy(pseudo[0:4], out[12:16]); copy(pseudo[4:8], out[16:20])
		pseudo[9] = 17; binary.BigEndian.PutUint16(pseudo[10:12], uint16(8+len(dns)))
		copy(pseudo[12:], out[meta.udpOffset:])
	} else {
		pseudo = make([]byte, 40+8+len(dns))
		copy(pseudo[0:16], out[8:24]); copy(pseudo[16:32], out[24:40])
		binary.BigEndian.PutUint32(pseudo[32:36], uint32(8+len(dns)))
		pseudo[39] = 17; copy(pseudo[40:], out[meta.udpOffset:])
	}
	checksum := kszChecksum(pseudo)
	if checksum == 0 { checksum = 0xffff }
	binary.BigEndian.PutUint16(out[meta.udpOffset+6:meta.udpOffset+8], checksum)
	return out, true
}

func kszDoHProviderRouted(device *Device, provider *kszDoHProvider) bool {
	if device == nil || provider == nil { return false }
	for _, literal := range provider.bootstrap {
		ip, err := netip.ParseAddr(literal)
		if err == nil && device.allowedips.Lookup(ip.AsSlice()) != nil { return true }
	}
	return false
}

func (device *Device) kszDoHBootstrapRouted() bool {
	for i := range kszDoHProviders {
		if kszDoHProviderRouted(device, &kszDoHProviders[i]) { return true }
	}
	return false
}

func kszGetDoHClient(device *Device, provider *kszDoHProvider) *http.Client {
	transport := &http.Transport{
		TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12, ServerName: provider.host},
		// Never reuse a resolver socket across AWG route/underlay changes.
		DisableKeepAlives: true,
		ForceAttemptHTTP2: false,
		DisableCompression: true,
		DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
			d := net.Dialer{Timeout: 2*time.Second, KeepAlive: 30*time.Second}
			if device == nil { return nil, errors.New("DOH_AWG_TUN_ROUTE_PROOF_CONTEXT_MISSING") }
			var errs []error
			for _, literal := range provider.bootstrap {
				ip, err := netip.ParseAddr(literal)
				if err != nil || device.allowedips.Lookup(ip.AsSlice()) == nil { continue }
				conn, err := d.DialContext(ctx, network, net.JoinHostPort(ip.String(), "443"))
				if err == nil {
					if device.kszDoHRouteProof.confirm(conn.LocalAddr(), conn.RemoteAddr(), time.Now()) {
						device.log.Verbosef("KSZ DoH route proof confirmed provider=%s", provider.id)
						return conn, nil
					}
					_ = conn.Close()
					err = errors.New("DOH_AWG_TUN_ROUTE_NOT_OBSERVED")
				}
				errs = append(errs, err)
			}
			if len(errs) == 0 { return nil, errors.New("DOH_PROVIDER_BOOTSTRAP_NOT_ROUTED") }
			return nil, errors.Join(errs...)
		},
	}
	return &http.Client{Transport: transport, Timeout: kszDoHTimeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
}

func kszDoHQueryProvider(device *Device, ctx context.Context, dns []byte, provider *kszDoHProvider) ([]byte, error) {
	if device == nil || provider == nil { return nil, errors.New("DOH_AWG_TUN_ROUTE_PROOF_CONTEXT_MISSING") }
	if !kszDoHProviderRouted(device, provider) { return nil, errors.New("DOH_PROVIDER_BOOTSTRAP_NOT_ROUTED") }
	ctx = context.WithValue(ctx, kszDoHRouteProofContextKey{}, device)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, provider.url, bytes.NewReader(dns))
	if err != nil { return nil, err }
	req.Header.Set("Accept", "application/dns-message")
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Cache-Control", "no-store")
	resp, err := kszGetDoHClient(device, provider).Do(req)
	if err != nil { return nil, err }
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK || resp.Header.Get("Content-Type") != "application/dns-message" { return nil, errors.New("DOH_RESPONSE_REJECTED") }
	body, err := io.ReadAll(io.LimitReader(resp.Body, kszDoHMaxDNS+1))
	if err != nil { return nil, err }
	if !kszValidateDNSResponse(dns, body) { return nil, errors.New("DOH_DNS_MESSAGE_INVALID") }
	return body, nil
}

// kszDoHQuery uses per-tunnel health-based provider selection. A failed
// endpoint is quarantined with bounded exponential backoff; the next eligible
// endpoint is tried without ever falling back to plaintext DNS.
func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {
	if device == nil { return nil, errors.New("DOH_AWG_TUN_ROUTE_PROOF_CONTEXT_MISSING") }
	if device.kszDNSCache != nil {
		if cached, ok := device.kszDNSCache.Get(dns, time.Now()); ok {
			device.log.Verbosef("KSZ DNS response cache hit")
			return cached, nil
		}
	}
	manager := device.kszDoHProviders
	if manager == nil { return nil, errors.New("DOH_PROVIDER_MANAGER_UNAVAILABLE") }
	excluded := make(map[string]bool, len(kszDoHProviders))
	var lastErr error
	for attempt := 0; attempt < len(kszDoHProviders); attempt++ {
		provider := manager.selectProvider(time.Now(), excluded)
		if provider == nil { break }
		excluded[provider.id] = true
		started := time.Now()
		attemptCtx, cancel := context.WithTimeout(ctx, kszDoHAttemptTimeout)
		response, err := kszDoHQueryProvider(device, attemptCtx, dns, provider)
		cancel()
		if err == nil {
			manager.reportSuccess(provider.id, time.Since(started))
			if device.kszClassifier != nil {
				device.kszClassifier.learnDNSResponse(dns, response, time.Now())
			}
			if device.kszDNSCache != nil {
				device.kszDNSCache.Put(dns, response, time.Now())
			}
			device.log.Verbosef("KSZ DoH provider selected provider=%s latency_ms=%d", provider.id, time.Since(started).Milliseconds())
			return response, nil
		}
		lastErr = err
		manager.reportFailure(provider.id, time.Now())
		device.log.Errorf("KSZ DoH provider failed provider=%s; trying next eligible provider: %v", provider.id, err)
		if ctx.Err() != nil { break }
	}
	if lastErr == nil { lastErr = errors.New("DOH_NO_HEALTHY_PROVIDER") }
	return nil, lastErr
}

func (device *Device) kszInterceptDNS(packet []byte) bool {
	meta, ok := kszParseUDPDNSQuery(packet)
	if !ok { return false }
	// Copy before the TUN read buffer is returned to the upstream packet pool.
	copyPacket := append([]byte(nil), packet[:meta.ipPayloadEnd]...)
	select {
	case device.kszDoHQueue <- copyPacket:
		return true
	default:
		device.log.Errorf("KSZ DoH queue full; DNS packet dropped (fail-closed)")
		return true
	}
}

var errKSZDoHRouteUnavailable = errors.New("KSZ_DOH_AWG_ROUTE_UNAVAILABLE")

// kszDoHQueryWithRouteCheck gates both sides of an asynchronous UDP DNS request.
// A route that disappears while DoH is in flight must never produce a TUN reply.
func kszDoHQueryWithRouteCheck(ctx context.Context, routeAvailable func() bool, query func(context.Context, []byte) ([]byte, error), dns []byte) ([]byte, error) {
	if routeAvailable == nil || !routeAvailable() {
		return nil, errKSZDoHRouteUnavailable
	}
	response, err := query(ctx, dns)
	if err != nil {
		return nil, err
	}
	if !routeAvailable() {
		return nil, errKSZDoHRouteUnavailable
	}
	return response, nil
}

// kszBuildDoHHealthProbe creates a valid, cache-resistant DNS question.
// NXDOMAIN is an acceptable DNS-layer answer: the probe measures DoH transport,
// TLS, endpoint availability and AWG routing, not public-name resolution.
func kszBuildDoHHealthProbe() []byte {
	return []byte{
		0x4b, 0x53, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00,
		0x00, 0x00, 0x00, 0x00,
		0x06, 'h', 'e', 'a', 'l', 't', 'h',
		0x03, 'k', 's', 'z',
		0x07, 'i', 'n', 'v', 'a', 'l', 'i', 'd',
		0x00, 0x00, 0x01, 0x00, 0x01,
	}
}

// kszDoHProbeWorker periodically checks each configured provider directly
// through the same AWG-bound, TUN-SYN-proven DoH transport as live queries.
// It never writes to the TUN and never changes the active provider on success.
func (device *Device) kszDoHProbeWorker() {
	timer := time.NewTimer(kszDoHProbeInitialDelay)
	defer timer.Stop()
	for {
		select {
		case <-device.kszDoHCtx.Done():
			return
		case <-timer.C:
		}
		if device.isUp() && device.kszDoHProviders != nil {
			for i := range kszDoHProviders {
				if device.kszDoHCtx.Err() != nil { return }
				provider := &kszDoHProviders[i]
				if !kszDoHProviderRouted(device, provider) { continue }
				underlayCtx, generation := device.kszDoHUnderlaySnapshot()
				if underlayCtx == nil || underlayCtx.Err() != nil { continue }
				started := time.Now()
				ctx, cancel := context.WithTimeout(underlayCtx, kszDoHAttemptTimeout)
				_, err := kszDoHQueryProvider(device, ctx, kszBuildDoHHealthProbe(), provider)
				cancel()
				if generation != device.kszDoHUnderlayGeneration.Load() || !device.isUp() {
					continue
				}
				if err != nil {
					if device.kszDoHProviders.reportProbeFailure(provider.id, started, time.Now()) {
						device.log.Errorf("KSZ DoH health probe failed provider=%s; endpoint quarantined with backoff: %v", provider.id, err)
					} else {
						device.log.Verbosef("KSZ DoH stale health probe failure ignored provider=%s: newer live query succeeded", provider.id)
					}
				} else {
					latency := time.Since(started)
					if device.kszDoHProviders.reportProbeSuccess(provider.id, started, time.Now(), latency) {
						device.log.Verbosef("KSZ DoH health probe passed provider=%s latency_ms=%d", provider.id, latency.Milliseconds())
					} else {
						device.log.Verbosef("KSZ DoH stale health probe success ignored provider=%s: newer live query failed", provider.id)
					}
				}
			}
		}
		timer.Reset(kszDoHProbeInterval)
	}
}

func (device *Device) kszDoHWorker() {
	for {
		select {
		case <-device.kszDoHCtx.Done():
			return
		case packet := <-device.kszDoHQueue:
			// Cancellation wins over queued work during AWG shutdown.
			if device.kszDoHCtx.Err() != nil { return }
			meta, ok := kszParseUDPDNSQuery(packet); if !ok { continue }
			query := packet[meta.dnsOffset:meta.dnsEnd]
			ctx, cancel := context.WithTimeout(device.kszDoHCtx, kszDoHTimeout)
			response, err := kszDoHQueryWithRouteCheck(ctx,
				func() bool { return device.isUp() && device.kszDoHBootstrapRouted() },
				func(ctx context.Context, dns []byte) ([]byte, error) { return kszDoHQuery(device, ctx, dns) },
				query)
			cancel()

			if err != nil {
				if errors.Is(err, errKSZDoHRouteUnavailable) {
					device.log.Errorf("KSZ DoH blocked or reply discarded because AWG route/state is unavailable (fail-closed)")
				} else {
					device.log.Errorf("KSZ DoH request failed; DNS packet dropped (fail-closed): %v", err)
				}
				continue
			}
			reply, ok := kszBuildDNSReply(packet, response); if !ok { continue }
			if mtu := int(device.tun.mtu.Load()); mtu > 0 && len(reply) > mtu {
				truncated, valid := kszTruncateDNSResponse(response, mtu-meta.ipHeaderLen-8)
				if !valid { device.log.Errorf("KSZ DoH reply exceeds TUN MTU and cannot be safely truncated"); continue }
				reply, ok = kszBuildDNSReply(packet, truncated)
				if !ok || len(reply) > mtu { device.log.Errorf("KSZ truncated DNS reply still exceeds TUN MTU"); continue }
			}
			device.kszTunWriteMu.Lock()
			// Recheck under the same lock used by Device.Close before touching the TUN.
			if device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {
				device.kszTunWriteMu.Unlock()
				device.log.Errorf("KSZ DoH reply discarded at TUN write boundary because AWG is stopping or its route is unavailable")
				continue
			}
			_, err = device.tun.device.Write([][]byte{reply}, 0)
			device.kszTunWriteMu.Unlock()
			if err != nil && !device.isClosed() { device.log.Errorf("KSZ DoH TUN reply injection failed: %v", err) }
		}
	}
}
