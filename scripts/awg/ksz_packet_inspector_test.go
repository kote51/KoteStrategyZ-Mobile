// SPDX-License-Identifier: MIT
package device

import (
	"encoding/binary"
	"testing"
)

func ipv4UDP(dnsResponse bool) []byte {
	packet := make([]byte, 20+8+12)
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	packet[9] = 17
	packet[12], packet[15] = 10, 2
	packet[16], packet[19] = 1, 1
	binary.BigEndian.PutUint16(packet[20:22], 53000)
	binary.BigEndian.PutUint16(packet[22:24], 53)
	if dnsResponse {
		binary.BigEndian.PutUint16(packet[20:22], 53)
		binary.BigEndian.PutUint16(packet[22:24], 53000)
		packet[30] = 0x80
	}
	binary.BigEndian.PutUint16(packet[24:26], 20)
	return packet
}

func TestKSZInspectDNSOverIPv4UDP(t *testing.T) {
	packet := ipv4UDP(false)
	info, ok := inspectKSZDNSPacket(packet)
	if !ok || info.ipVersion != 4 || info.protocol != 17 || info.direction != "query" {
		t.Fatalf("unexpected DNS observation: %+v, ok=%v", info, ok)
	}
	if info.payloadOffset != 28 || info.payloadLength != 12 {
		t.Fatalf("unexpected DNS payload bounds: %+v", info)
	}
	if got := kszDNSAddressString(info, false); got != "1.0.0.1" {
		t.Fatalf("unexpected destination address: %s", got)
	}
}

func TestKSZInspectDNSOverIPv6TCPResponse(t *testing.T) {
	packet := make([]byte, 40+20+2+12)
	packet[0] = 0x60
	binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
	packet[6] = 6
	binary.BigEndian.PutUint16(packet[40:42], 53)
	binary.BigEndian.PutUint16(packet[42:44], 53000)
	packet[52] = 0x50
	binary.BigEndian.PutUint16(packet[60:62], 12)
	packet[62+2] = 0x80
	info, ok := inspectKSZDNSPacket(packet)
	if !ok || info.ipVersion != 6 || info.protocol != 6 || info.direction != "response" {
		t.Fatalf("unexpected DNS observation: %+v, ok=%v", info, ok)
	}
	if info.payloadOffset != 62 || info.payloadLength != 12 {
		t.Fatalf("unexpected TCP DNS payload bounds: %+v", info)
	}
}

func TestKSZInspectorIgnoresMalformedAndFragmentedPackets(t *testing.T) {
	if _, ok := inspectKSZDNSPacket([]byte{0x45}); ok {
		t.Fatal("accepted truncated packet")
	}
	packet := make([]byte, 20+8+12)
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	binary.BigEndian.PutUint16(packet[6:8], 0x2000)
	packet[9] = 17
	binary.BigEndian.PutUint16(packet[22:24], 53)
	if _, ok := inspectKSZDNSPacket(packet); ok {
		t.Fatal("accepted fragmented packet")
	}
}

func TestKSZInspectDNSOverIPv4UDPWithOptions(t *testing.T) {
	packet := make([]byte, 24+8+12)
	packet[0] = 0x46
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	packet[9] = 17
	binary.BigEndian.PutUint16(packet[24:26], 53001)
	binary.BigEndian.PutUint16(packet[26:28], 53)
	binary.BigEndian.PutUint16(packet[28:30], 20)

	info, ok := inspectKSZDNSPacket(packet)
	if !ok || info.ipVersion != 4 || info.protocol != 17 || info.direction != "query" {
		t.Fatalf("unexpected IPv4-options DNS observation: %+v, ok=%v", info, ok)
	}
}

func TestKSZInspectDNSOverIPv6HopByHopUDP(t *testing.T) {
	packet := make([]byte, 40+8+8+12)
	packet[0] = 0x60
	binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
	packet[6] = 0
	packet[40] = 17
	packet[41] = 0
	binary.BigEndian.PutUint16(packet[48:50], 53)
	binary.BigEndian.PutUint16(packet[50:52], 53002)
	binary.BigEndian.PutUint16(packet[52:54], 20)
	packet[58] = 0x80

	info, ok := inspectKSZDNSPacket(packet)
	if !ok || info.ipVersion != 6 || info.protocol != 17 || info.direction != "response" {
		t.Fatalf("unexpected IPv6 extension DNS observation: %+v, ok=%v", info, ok)
	}
}

func TestKSZInspectorRejectsNonInitialIPv6Fragment(t *testing.T) {
	packet := make([]byte, 40+8+8+12)
	packet[0] = 0x60
	binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
	packet[6] = 44
	packet[40] = 17
	binary.BigEndian.PutUint16(packet[42:44], 0x0008)
	binary.BigEndian.PutUint16(packet[48:50], 53003)
	binary.BigEndian.PutUint16(packet[50:52], 53)
	binary.BigEndian.PutUint16(packet[52:54], 20)

	if _, ok := inspectKSZDNSPacket(packet); ok {
		t.Fatal("accepted a non-initial IPv6 fragment as a complete DNS packet")
	}
}

func TestKSZInspectorRejectsTruncatedUdpDatagram(t *testing.T) {
	packet := make([]byte, 20+8+12)
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	packet[9] = 17
	binary.BigEndian.PutUint16(packet[20:22], 53004)
	binary.BigEndian.PutUint16(packet[22:24], 53)
	binary.BigEndian.PutUint16(packet[24:26], 21)

	if _, ok := inspectKSZDNSPacket(packet); ok {
		t.Fatal("accepted a UDP datagram whose declared length exceeds the IP packet")
	}
}

func TestKSZInspectDNSOverIPv4UDPResponse(t *testing.T) {
	info, ok := inspectKSZDNSPacket(ipv4UDP(true))
	if !ok || info.ipVersion != 4 || info.protocol != 17 || info.direction != "response" {
		t.Fatalf("unexpected inbound DNS observation: %+v, ok=%v", info, ok)
	}
}

func TestKSZInspectorRejectsMalformedTCPDNSLength(t *testing.T) {
	packet := make([]byte, 40+20+2+12)
	packet[0] = 0x60
	binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
	packet[6] = 6
	binary.BigEndian.PutUint16(packet[40:42], 53000)
	binary.BigEndian.PutUint16(packet[42:44], 53)
	packet[52] = 0x50
	binary.BigEndian.PutUint16(packet[60:62], 11)
	if _, ok := inspectKSZDNSPacket(packet); ok {
		t.Fatal("accepted TCP DNS frame with inconsistent length prefix")
	}
}

func TestKSZInspectorRejectsDNSQRDirectionMismatch(t *testing.T) {
	packet := ipv4UDP(false)
	packet[30] = 0x80
	if _, ok := inspectKSZDNSPacket(packet); ok {
		t.Fatal("accepted DNS response bit on an outbound query")
	}
}
