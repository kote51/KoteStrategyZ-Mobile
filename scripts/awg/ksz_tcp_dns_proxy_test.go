// SPDX-License-Identifier: MIT
package device

import (
	"bytes"
	"encoding/binary"
	"errors"
	"testing"
	"net/netip"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip/header"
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
	if !ok || meta.protocol != header.IPv4ProtocolNumber || meta.destination.String() != "1.1.1.1" {
		t.Fatal("valid IPv4 TCP/53 packet was not recognized")
	}
	v6 := testKSZIPv6TCPDNSPacket()
	meta, ok = kszParseTCPDNSPacket(v6)
	if !ok || meta.protocol != header.IPv6ProtocolNumber || meta.destination.String() != "2001:db8::35" {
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
	if !ok || !next4.fragmented || next4.firstFragment || next4.fragmentKey != first4.fragmentKey {
		t.Fatal("IPv4 continuation fragment was not correlated")
	}

	first6, ok := kszParseTCPDNSPacket(testKSZIPv6TCPDNSFirstFragment())
	if !ok || !first6.fragmented || !first6.firstFragment || first6.fragmentKey.identification != 0x12345678 {
		t.Fatal("IPv6 first DNS fragment was not recognized")
	}
	next6, ok := kszParseTCPDNSPacket(testKSZIPv6TCPDNSContinuation())
	if !ok || !next6.fragmented || next6.firstFragment || next6.fragmentKey != first6.fragmentKey {
		t.Fatal("IPv6 continuation fragment was not correlated")
	}
}

func TestKSZTCPDNSFragmentTrackerIsBoundedAndExpires(t *testing.T) {
	var tracker kszTCPDNSFragmentTracker
	now := time.Now()
	key := kszTCPDNSFragmentKey{version: 4, source: netip.MustParseAddr("10.0.0.2"), destination: netip.MustParseAddr("1.1.1.1"), identification: 7}
	if !tracker.remember(key, now) || !tracker.contains(key, now.Add(29*time.Second)) {
		t.Fatal("tracked fragment key was not retained within its lifetime")
	}
	if tracker.contains(key, now.Add(31*time.Second)) {
		t.Fatal("expired fragment key was retained")
	}
	for i := uint32(0); i < 256; i++ {
		k := key
		k.identification = i + 100
		if !tracker.remember(k, now) {
			t.Fatalf("fragment tracker filled unexpectedly at entry %d", i)
		}
	}
	overflow := key
	overflow.identification = 1000
	if tracker.remember(overflow, now) {
		t.Fatal("fragment tracker accepted more than its fixed capacity")
	}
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
