// SPDX-License-Identifier: MIT
package device

import (
	"bytes"
	"encoding/binary"
	"errors"
	"testing"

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

func TestKSZTCPDNSPacketParserRejectsOtherAndFragmentedTraffic(t *testing.T) {
	p := testKSZIPv4TCPDNSPacket()
	binary.BigEndian.PutUint16(p[22:24], 443)
	if _, ok := kszParseTCPDNSPacket(p); ok {
		t.Fatal("non-DNS TCP packet was intercepted")
	}
	p = testKSZIPv4TCPDNSPacket()
	binary.BigEndian.PutUint16(p[6:8], 0x2000)
	if _, ok := kszParseTCPDNSPacket(p); ok {
		t.Fatal("fragmented TCP packet was intercepted without fragment tracking")
	}
	p = testKSZIPv4TCPDNSPacket()
	p[32] = 0x40
	if _, ok := kszParseTCPDNSPacket(p); ok {
		t.Fatal("invalid TCP data offset was accepted")
	}
	p = testKSZIPv6TCPDNSPacket()
	p[6] = 44
	if _, ok := kszParseTCPDNSPacket(p); ok {
		t.Fatal("IPv6 fragment packet was intercepted without fragment tracking")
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
