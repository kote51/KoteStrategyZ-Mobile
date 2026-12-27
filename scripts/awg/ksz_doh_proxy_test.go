// SPDX-License-Identifier: MIT
package device

import (
	"context"
	"encoding/binary"
	"errors"
	"net"
	"net/netip"
	"testing"
	"time"
)

func testKSZIPv4DNSQuery() []byte {
	p := make([]byte, 20+8+19)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	p[8], p[9] = 64, 17
	copy(p[12:16], []byte{10,0,0,2})
	copy(p[16:20], []byte{1,1,1,1})
	binary.BigEndian.PutUint16(p[20:22], 53000)
	binary.BigEndian.PutUint16(p[22:24], 53)
	binary.BigEndian.PutUint16(p[24:26], 27)
	binary.BigEndian.PutUint16(p[28:30], 0x1234)
	binary.BigEndian.PutUint16(p[30:32], 0x0100)
	binary.BigEndian.PutUint16(p[32:34], 1)
	p[40],p[41],p[42],p[43],p[44],p[45],p[46] = 1,'a',0,0,1,0,1
	return p
}

func TestKSZDoHInterceptsOnlyUDPQueriesToPort53(t *testing.T) {
	p := testKSZIPv4DNSQuery()
	if _, ok := kszParseUDPDNSQuery(p); !ok { t.Fatal("valid IPv4 DNS query rejected") }
	p[22], p[23] = 0x01, 0xbb
	if _, ok := kszParseUDPDNSQuery(p); ok { t.Fatal("non-DNS UDP packet intercepted") }
}

func TestKSZDoHBuildsIPv4ReplyWithSwappedTupleAndChecksums(t *testing.T) {
	q := testKSZIPv4DNSQuery()
	dns := append([]byte(nil), q[28:]...)
	dns[2] = 0x81
	reply, ok := kszBuildDNSReply(q, dns)
	if !ok { t.Fatal("reply construction failed") }
	if reply[12] != 1 || reply[16] != 10 { t.Fatal("IP addresses were not reversed") }
	if binary.BigEndian.Uint16(reply[20:22]) != 53 || binary.BigEndian.Uint16(reply[22:24]) != 53000 { t.Fatal("UDP ports were not reversed") }
	if kszChecksum(reply[:20]) != 0 { t.Fatal("invalid IPv4 header checksum") }
	if kszChecksum(append(append([]byte(nil), reply[12:20]...), append([]byte{0,17,0,27}, reply[20:]...)...)) != 0 { t.Fatal("invalid IPv4 UDP checksum") }
}

func TestKSZDoHRejectsFragmentedAndMalformedDNS(t *testing.T) {
	// A valid IPv4 first fragment: MF is set and the fragment payload is
	// 24 bytes (a multiple of eight), while the UDP length describes the
	// complete, reassembled datagram.
	p := testKSZIPv4DNSQuery()[:20+24]
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	p[6] = 0x20
	if _, ok := kszParseUDPDNSQuery(p); ok { t.Fatal("valid IPv4 DNS fragment accepted without reassembly") }
	p = testKSZIPv4DNSQuery()
	binary.BigEndian.PutUint16(p[24:26], 9000)
	if _, ok := kszParseUDPDNSQuery(p); ok { t.Fatal("oversized UDP length accepted") }
}


func testKSZIPv6DNSQueryWithHopByHop() []byte {
	p := make([]byte, 40+8+8+19)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], uint16(len(p)-40))
	p[6], p[7] = 0, 64 // Hop-by-Hop, hop limit
	copy(p[8:24], []byte{0x20,1,0x0d,0xb8,0,0,0,0,0,0,0,0,0,0,0,2})
	copy(p[24:40], []byte{0x20,1,0x0d,0xb8,0,0,0,0,0,0,0,0,0,0,0,1})
	p[40], p[41] = 17, 0 // UDP, 8-byte extension header
	binary.BigEndian.PutUint16(p[48:50], 53000)
	binary.BigEndian.PutUint16(p[50:52], 53)
	binary.BigEndian.PutUint16(p[52:54], 27)
	binary.BigEndian.PutUint16(p[56:58], 0x1234)
	binary.BigEndian.PutUint16(p[58:60], 0x0100)
	binary.BigEndian.PutUint16(p[60:62], 1)
	p[68],p[69],p[70],p[71],p[72],p[73],p[74] = 1,'a',0,0,1,0,1
	return p
}

func TestKSZDoHParsesIPv6HopByHopAndBuildsReply(t *testing.T) {
	q := testKSZIPv6DNSQueryWithHopByHop()
	meta, ok := kszParseUDPDNSQuery(q)
	if !ok || meta.ipVersion != 6 || meta.udpOffset != 48 { t.Fatal("IPv6 Hop-by-Hop DNS query not parsed") }
	dns := append([]byte(nil), q[56:75]...)
	dns[2] = 0x81
	reply, ok := kszBuildDNSReply(q, dns)
	if !ok { t.Fatal("IPv6 DNS reply construction failed") }
	if reply[8] != q[24] || reply[24] != q[8] { t.Fatal("IPv6 source/destination were not reversed") }
	if reply[40] != 17 || binary.BigEndian.Uint16(reply[48:50]) != 53 { t.Fatal("IPv6 extension header or UDP tuple was not preserved") }
}

func TestKSZDoHTruncatesOversizedDNSResponseSafely(t *testing.T) {
	q := testKSZIPv4DNSQuery()
	response := make([]byte, 300)
	copy(response, q[28:])
	response[2] = 0x81
	binary.BigEndian.PutUint16(response[6:8], 4)
	truncated, ok := kszTruncateDNSResponse(response, 64)
	if !ok { t.Fatal("valid DNS response could not be truncated") }
	if truncated[2]&0x02 == 0 { t.Fatal("TC flag not set") }
	if len(truncated) != 19 { t.Fatalf("unexpected truncated DNS length: %d", len(truncated)) }
	if binary.BigEndian.Uint16(truncated[6:8]) != 0 || binary.BigEndian.Uint16(truncated[8:10]) != 0 || binary.BigEndian.Uint16(truncated[10:12]) != 0 {
		t.Fatal("truncated response retained answer/authority/additional counts")
	}
}

func TestKSZDoHRejectsUnsupportedIPv6FragmentHeader(t *testing.T) {
	// Construct a structurally valid first IPv6 fragment carrying a UDP/53
	// header and the first eight DNS bytes. Fragment payload length is 16,
	// satisfying the IPv6 eight-byte fragment alignment requirement.
	p := make([]byte, 40+8+16)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], uint16(len(p)-40))
	p[6], p[7] = 44, 64
	copy(p[8:24], []byte{0x20,1,0x0d,0xb8,0,0,0,0,0,0,0,0,0,0,0,2})
	copy(p[24:40], []byte{0x20,1,0x0d,0xb8,0,0,0,0,0,0,0,0,0,0,0,1})
	p[40] = 17 // Fragment header's next-header is UDP.
	binary.BigEndian.PutUint16(p[42:44], 1) // First fragment, more fragments follow.
	binary.BigEndian.PutUint32(p[44:48], 0x12345678)
	binary.BigEndian.PutUint16(p[48:50], 53000)
	binary.BigEndian.PutUint16(p[50:52], 53)
	binary.BigEndian.PutUint16(p[52:54], 27) // Full UDP datagram length.
	if _, ok := kszParseUDPDNSQuery(p); ok { t.Fatal("valid IPv6 DNS fragment accepted without reassembly") }
}

func TestKSZDoHValidatesResponseAgainstOriginalQuery(t *testing.T) {
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	response := append([]byte(nil), query...)
	response[2] |= 0x80
	if !kszValidateDNSResponse(query, response) { t.Fatal("matching DNS response rejected") }

	bad := append([]byte(nil), response...)
	bad[1]++
	if kszValidateDNSResponse(query, bad) { t.Fatal("transaction ID mismatch accepted") }
	bad = append([]byte(nil), response...)
	bad[2] = 0x89 // QR plus a different opcode
	if kszValidateDNSResponse(query, bad) { t.Fatal("opcode mismatch accepted") }
	bad = append([]byte(nil), response...)
	bad[13] = 'b'
	if kszValidateDNSResponse(query, bad) { t.Fatal("question name mismatch accepted") }
	bad = append([]byte(nil), response...)
	bad[2] &^= 0x80
	if kszValidateDNSResponse(query, bad) { t.Fatal("packet without QR bit accepted") }
}

func TestKSZDoHValidatesDNSRecordBoundariesAndTrailingBytes(t *testing.T) {
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	response := append([]byte(nil), query...)
	response[2] |= 0x80
	// One A answer whose owner is a compression pointer to the question name.
	answer := []byte{0xc0, 0x0c, 0x00, 0x01, 0x00, 0x01, 0, 0, 0, 60, 0, 4, 192, 0, 2, 1}
	response = append(response, answer...)
	binary.BigEndian.PutUint16(response[6:8], 1)
	if !kszValidateDNSResponse(query, response) { t.Fatal("valid compressed answer rejected") }

	bad := append([]byte(nil), response...)
	bad[len(bad)-1] = 1
	binary.BigEndian.PutUint16(bad[len(bad)-6:len(bad)-4], 20) // RDLENGTH exceeds message
	if kszValidateDNSResponse(query, bad) { t.Fatal("truncated resource record accepted") }
	bad = append(append([]byte(nil), response...), 0)
	if kszValidateDNSResponse(query, bad) { t.Fatal("trailing bytes accepted") }
}

func TestKSZDoHRejectsMalformedQueriesAndCompressionLoops(t *testing.T) {
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	if !kszValidateDNSQuery(query) { t.Fatal("valid DNS query rejected") }
	bad := append([]byte(nil), query...)
	bad[12], bad[13] = 0xc0, 0x0c // self-referential compression pointer
	if kszValidateDNSQuery(bad) { t.Fatal("compression loop accepted") }
	bad = append([]byte(nil), query...)
	bad[2] = 0x80
	if kszValidateDNSQuery(bad) { t.Fatal("query with QR bit accepted") }
	bad = append([]byte(nil), query...)
	bad[3] = 0x40
	if kszValidateDNSQuery(bad) { t.Fatal("reserved DNS Z bit accepted") }
}

func TestKSZInternalDNSForwardingExemptionIsExactAndConservative(t *testing.T) {
	for _, literal := range []string{
		"1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001",
		"8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844",
	} {
		ip := netip.MustParseAddr(literal)
		if !kszIsInternalDNSForwardingExempt(ip, 443) {
			t.Errorf("DoH bootstrap endpoint %s:443 was not exempted", literal)
		}
		if kszIsInternalDNSForwardingExempt(ip, 53) {
			t.Errorf("DoH bootstrap endpoint %s:53 was incorrectly exempted", literal)
		}
	}
	for _, tc := range []struct{ ip string; port uint16 }{
		{"1.1.1.1", 80}, {"1.1.1.2", 443}, {"8.8.8.8", 8443},
		{"2001:4860:4860::8889", 443}, {"2001:db8::1", 443},
	} {
		if kszIsInternalDNSForwardingExempt(netip.MustParseAddr(tc.ip), tc.port) {
			t.Errorf("unrelated endpoint %s:%d was exempted", tc.ip, tc.port)
		}
	}
}

func testKSZDoHBootstrapSYN(sourcePort uint16) []byte {
	packet := make([]byte, 40)
	packet[0], packet[8], packet[9] = 0x45, 64, 6
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	copy(packet[12:16], []byte{10, 0, 0, 2})
	copy(packet[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(packet[20:22], sourcePort)
	binary.BigEndian.PutUint16(packet[22:24], 443)
	packet[32], packet[33] = 0x50, 0x02 // TCP header length 20, SYN without ACK.
	return packet
}

func TestKSZDoHRouteProofRequiresMatchingTUNObservedSYN(t *testing.T) {
	proof := kszDoHRouteProof{}
	now := time.Now()
	local := &net.TCPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 53001}
	remote := &net.TCPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 443}
	if proof.confirm(local, remote, now) { t.Fatal("socket accepted without a TUN-observed SYN") }
	proof.observe(testKSZDoHBootstrapSYN(53001), now)
	if !proof.confirm(local, remote, now.Add(time.Millisecond)) { t.Fatal("matching TUN-observed bootstrap SYN was not confirmed") }
	if proof.confirm(local, remote, now.Add(2*time.Millisecond)) { t.Fatal("route proof was reused by a second socket") }
}

func TestKSZDoHRouteProofRejectsWrongFlowAndExpires(t *testing.T) {
	proof := kszDoHRouteProof{}
	now := time.Now()
	proof.observe(testKSZDoHBootstrapSYN(53002), now)
	wrongPort := &net.TCPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 53003}
	remote := &net.TCPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 443}
	if proof.confirm(wrongPort, remote, now) { t.Fatal("different local source port matched the route proof") }
	local := &net.TCPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 53002}
	if proof.confirm(local, remote, now.Add(kszDoHRouteProofTTL+time.Millisecond)) { t.Fatal("expired route proof was accepted") }

	badFlags := testKSZDoHBootstrapSYN(53004)
	badFlags[33] = 0x12 // SYN+ACK is not an outbound connection-opening SYN.
	proof.observe(badFlags, now)
	if proof.confirm(&net.TCPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 53004}, remote, now) { t.Fatal("SYN+ACK packet was accepted as an outbound route proof") }
}

func TestKSZDoHRouteProofIsBounded(t *testing.T) {
	proof := kszDoHRouteProof{}
	now := time.Now()
	for i := 0; i < kszDoHRouteProofMaxEntries; i++ {
		proof.observe(testKSZDoHBootstrapSYN(uint16(10000+i)), now)
	}
	proof.observe(testKSZDoHBootstrapSYN(20000), now)
	if len(proof.observed) != kszDoHRouteProofMaxEntries { t.Fatalf("route proof entries=%d, want cap %d", len(proof.observed), kszDoHRouteProofMaxEntries) }
	if proof.confirm(&net.TCPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 20000}, &net.TCPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 443}, now) {
		t.Fatal("route proof tracker accepted an entry beyond its fixed capacity")
	}
}


func TestKSZDoHProviderCatalogAndFailover(t *testing.T) {
	if len(kszDoHProviders) != 2 {
		t.Fatalf("provider count=%d, want 2", len(kszDoHProviders))
	}
	seen := make(map[string]bool)
	for _, provider := range kszDoHProviders {
		if provider.id == "" || provider.host == "" || provider.url != "https://"+provider.host+"/dns-query" || len(provider.bootstrap) == 0 {
			t.Fatalf("invalid DoH provider definition: %+v", provider)
		}
		if seen[provider.id] { t.Fatalf("duplicate DoH provider id %q", provider.id) }
		seen[provider.id] = true
		for _, literal := range provider.bootstrap {
			ip, err := netip.ParseAddr(literal)
			if err != nil || !kszIsDoHBootstrapIP(ip) { t.Fatalf("provider %s has invalid bootstrap %q", provider.id, literal) }
		}
	}

	manager := newKSZDoHProviderManager()
	now := time.Unix(1_800_000_000, 0)
	first := manager.selectProvider(now, nil)
	if first == nil || first.id != "cloudflare" { t.Fatalf("initial provider=%v, want cloudflare primary", first) }
	manager.reportFailure(first.id, now)
	second := manager.selectProvider(now, nil)
	if second == nil || second.id != "google" { t.Fatalf("backup provider=%v, want google after cloudflare failure", second) }
	manager.reportSuccess(second.id, 125*time.Millisecond)
	active := manager.selectProvider(now, nil)
	if active == nil || active.id != second.id { t.Fatalf("healthy active provider=%v, want %s", active, second.id) }
}

func TestKSZDoHProviderHistoryIsBoundedAndRedacted(t *testing.T) {
	manager := newKSZDoHProviderManager()
	now := time.Unix(1_800_000_000, 0)
	manager.reportFailure("cloudflare", now)
	manager.reportProbeSuccess("cloudflare", now.Add(time.Second), now.Add(2*time.Second), 80*time.Millisecond)
	manager.reportSuccess("google", 125*time.Millisecond)
	events := manager.historySnapshot()
	if len(events) != 3 { t.Fatalf("history length=%d, want 3", len(events)) }
	if events[0].Outcome != "failure" || events[0].Reason != "live_query_or_probe_failed" || events[0].RetryAfter.IsZero() {
		t.Fatalf("failure event lacks reason/cooldown: %+v", events[0])
	}
	if events[1].Outcome != "probe_success" || events[1].Reason != "background_health_probe" {
		t.Fatalf("probe recovery event missing: %+v", events[1])
	}
	if events[2].Provider != "google" || events[2].Outcome != "success" || !events[2].Switched || events[2].ActiveProvider != "google" {
		t.Fatalf("resolver switch event missing: %+v", events[2])
	}
	for i := 0; i < kszDoHHistoryLimit+5; i++ {
		manager.reportProbeSuccess("cloudflare", now.Add(time.Duration(i+1)*time.Second), now.Add(time.Duration(i+2)*time.Second), time.Duration(i+1)*time.Millisecond)
	}
	if got := len(manager.historySnapshot()); got != kszDoHHistoryLimit {
		t.Fatalf("history length=%d, want bounded %d", got, kszDoHHistoryLimit)
	}
	// Returned snapshots must not alias mutable manager storage.
	snapshot := manager.historySnapshot()
	snapshot[0].Provider = "mutated"
	if manager.historySnapshot()[0].Provider == "mutated" { t.Fatal("history snapshot aliases manager storage") }
}

func TestKSZDoHProviderBackoffAndExclusion(t *testing.T) {
	manager := newKSZDoHProviderManager()
	now := time.Unix(1_800_000_000, 0)
	first := manager.selectProvider(now, nil)
	if first == nil { t.Fatal("no initial provider") }
	manager.reportFailure(first.id, now)
	if got := manager.selectProvider(now, map[string]bool{ "google": true }); got != nil {
		t.Fatalf("failed provider was not quarantined during backoff: %s", got.id)
	}
	retry := manager.selectProvider(now.Add(kszDoHProviderBackoff), map[string]bool{ "google": true, "quad9": true, "adguard": true })
	if retry == nil || retry.id != first.id { t.Fatalf("failed provider did not become eligible after bounded backoff: %v", retry) }
}


func testKSZDoHIPv6BootstrapSYN(sourcePort uint16) []byte {
	packet := make([]byte, 60)
	packet[0], packet[6], packet[7] = 0x60, 6, 64
	binary.BigEndian.PutUint16(packet[4:6], 20)
	source := netip.MustParseAddr("2001:db8::2")
	destination := netip.MustParseAddr("2606:4700:4700::1111")
	copy(packet[8:24], source.AsSlice())
	copy(packet[24:40], destination.AsSlice())
	binary.BigEndian.PutUint16(packet[40:42], sourcePort)
	binary.BigEndian.PutUint16(packet[42:44], 443)
	packet[52], packet[53] = 0x50, 0x02
	return packet
}

func TestKSZDoHRouteProofSupportsIPv6Bootstrap(t *testing.T) {
	proof := kszDoHRouteProof{}
	now := time.Now()
	local := &net.TCPAddr{IP: net.ParseIP("2001:db8::2"), Port: 53005}
	remote := &net.TCPAddr{IP: net.ParseIP("2606:4700:4700::1111"), Port: 443}
	if proof.confirm(local, remote, now) { t.Fatal("IPv6 socket accepted without a TUN-observed SYN") }
	proof.observe(testKSZDoHIPv6BootstrapSYN(53005), now)
	if !proof.confirm(local, remote, now.Add(time.Millisecond)) {
		t.Fatal("matching IPv6 TUN-observed bootstrap SYN was not confirmed")
	}
}

func TestKSZDoHUDPQueryBlockedWhenAWGRouteUnavailable(t *testing.T) {
	called := false
	_, err := kszDoHQueryWithRouteCheck(context.Background(), func() bool { return false }, func(context.Context, []byte) ([]byte, error) {
		called = true
		return []byte("response"), nil
	}, []byte("query"))
	if !errors.Is(err, errKSZDoHRouteUnavailable) { t.Fatalf("error=%v, want AWG route unavailable", err) }
	if called { t.Fatal("DoH query ran without an available AWG route") }
}

func TestKSZDoHUDropsResponseWhenAWGRouteChangesDuringQuery(t *testing.T) {
	routeAvailable := true
	queryCalled := false
	response, err := kszDoHQueryWithRouteCheck(context.Background(), func() bool { return routeAvailable }, func(_ context.Context, dns []byte) ([]byte, error) {
		queryCalled = true
		routeAvailable = false // Simulate tunnel/route loss while the DoH request is in flight.
		return []byte("valid DNS response"), nil
	}, []byte("valid DNS query"))
	if !queryCalled { t.Fatal("DoH query was not started while the route was available") }
	if !errors.Is(err, errKSZDoHRouteUnavailable) { t.Fatalf("error=%v, want route-loss rejection", err) }
	if response != nil { t.Fatal("DNS response was returned after the AWG route disappeared") }
}

func TestKSZDoHRejectsNonInitialIPv4AndIPv6UDPFragments(t *testing.T) {
	// IPv4 non-initial fragment: the UDP header is absent, so the parser
	// must never mistake arbitrary fragment payload for a complete DNS query.
	v4 := make([]byte, 20+8)
	v4[0], v4[8], v4[9] = 0x45, 64, 17
	binary.BigEndian.PutUint16(v4[2:4], uint16(len(v4)))
	binary.BigEndian.PutUint16(v4[4:6], 0x4321)
	binary.BigEndian.PutUint16(v4[6:8], 1) // Non-zero fragment offset.
	copy(v4[12:16], []byte{10, 0, 0, 2})
	copy(v4[16:20], []byte{1, 1, 1, 1})
	if _, ok := kszParseUDPDNSQuery(v4); ok {
		t.Fatal("non-initial IPv4 UDP fragment was accepted as a DNS query")
	}

	// IPv6 non-initial fragment: the Fragment header identifies UDP as the
	// original next header, but the fragment itself has no UDP header.
	v6 := make([]byte, 40+8+8)
	v6[0], v6[6], v6[7] = 0x60, 44, 64
	binary.BigEndian.PutUint16(v6[4:6], uint16(len(v6)-40))
	copy(v6[8:24], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(v6[24:40], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})
	v6[40] = 17 // Fragment header's next-header is UDP.
	binary.BigEndian.PutUint16(v6[42:44], 8) // Non-zero fragment offset.
	binary.BigEndian.PutUint32(v6[44:48], 0x87654321)
	if _, ok := kszParseUDPDNSQuery(v6); ok {
		t.Fatal("non-initial IPv6 UDP fragment was accepted as a DNS query")
	}
}


func TestKSZDoHRouteProofResetInvalidatesObservedSockets(t *testing.T) {
	proof := kszDoHRouteProof{}
	now := time.Now()
	local := &net.TCPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 53005}
	remote := &net.TCPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 443}
	proof.observe(testKSZDoHBootstrapSYN(53005), now)
	proof.reset()
	if proof.confirm(local, remote, now.Add(time.Millisecond)) {
		t.Fatal("route proof survived an underlay generation change")
	}
}

func TestKSZUnderlayChangeCancelsOldResolverContext(t *testing.T) {
	device := &Device{}
	device.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())
	device.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)
	oldContext := device.kszUnderlayCtx
	oldGeneration := device.kszDoHUnderlayGeneration.Load()

	device.NotifyUnderlayChanged()
	if oldContext.Err() == nil {
		t.Fatal("old underlay resolver context was not canceled")
	}
	newContext, generation := device.kszDoHUnderlaySnapshot()
	if newContext == nil || newContext.Err() != nil {
		t.Fatal("new underlay resolver context was not created")
	}
	if generation != oldGeneration+1 {
		t.Fatalf("underlay generation=%d, want %d", generation, oldGeneration+1)
	}
	device.kszDoHStopUnderlay()
	device.kszDoHCancel()
}

func TestKSZUnderlayChangeCancelsInFlightDoHQuery(t *testing.T) {
	device := &Device{}
	device.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())
	device.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)
	underlayContext, generation := device.kszDoHUnderlaySnapshot()
	queryDone := make(chan error, 1)
	queryStarted := make(chan struct{})
	go func() {
		ctx, cancel := context.WithTimeout(underlayContext, time.Minute)
		defer cancel()
		_, err := kszDoHQueryWithRouteCheck(ctx,
			func() bool { return generation == device.kszDoHUnderlayGeneration.Load() },
			func(ctx context.Context, _ []byte) ([]byte, error) {
				close(queryStarted)
				<-ctx.Done()
				return nil, ctx.Err()
			},
			[]byte{1},
		)
		queryDone <- err
	}()

	<-queryStarted
	device.NotifyUnderlayChanged()
	select {
	case err := <-queryDone:
		if err == nil {
			t.Fatal("in-flight DoH query survived underlay cancellation")
		}
	case <-time.After(time.Second):
		t.Fatal("in-flight DoH query did not cancel promptly after underlay change")
	}
	device.kszDoHStopUnderlay()
	device.kszDoHCancel()
}

func TestKSZDoHHealthProbeIsValidDNSQuestion(t *testing.T) {
	probe := kszBuildDoHHealthProbe()
	if !kszValidateDNSQuery(probe) {
		t.Fatal("health probe is not a valid DNS query")
	}
	questions, _, ok := kszDNSQuestions(probe)
	if !ok || len(questions) != 1 || questions[0].name != "\x06health\x03ksz\x07invalid\x00" || questions[0].qtype != 1 || questions[0].qclass != 1 {
		t.Fatalf("unexpected health probe question: %+v", questions)
	}
}

func TestKSZDoHProbeSuccessDoesNotStealActiveProvider(t *testing.T) {
	manager := newKSZDoHProviderManager()
	now := time.Unix(1_800_000_000, 0)
	manager.reportSuccess("google", 120*time.Millisecond)
	manager.reportFailure("cloudflare", now)
	manager.reportProbeSuccess("cloudflare", now.Add(time.Second), now.Add(2*time.Second), 80*time.Millisecond)
	active := manager.selectProvider(now, nil)
	if active == nil || active.id != "google" {
		t.Fatalf("health probe changed active provider: got %v, want google", active)
	}
	manager.mu.Lock()
	state := manager.health["cloudflare"]
	manager.mu.Unlock()
	if state.failures != 0 || !state.retryAfter.IsZero() || state.latency != 80*time.Millisecond {
		t.Fatalf("probe success did not restore provider health: %+v", state)
	}
}


func TestKSZDoHStaleProbeFailureCannotOverrideLiveSuccess(t *testing.T) {
	manager := newKSZDoHProviderManager()
	started := time.Now().Add(-time.Second)
	manager.reportSuccess("cloudflare", 45*time.Millisecond)

	if applied := manager.reportProbeFailure("cloudflare", started, time.Now()); applied {
		t.Fatal("stale probe failure overrode a newer live DNS success")
	}
	manager.mu.Lock()
	state, active := manager.health["cloudflare"], manager.active
	manager.mu.Unlock()
	if state.failures != 0 || !state.retryAfter.IsZero() || active != "cloudflare" || !state.lastSuccess.After(started) {
		t.Fatalf("stale probe changed healthy provider state: state=%+v active=%q", state, active)
	}
	events := manager.historySnapshot()
	if len(events) == 0 || events[len(events)-1].Outcome != "probe_failure_ignored" ||
		events[len(events)-1].ActiveProvider != "cloudflare" || events[len(events)-1].Switched {
		t.Fatalf("ignored stale probe was not recorded without changing active provider: %+v", events)
	}
}

// ADR-0009: neither stale probe success nor failure may supersede newer live DNS evidence.
func TestKSZDoHStaleProbeSuccessCannotOverrideLiveFailure(t *testing.T) {
	manager := newKSZDoHProviderManager()
	probeStarted := time.Now()
	manager.reportFailure("cloudflare", probeStarted.Add(time.Millisecond))
	finished := time.Now().Add(time.Millisecond)
	if applied := manager.reportProbeSuccess("cloudflare", probeStarted, finished, 40*time.Millisecond); applied {
		t.Fatal("stale probe success cleared a newer live DNS failure")
	}
	manager.mu.Lock()
	state, active := manager.health["cloudflare"], manager.active
	manager.mu.Unlock()
	if state.failures != 1 || !state.retryAfter.After(finished) || !state.lastSuccess.IsZero() {
		t.Fatalf("stale probe changed quarantined provider state: state=%+v", state)
	}
	if active != "" {
		t.Fatalf("stale probe success changed active provider: %q", active)
	}
	events := manager.historySnapshot()
	if len(events) < 2 || events[len(events)-1].Outcome != "probe_success_ignored" ||
		events[len(events)-1].Reason != "newer_live_dns_failure" {
		t.Fatalf("ignored stale probe success was not recorded: %+v", events)
	}
}

func TestKSZDoHProbeSuccessClearsOlderFailure(t *testing.T) {
	manager := newKSZDoHProviderManager()
	manager.reportFailure("cloudflare", time.Now().Add(-time.Second))
	started := time.Now()
	finished := started.Add(time.Millisecond)
	if applied := manager.reportProbeSuccess("cloudflare", started, finished, 40*time.Millisecond); !applied {
		t.Fatal("current successful probe did not clear an older failure")
	}
	manager.mu.Lock()
	state := manager.health["cloudflare"]
	manager.mu.Unlock()
	if state.failures != 0 || !state.retryAfter.IsZero() || !state.lastSuccess.Equal(finished) {
		t.Fatalf("current probe success did not refresh provider state: %+v", state)
	}
}

func TestKSZDoHProbeFailureQuarantinesWithoutNewerLiveSuccess(t *testing.T) {
	manager := newKSZDoHProviderManager()
	manager.active = "cloudflare"
	started := time.Now().Add(-time.Second)
	finished := time.Now()
	if applied := manager.reportProbeFailure("cloudflare", started, finished); !applied {
		t.Fatal("current probe failure was unexpectedly ignored")
	}
	manager.mu.Lock()
	state, active := manager.health["cloudflare"], manager.active
	manager.mu.Unlock()
	if state.failures != 1 || !state.retryAfter.After(finished) || active != "" {
		t.Fatalf("probe failure did not quarantine provider: state=%+v active=%q", state, active)
	}
	events := manager.historySnapshot()
	if len(events) != 1 || events[0].Outcome != "probe_failure" || events[0].Reason != "background_health_probe_failed" {
		t.Fatalf("current probe failure event missing: %+v", events)
	}
}
