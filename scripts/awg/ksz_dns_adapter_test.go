// SPDX-License-Identifier: MIT
package device

import (
	"encoding/binary"
	"testing"
)

func testKSZDNSQuery() kszDNSQuery {
	var source, destination [16]byte
	copy(source[12:], []byte{10, 7, 0, 2})
	copy(destination[12:], []byte{1, 1, 1, 1})
	message := make([]byte, 12)
	binary.BigEndian.PutUint16(message[:2], 0x1234)
	binary.BigEndian.PutUint16(message[2:4], 0x0100)
	return kszDNSQuery{
		ipVersion: 4,
		source: source,
		destination: destination,
		sourcePort: 53000,
		dnsMessage: message,
	}
}

func testKSZDNSResponse(query []byte) []byte {
	response := append([]byte(nil), query...)
	binary.BigEndian.PutUint16(response[2:4], 0x8180)
	return response
}

func TestKSZBuildDNSResponseIPv4(t *testing.T) {
	query := testKSZDNSQuery()
	packet, err := buildKSZDNSResponsePacket(query, testKSZDNSResponse(query.dnsMessage), 1500)
	if err != nil {
		t.Fatal(err)
	}
	info, ok := inspectKSZDNSPacket(packet)
	if !ok || info.ipVersion != 4 || info.protocol != 17 || info.direction != "response" {
		t.Fatalf("invalid injected IPv4 DNS response: %+v ok=%v", info, ok)
	}
	if info.sourcePort != 53 || info.destinationPort != query.sourcePort {
		t.Fatalf("incorrect UDP response tuple: %+v", info)
	}
	if kszInternetChecksum(packet[:20]) != 0 {
		t.Fatal("invalid IPv4 header checksum")
	}
	if kszUDPChecksum(4, packet[:20], packet[20:]) != 0 {
		t.Fatal("invalid IPv4 UDP checksum")
	}
}

func TestKSZBuildDNSResponseIPv6(t *testing.T) {
	query := testKSZDNSQuery()
	query.ipVersion = 6
	copy(query.source[:], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(query.destination[:], []byte{0x26, 6, 0x47, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1})
	packet, err := buildKSZDNSResponsePacket(query, testKSZDNSResponse(query.dnsMessage), 1280)
	if err != nil {
		t.Fatal(err)
	}
	info, ok := inspectKSZDNSPacket(packet)
	if !ok || info.ipVersion != 6 || info.protocol != 17 || info.direction != "response" {
		t.Fatalf("invalid injected IPv6 DNS response: %+v ok=%v", info, ok)
	}
	if kszUDPChecksum(6, packet[:40], packet[40:]) != 0 {
		t.Fatal("invalid IPv6 UDP checksum")
	}
}

func TestKSZBuildDNSResponseTruncatesAtQuestionBoundary(t *testing.T) {
	query := testKSZDNSQuery()
	query.dnsMessage = make([]byte, 12+1+1+4)
	binary.BigEndian.PutUint16(query.dnsMessage[:2], 0x1234)
	binary.BigEndian.PutUint16(query.dnsMessage[2:4], 0x0100)
	binary.BigEndian.PutUint16(query.dnsMessage[4:6], 1)
	query.dnsMessage[12] = 1
	query.dnsMessage[13] = 'a'
	query.dnsMessage[14] = 0
	binary.BigEndian.PutUint16(query.dnsMessage[15:17], 1)
	binary.BigEndian.PutUint16(query.dnsMessage[17:19], 1)

	response := make([]byte, 1400)
	copy(response, query.dnsMessage)
	binary.BigEndian.PutUint16(response[2:4], 0x8180)
	binary.BigEndian.PutUint16(response[6:8], 1)
	packet, err := buildKSZDNSResponsePacket(query, response, 1280)
	if err != nil {
		t.Fatal(err)
	}
	info, ok := inspectKSZDNSPacket(packet)
	if !ok {
		t.Fatal("truncated response packet did not validate")
	}
	payload := packet[info.payloadOffset : info.payloadOffset+info.payloadLength]
	flags := binary.BigEndian.Uint16(payload[2:4])
	if flags&0x0200 == 0 || binary.BigEndian.Uint16(payload[6:8]) != 0 {
		t.Fatal("oversized response was not marked truncated with answer counts cleared")
	}
	if len(packet) > 1280 {
		t.Fatalf("response exceeds TUN MTU: %d", len(packet))
	}
}

func TestKSZRejectsDNSResponseWithWrongTransactionID(t *testing.T) {
	query := testKSZDNSQuery()
	response := testKSZDNSResponse(query.dnsMessage)
	response[1]++
	if _, err := buildKSZDNSResponsePacket(query, response, 1500); err == nil {
		t.Fatal("accepted DNS response with mismatched transaction ID")
	}
}

func TestKSZUpstreamSocketKeyDoesNotCollideOnPortEncoding(t *testing.T) {
	first := kszDNSUpstreamKey(53, []byte{1, 1, 1, 1})
	second := kszDNSUpstreamKey(53000, []byte{1, 1, 1, 1})
	if first == second {
		t.Fatal("different UDP source ports share an upstream socket key")
	}
}
