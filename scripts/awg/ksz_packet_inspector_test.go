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
