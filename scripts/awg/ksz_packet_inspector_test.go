// SPDX-License-Identifier: MIT
package device

import (
    "encoding/binary"
    "testing"
)

func TestKSZInspectDNSOverIPv4UDP(t *testing.T) {
    packet := make([]byte, 20+8+12)
    packet[0] = 0x45
    binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
    packet[9] = 17
    binary.BigEndian.PutUint16(packet[20:22], 53000)
    binary.BigEndian.PutUint16(packet[22:24], 53)
    binary.BigEndian.PutUint16(packet[24:26], 20)
    info, ok := inspectKSZDNSPacket(packet)
    if !ok || info.ipVersion != 4 || info.protocol != 17 || info.direction != "query" {
        t.Fatalf("unexpected DNS observation: %+v, ok=%v", info, ok)
    }
}

func TestKSZInspectDNSOverIPv6TCPResponse(t *testing.T) {
    packet := make([]byte, 40+20+12)
    packet[0] = 0x60
    binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
    packet[6] = 6
    binary.BigEndian.PutUint16(packet[40:42], 53)
    binary.BigEndian.PutUint16(packet[42:44], 53000)
    packet[52] = 0x50
    info, ok := inspectKSZDNSPacket(packet)
    if !ok || info.ipVersion != 6 || info.protocol != 6 || info.direction != "response" {
        t.Fatalf("unexpected DNS observation: %+v, ok=%v", info, ok)
    }
}

func TestKSZInspectorIgnoresMalformedAndFragmentedPackets(t *testing.T) {
    if _, ok := inspectKSZDNSPacket([]byte{0x45}); ok {
        t.Fatal("accepted truncated packet")
    }
    packet := make([]byte, 20+8)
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
    packet[0] = 0x46 // IPv4 header with one 4-byte options word.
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
    packet[6] = 0 // Hop-by-Hop Options.
    packet[40] = 17 // Next Header: UDP.
    packet[41] = 0 // Eight-byte extension header.
    binary.BigEndian.PutUint16(packet[48:50], 53)
    binary.BigEndian.PutUint16(packet[50:52], 53002)
    binary.BigEndian.PutUint16(packet[52:54], 20)

    info, ok := inspectKSZDNSPacket(packet)
    if !ok || info.ipVersion != 6 || info.protocol != 17 || info.direction != "response" {
        t.Fatalf("unexpected IPv6 extension DNS observation: %+v, ok=%v", info, ok)
    }
}

func TestKSZInspectorRejectsNonInitialIPv6Fragment(t *testing.T) {
    packet := make([]byte, 40+8+8+12)
    packet[0] = 0x60
    binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
    packet[6] = 44 // Fragment header.
    packet[40] = 17 // Next Header: UDP.
    binary.BigEndian.PutUint16(packet[42:44], 0x0008) // Non-zero fragment offset.
    binary.BigEndian.PutUint16(packet[48:50], 53003)
    binary.BigEndian.PutUint16(packet[50:52], 53)
    binary.BigEndian.PutUint16(packet[52:54], 20)

    if _, ok := inspectKSZDNSPacket(packet); ok {
        t.Fatal("accepted a non-initial IPv6 fragment as a complete DNS packet")
    }
}

func TestKSZInspectorRejectsTruncatedUdpDatagram(t *testing.T) {
    packet := make([]byte, 20+8)
    packet[0] = 0x45
    binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
    packet[9] = 17
    binary.BigEndian.PutUint16(packet[20:22], 53004)
    binary.BigEndian.PutUint16(packet[22:24], 53)
    binary.BigEndian.PutUint16(packet[24:26], 9) // Declares bytes beyond the IP packet.

    if _, ok := inspectKSZDNSPacket(packet); ok {
        t.Fatal("accepted a UDP datagram whose declared length exceeds the IP packet")
    }
}

func TestKSZInspectDNSOverIPv4UDPResponse(t *testing.T) {
    packet := make([]byte, 20+8+12)
    packet[0] = 0x45
    binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
    packet[9] = 17
    binary.BigEndian.PutUint16(packet[20:22], 53)
    binary.BigEndian.PutUint16(packet[22:24], 53005)
    binary.BigEndian.PutUint16(packet[24:26], 20)

    info, ok := inspectKSZDNSPacket(packet)
    if !ok || info.ipVersion != 4 || info.protocol != 17 || info.direction != "response" {
        t.Fatalf("unexpected inbound DNS observation: %+v, ok=%v", info, ok)
    }
}
