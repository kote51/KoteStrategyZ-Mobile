// SPDX-License-Identifier: MIT
package device

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"testing"
	"net/netip"
	"sync/atomic"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
)

func testKSZIPv4TCPDNSPacket() []byte {
	p := make([]byte, 40)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	p[8], p[9] = 64, 6
	copy(p[12:16], []byte{10, 0, 0, 2})
	copy(p[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(p[20:22], 53000)
	binary.BigEndian.PutUint16(p[22:24], 53)
	p[32] = 0x50
	return p
}

func testKSZIPv6TCPDNSPacket() []byte {
	p := make([]byte, 60)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], 20)
	p[6], p[7] = 6, 64
	copy(p[8:24], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(p[24:40], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 53})
	binary.BigEndian.PutUint16(p[40:42], 53000)
	binary.BigEndian.PutUint16(p[42:44], 53)
	p[52] = 0x50
	return p
}

func TestKSZTCPDNSPacketParserIPv4AndIPv6(t *testing.T) {
	v4 := testKSZIPv4TCPDNSPacket()
	meta, ok := kszParseTCPDNSPacket(v4)
	if !ok || meta.protocol != header.IPv4ProtocolNumber || meta.destination.String() != "1.1.1.1" || meta.packetEnd != len(v4) {
		t.Fatal("valid IPv4 TCP/53 packet was not recognized")
	}
	v6 := testKSZIPv6TCPDNSPacket()
	meta, ok = kszParseTCPDNSPacket(v6)
	if !ok || meta.protocol != header.IPv6ProtocolNumber || meta.destination.String() != "2001:db8::35" || meta.packetEnd != len(v6) {
		t.Fatal("valid IPv6 TCP/53 packet was not recognized")
	}
}

func testKSZIPv4TCPDNSFirstFragment() []byte {
	p := testKSZIPv4TCPDNSPacket()
	binary.BigEndian.PutUint16(p[4:6], 0x1234)
	binary.BigEndian.PutUint16(p[6:8], 0x2000)
	return p
}

func testKSZIPv4TCPDNSContinuation() []byte {
	p := make([]byte, 28)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	binary.BigEndian.PutUint16(p[4:6], 0x1234)
	binary.BigEndian.PutUint16(p[6:8], 1) // fragment offset: 8 bytes
	p[8], p[9] = 64, 6
	copy(p[12:16], []byte{10, 0, 0, 2})
	copy(p[16:20], []byte{1, 1, 1, 1})
	return p
}

func testKSZIPv6TCPDNSFirstFragment() []byte {
	p := make([]byte, 68)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], 28)
	p[6], p[7] = 44, 64
	copy(p[8:24], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(p[24:40], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 53})
	p[40] = 6
	binary.BigEndian.PutUint16(p[42:44], 1) // first fragment, more fragments
	binary.BigEndian.PutUint32(p[44:48], 0x12345678)
	binary.BigEndian.PutUint16(p[48:50], 53000)
	binary.BigEndian.PutUint16(p[50:52], 53)
	p[60] = 0x50
	return p
}

func testKSZIPv6TCPDNSContinuation() []byte {
	p := make([]byte, 56)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], 16)
	p[6], p[7] = 44, 64
	copy(p[8:24], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(p[24:40], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 53})
	p[40] = 6
	binary.BigEndian.PutUint16(p[42:44], 8) // non-first fragment offset
	binary.BigEndian.PutUint32(p[44:48], 0x12345678)
	return p
}

func TestKSZTCPDNSPacketParserRejectsOtherTrafficAndTracksFragments(t *testing.T) {
	p := testKSZIPv4TCPDNSPacket()
	binary.BigEndian.PutUint16(p[22:24], 443)
	if _, ok := kszParseTCPDNSPacket(p); ok {
		t.Fatal("non-DNS TCP packet was intercepted")
	}

	first4, ok := kszParseTCPDNSPacket(testKSZIPv4TCPDNSFirstFragment())
	if !ok || !first4.fragmented || !first4.firstFragment || first4.fragmentKey.identification != 0x1234 {
		t.Fatal("IPv4 first DNS fragment was not recognized")
	}
	next4, ok := kszParseTCPDNSPacket(testKSZIPv4TCPDNSContinuation())
	if !ok || !next4.fragmented || next4.firstFragment || next4.fragmentKey != first4.fragmentKey || next4.destination.String() != "1.1.1.1" {
		t.Fatal("IPv4 continuation fragment lost its destination or correlation key")
	}

	first6, ok := kszParseTCPDNSPacket(testKSZIPv6TCPDNSFirstFragment())
	if !ok || !first6.fragmented || !first6.firstFragment || first6.fragmentKey.identification != 0x12345678 {
		t.Fatal("IPv6 first DNS fragment was not recognized")
	}
	next6, ok := kszParseTCPDNSPacket(testKSZIPv6TCPDNSContinuation())
	if !ok || !next6.fragmented || next6.firstFragment || next6.fragmentKey != first6.fragmentKey || next6.destination.String() != "2001:db8::35" {
		t.Fatal("IPv6 continuation fragment lost its destination or correlation key")
	}
}

func TestKSZTCPDNSFragmentTrackerIsBoundedAndExpires(t *testing.T) {
	var tracker kszTCPDNSFragmentTracker
	now := time.Now()
	key := kszTCPDNSFragmentKey{version: 4, source: netip.MustParseAddr("10.0.0.2"), destination: netip.MustParseAddr("1.1.1.1"), identification: 7}
	if !tracker.rememberFirst(key, now) || !tracker.observeContinuation(key, now.Add(29*time.Second)) {
		t.Fatal("in-order DNS fragment set was not retained")
	}
	tracker.mu.Lock()
	tracker.prune(now.Add(60 * time.Second))
	_, retained := tracker.entries[key]
	tracker.mu.Unlock()
	if retained { t.Fatal("expired fragment key was retained after its refreshed deadline") }
	for i := uint32(0); i < 256; i++ {
		k := key
		k.identification = i + 100
		if !tracker.rememberFirst(k, now) {
			t.Fatalf("fragment tracker filled unexpectedly at entry %d", i)
		}
	}
	overflow := key
	overflow.identification = 1000
	if tracker.rememberFirst(overflow, now) {
		t.Fatal("fragment tracker accepted more than its fixed capacity")
	}
}

func TestKSZTCPDNSOutOfOrderFragmentsStayOnOneAWGPath(t *testing.T) {
	var tracker kszTCPDNSFragmentTracker
	now := time.Now()
	key := kszTCPDNSFragmentKey{version: 4, source: netip.MustParseAddr("10.0.0.2"), destination: netip.MustParseAddr("1.1.1.1"), identification: 99}
	if tracker.observeContinuation(key, now) { t.Fatal("orphan continuation was diverted to the local proxy") }
	if tracker.rememberFirst(key, now.Add(time.Millisecond)) { t.Fatal("first fragment was diverted after its continuation already used AWG") }
	if tracker.observeContinuation(key, now.Add(2*time.Millisecond)) { t.Fatal("later continuation changed route after out-of-order fallback") }

	ordered := key
	ordered.identification++
	if !tracker.rememberFirst(ordered, now) || !tracker.observeContinuation(ordered, now.Add(time.Millisecond)) {
		t.Fatal("in-order DNS fragments were not admitted to the local TCP proxy")
	}
}

func TestKSZTCPDNSAcceptsShortFirstFragmentsWithDNSDestinationPort(t *testing.T) {
	v4 := make([]byte, 28) // IPv4 header plus first 8 bytes of TCP.
	v4[0], v4[8], v4[9] = 0x45, 64, 6
	binary.BigEndian.PutUint16(v4[2:4], uint16(len(v4)))
	binary.BigEndian.PutUint16(v4[6:8], 0x2000)
	copy(v4[12:16], []byte{10, 0, 0, 2})
	copy(v4[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(v4[22:24], 53)
	meta, ok := kszParseTCPDNSPacket(v4)
	if !ok || !meta.firstFragment || !meta.fragmented { t.Fatal("short IPv4 first fragment was not recognized") }

	v6 := make([]byte, 56) // IPv6 header, fragment header, first 8 bytes of TCP.
	v6[0], v6[6], v6[7] = 0x60, 44, 64
	binary.BigEndian.PutUint16(v6[4:6], 16)
	copy(v6[8:24], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(v6[24:40], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 53})
	v6[40] = 6
	binary.BigEndian.PutUint16(v6[42:44], 1)
	binary.BigEndian.PutUint32(v6[44:48], 0xabcdef01)
	binary.BigEndian.PutUint16(v6[50:52], 53)
	meta, ok = kszParseTCPDNSPacket(v6)
	if !ok || !meta.firstFragment || !meta.fragmented { t.Fatal("short IPv6 first fragment was not recognized") }
}

func TestKSZTCPDNSLengthPrefixedQueryRoundTrip(t *testing.T) {
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	var wire bytes.Buffer
	binary.Write(&wire, binary.BigEndian, uint16(len(query)))
	wire.Write(query)
	got, err := kszReadTCPDNSMessage(&wire)
	if err != nil || !bytes.Equal(got, query) {
		t.Fatalf("valid TCP DNS query rejected: %v", err)
	}

	var response bytes.Buffer
	if err := kszWriteTCPDNSMessage(&response, query); err != nil {
		t.Fatalf("valid framed DNS response write failed: %v", err)
	}
	if !bytes.Equal(response.Bytes()[2:], query) || int(binary.BigEndian.Uint16(response.Bytes()[:2])) != len(query) {
		t.Fatal("DNS TCP length prefix or payload mismatch")
	}
}

func TestKSZTCPDNSRejectsInvalidLengthsAndTruncatedFrames(t *testing.T) {
	for _, n := range []uint16{0, 11, kszDoHMaxDNS + 1} {
		var wire bytes.Buffer
		binary.Write(&wire, binary.BigEndian, n)
		if _, err := kszReadTCPDNSMessage(&wire); !errors.Is(err, errKSZTCPDNSInvalidFrame) {
			t.Fatalf("length %d was not rejected as invalid: %v", n, err)
		}
	}
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	var truncated bytes.Buffer
	binary.Write(&truncated, binary.BigEndian, uint16(len(query)))
	truncated.Write(query[:len(query)-1])
	if _, err := kszReadTCPDNSMessage(&truncated); err == nil {
		t.Fatal("truncated TCP DNS frame was accepted")
	}
	if err := kszWriteTCPDNSMessage(&truncated, make([]byte, kszDoHMaxDNS+1)); !errors.Is(err, errKSZTCPDNSInvalidFrame) {
		t.Fatalf("oversized TCP DNS response was not rejected: %v", err)
	}
}

func TestKSZTCPDNSPacketParserBoundsTrailingPadding(t *testing.T) {
	packet := append(testKSZIPv4TCPDNSPacket(), 0xaa, 0xbb, 0xcc)
	meta, ok := kszParseTCPDNSPacket(packet)
	if !ok { t.Fatal("valid packet with trailing TUN padding was rejected") }
	if meta.packetEnd != 40 { t.Fatalf("IP packet boundary=%d, want 40", meta.packetEnd) }
}

func TestKSZTCPDNSProxyStartsDualStackListener(t *testing.T) {
	proxy, err := newKSZTCPDNSProxy(nil, 1500)
	if err != nil { t.Fatalf("dual-stack TCP DNS proxy failed to start: %v", err) }
	defer proxy.Close()
	if len(proxy.listeners) != 1 { t.Fatalf("listener count=%d, want one dual-stack listener", len(proxy.listeners)) }
}

func TestKSZTCPDNSProxyAcceptsIPv4AndIPv6TCPConnections(t *testing.T) {
	proxy, err := newKSZTCPDNSProxy(nil, 1500)
	if err != nil { t.Fatalf("dual-stack TCP DNS proxy failed to start: %v", err) }
	// This test uses gVisor's internal local-route handling. Disable the TUN
	// notification callback so any unexpected external packet cannot be
	// mistaken for a successful local TCP handshake.
	proxy.endpoint.RemoveNotify(proxy.notifyHandle)
	proxy.notifyHandle = nil
	defer proxy.Close()

	cases := []struct {
		name string
		source netip.Addr
		destination netip.Addr
		protocol tcpip.NetworkProtocolNumber
	}{
		{name: "IPv4", source: netip.MustParseAddr("10.0.0.2"), destination: netip.MustParseAddr("1.1.1.1"), protocol: ipv4.ProtocolNumber},
		{name: "IPv6", source: netip.MustParseAddr("2001:db8::2"), destination: netip.MustParseAddr("2001:db8::53"), protocol: ipv6.ProtocolNumber},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if err := proxy.ensureLocalAddress(tc.source); err != nil { t.Fatalf("register client address: %v", err) }
			if err := proxy.ensureLocalAddress(tc.destination); err != nil { t.Fatalf("register DNS address: %v", err) }
			ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
			defer cancel()
			local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tc.source.AsSlice()), Port: 53000}
			remote := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tc.destination.AsSlice()), Port: 53}
			conn, err := gonet.DialTCPWithBind(ctx, proxy.stack, local, remote, tc.protocol)
			if err != nil { t.Fatalf("TCP handshake to local DNS listener failed: %v", err) }
			_ = conn.Close()
		})
	}
}

func TestKSZTCPDNSProxyForwardsFramedDNSOverIPv4AndIPv6(t *testing.T) {
	proxy, err := newKSZTCPDNSProxy(nil, 1500)
	if err != nil { t.Fatalf("dual-stack TCP DNS proxy failed to start: %v", err) }
	proxy.endpoint.RemoveNotify(proxy.notifyHandle)
	proxy.notifyHandle = nil
	proxy.routeAvailable = func() bool { return true }
	proxy.doHQuery = func(_ context.Context, query []byte) ([]byte, error) {
		if !kszValidateDNSQuery(query) { return nil, errors.New("test received invalid DNS query") }
		response := append([]byte(nil), query...)
		response[2] |= 0x80
		return response, nil
	}
	defer proxy.Close()

	cases := []struct {
		name string
		source netip.Addr
		destination netip.Addr
		protocol tcpip.NetworkProtocolNumber
	}{
		{name: "IPv4", source: netip.MustParseAddr("10.0.0.3"), destination: netip.MustParseAddr("1.0.0.1"), protocol: ipv4.ProtocolNumber},
		{name: "IPv6", source: netip.MustParseAddr("2001:db8::3"), destination: netip.MustParseAddr("2001:db8::54"), protocol: ipv6.ProtocolNumber},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if err := proxy.ensureLocalAddress(tc.source); err != nil { t.Fatalf("register client address: %v", err) }
			if err := proxy.ensureLocalAddress(tc.destination); err != nil { t.Fatalf("register DNS address: %v", err) }
			ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
			defer cancel()
			local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tc.source.AsSlice()), Port: 53010}
			remote := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tc.destination.AsSlice()), Port: 53}
			conn, err := gonet.DialTCPWithBind(ctx, proxy.stack, local, remote, tc.protocol)
			if err != nil { t.Fatalf("TCP handshake to local DNS listener failed: %v", err) }
			defer conn.Close()
			_ = conn.SetDeadline(time.Now().Add(3 * time.Second))

			for i := 0; i < 2; i++ {
				query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
				query[0] = byte(query[0] + byte(i))
				if err := kszWriteTCPDNSMessage(conn, query); err != nil { t.Fatalf("write DNS-over-TCP query %d: %v", i, err) }
				var prefix [2]byte
				if _, err := io.ReadFull(conn, prefix[:]); err != nil { t.Fatalf("read DNS-over-TCP response length %d: %v", i, err) }
				n := int(binary.BigEndian.Uint16(prefix[:]))
				if n < 12 || n > kszDoHMaxDNS { t.Fatalf("response frame length %d is invalid", n) }
				response := make([]byte, n)
				if _, err := io.ReadFull(conn, response); err != nil { t.Fatalf("read DNS-over-TCP response %d: %v", i, err) }
				if !kszValidateDNSResponse(query, response) { t.Fatalf("response %d did not match the original DNS query", i) }
			}
		})
	}
}

func TestKSZTCPDNSProxyRejectsMismatchedDoHResponse(t *testing.T) {
	proxy, err := newKSZTCPDNSProxy(nil, 1500)
	if err != nil { t.Fatalf("dual-stack TCP DNS proxy failed to start: %v", err) }
	proxy.endpoint.RemoveNotify(proxy.notifyHandle)
	proxy.notifyHandle = nil
	proxy.routeAvailable = func() bool { return true }
	proxy.doHQuery = func(_ context.Context, query []byte) ([]byte, error) {
		response := append([]byte(nil), query...)
		response[2] |= 0x80
		response[1]++ // deliberately mismatch the transaction ID
		return response, nil
	}
	defer proxy.Close()

	source := netip.MustParseAddr("10.0.0.4")
	destination := netip.MustParseAddr("1.1.1.1")
	if err := proxy.ensureLocalAddress(source); err != nil { t.Fatalf("register client address: %v", err) }
	if err := proxy.ensureLocalAddress(destination); err != nil { t.Fatalf("register DNS address: %v", err) }
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(source.AsSlice()), Port: 53011}
	remote := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(destination.AsSlice()), Port: 53}
	conn, err := gonet.DialTCPWithBind(ctx, proxy.stack, local, remote, ipv4.ProtocolNumber)
	if err != nil { t.Fatalf("TCP handshake to local DNS listener failed: %v", err) }
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	if err := kszWriteTCPDNSMessage(conn, query); err != nil { t.Fatalf("write DNS-over-TCP query: %v", err) }
	var prefix [2]byte
	if _, err := io.ReadFull(conn, prefix[:]); err == nil {
		t.Fatal("TCP DNS proxy forwarded a response with a mismatched transaction ID")
	}
}

func TestKSZTCPDNSProxyDropsQueryWhenAWGRouteIsUnavailable(t *testing.T) {
	proxy, err := newKSZTCPDNSProxy(nil, 1500)
	if err != nil { t.Fatalf("dual-stack TCP DNS proxy failed to start: %v", err) }
	proxy.endpoint.RemoveNotify(proxy.notifyHandle)
	proxy.notifyHandle = nil
	proxy.routeAvailable = func() bool { return false }
	var queryForwarded atomic.Bool
	proxy.doHQuery = func(_ context.Context, query []byte) ([]byte, error) {
		queryForwarded.Store(true)
		response := append([]byte(nil), query...)
		response[2] |= 0x80
		return response, nil
	}
	defer proxy.Close()

	source := netip.MustParseAddr("10.0.0.5")
	destination := netip.MustParseAddr("1.1.1.1")
	if err := proxy.ensureLocalAddress(source); err != nil { t.Fatalf("register client address: %v", err) }
	if err := proxy.ensureLocalAddress(destination); err != nil { t.Fatalf("register DNS address: %v", err) }
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(source.AsSlice()), Port: 53012}
	remote := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(destination.AsSlice()), Port: 53}
	conn, err := gonet.DialTCPWithBind(ctx, proxy.stack, local, remote, ipv4.ProtocolNumber)
	if err != nil { t.Fatalf("TCP handshake to local DNS listener failed: %v", err) }
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	if err := kszWriteTCPDNSMessage(conn, query); err != nil { t.Fatalf("write DNS-over-TCP query: %v", err) }
	var prefix [2]byte
	if _, err := io.ReadFull(conn, prefix[:]); err == nil {
		t.Fatal("TCP DNS proxy returned a response while the AWG route was unavailable")
	}
	if queryForwarded.Load() {
		t.Fatal("TCP DNS query reached the DoH handler without verified AWG route availability")
	}
}

func TestKSZTCPDNSProxyDropsResponseWhenAWGRouteChangesDuringDoH(t *testing.T) {
	proxy, err := newKSZTCPDNSProxy(nil, 1500)
	if err != nil { t.Fatalf("dual-stack TCP DNS proxy failed to start: %v", err) }
	proxy.endpoint.RemoveNotify(proxy.notifyHandle)
	proxy.notifyHandle = nil
	var routeAvailable atomic.Bool
	routeAvailable.Store(true)
	proxy.routeAvailable = routeAvailable.Load
	var queryForwarded atomic.Bool
	proxy.doHQuery = func(_ context.Context, query []byte) ([]byte, error) {
		queryForwarded.Store(true)
		response := append([]byte(nil), query...)
		response[2] |= 0x80
		routeAvailable.Store(false) // Simulate AWG route loss while DoH is in flight.
		return response, nil
	}
	defer proxy.Close()

	source := netip.MustParseAddr("10.0.0.6")
	destination := netip.MustParseAddr("1.1.1.1")
	if err := proxy.ensureLocalAddress(source); err != nil { t.Fatalf("register client address: %v", err) }
	if err := proxy.ensureLocalAddress(destination); err != nil { t.Fatalf("register DNS address: %v", err) }
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	local := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(source.AsSlice()), Port: 53013}
	remote := tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(destination.AsSlice()), Port: 53}
	conn, err := gonet.DialTCPWithBind(ctx, proxy.stack, local, remote, ipv4.ProtocolNumber)
	if err != nil { t.Fatalf("TCP handshake to local DNS listener failed: %v", err) }
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))
	query := append([]byte(nil), testKSZIPv4DNSQuery()[28:]...)
	if err := kszWriteTCPDNSMessage(conn, query); err != nil { t.Fatalf("write TCP DNS query: %v", err) }
	var prefix [2]byte
	if _, err := io.ReadFull(conn, prefix[:]); err == nil {
		t.Fatal("TCP DNS proxy returned a response after the AWG route became unavailable")
	}
	if !queryForwarded.Load() {
		t.Fatal("TCP DNS query did not reach DoH while the route was initially available")
	}
	if routeAvailable.Load() {
		t.Fatal("test did not simulate AWG route loss during the DoH request")
	}
}
