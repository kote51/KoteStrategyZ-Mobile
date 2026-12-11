// SPDX-License-Identifier: MIT
package device

import (
	"context"
	"encoding/binary"
	"errors"
	"testing"
)

func testKSZDNSQuery() []byte {
	return []byte{
		0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0,
		7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0,
		0, 1, 0, 1,
	}
}

func testKSZDNSResponse(query []byte) []byte {
	response := append([]byte(nil), query...)
	response[2] = 0x81
	response[3] = 0x80
	response[7] = 1
	response = append(response, 0xc0, 0x0c, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 192, 0, 2, 1)
	return response
}

func testKSZIPv4UDPQuery() []byte {
	dns := testKSZDNSQuery()
	packet := make([]byte, 20+8+len(dns))
	packet[0] = 0x45
	binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
	packet[8], packet[9] = 64, 17
	copy(packet[12:16], []byte{10, 0, 0, 2})
	copy(packet[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(packet[20:22], 53000)
	binary.BigEndian.PutUint16(packet[22:24], 53)
	binary.BigEndian.PutUint16(packet[24:26], uint16(8+len(dns)))
	copy(packet[28:], dns)
	return packet
}

func testKSZIPv6UDPQuery() []byte {
	dns := testKSZDNSQuery()
	packet := make([]byte, 40+8+len(dns))
	packet[0] = 0x60
	binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
	packet[6], packet[7] = 17, 64
	copy(packet[8:24], []byte{0x20, 1, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2})
	copy(packet[24:40], []byte{0x20, 1, 0x48, 0x60, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x88})
	binary.BigEndian.PutUint16(packet[40:42], 53001)
	binary.BigEndian.PutUint16(packet[42:44], 53)
	binary.BigEndian.PutUint16(packet[44:46], uint16(8+len(dns)))
	copy(packet[48:], dns)
	return packet
}

func TestKSZDNSUDPAdapterIPv4BuildsValidResponse(t *testing.T) {
	query := testKSZIPv4UDPQuery()
	response := testKSZDNSResponse(testKSZDNSQuery())
	packet, err := handleKSZDNSUDPQuery(context.Background(), query,
		kszDNSResolverFunc(func(_ context.Context, got []byte) ([]byte, error) {
			if string(got) != string(testKSZDNSQuery()) { t.Fatal("resolver received altered DNS query") }
			return response, nil
		}))
	if err != nil { t.Fatal(err) }
	if packet[0]>>4 != 4 || packet[9] != 17 || binary.BigEndian.Uint16(packet[20:22]) != 53 ||
		binary.BigEndian.Uint16(packet[22:24]) != 53000 { t.Fatalf("invalid IPv4 UDP response header: %v", packet[:28]) }
	if checksumKSZ(packet[:20]) != 0 { t.Fatal("IPv4 header checksum invalid") }
	if !validKSZTestUDPChecksum(packet, 20, 4) { t.Fatal("IPv4 UDP checksum invalid") }
	if packet[28] != 0x12 || packet[29] != 0x34 || packet[30]&0x80 == 0 { t.Fatal("DNS response ID/QR mismatch") }
}

func TestKSZDNSUDPAdapterIPv6BuildsResponse(t *testing.T) {
	packet, err := handleKSZDNSUDPQuery(context.Background(), testKSZIPv6UDPQuery(),
		kszDNSResolverFunc(func(_ context.Context, query []byte) ([]byte, error) {
			return testKSZDNSResponse(query), nil
		}))
	if err != nil { t.Fatal(err) }
	if packet[0]>>4 != 6 || packet[6] != 17 || binary.BigEndian.Uint16(packet[40:42]) != 53 ||
		binary.BigEndian.Uint16(packet[42:44]) != 53001 { t.Fatalf("invalid IPv6 UDP response header: %v", packet[:48]) }
	if binary.BigEndian.Uint16(packet[46:48]) == 0 { t.Fatal("IPv6 UDP checksum must not be zero") }
	if !validKSZTestUDPChecksum(packet, 40, 6) { t.Fatal("IPv6 UDP checksum invalid") }
}

func TestKSZDNSUDPAdapterRejectsMismatchedTransaction(t *testing.T) {
	_, err := handleKSZDNSUDPQuery(context.Background(), testKSZIPv4UDPQuery(),
		kszDNSResolverFunc(func(_ context.Context, query []byte) ([]byte, error) {
			response := testKSZDNSResponse(query)
			response[0] ^= 0xff
			return response, nil
		}))
	if !errors.Is(err, errKSZDNSMalformed) { t.Fatalf("expected mismatch rejection, got %v", err) }
}

func TestKSZDNSUDPAdapterLeavesFragmentsAndTCPUnchanged(t *testing.T) {
	packet := testKSZIPv4UDPQuery()
	binary.BigEndian.PutUint16(packet[6:8], 0x2000)
	_, err := handleKSZDNSUDPQuery(context.Background(), packet,
		kszDNSResolverFunc(func(_ context.Context, query []byte) ([]byte, error) { return testKSZDNSResponse(query), nil }))
	if !errors.Is(err, errKSZDNSNotHandled) { t.Fatalf("expected fragment to remain on normal path, got %v", err) }
}

func TestKSZDNSUDPAdapterRejectsOversizedMalformedResponse(t *testing.T) {
	_, err := handleKSZDNSUDPQuery(context.Background(), testKSZIPv4UDPQuery(),
		kszDNSResolverFunc(func(_ context.Context, query []byte) ([]byte, error) {
			return []byte{1, 2, 3}, nil
		}))
	if !errors.Is(err, errKSZDNSMalformed) { t.Fatalf("expected malformed response rejection, got %v", err) }
}

func validKSZTestUDPChecksum(packet []byte, offset int, version uint8) bool {
	udpLength := int(binary.BigEndian.Uint16(packet[offset+4 : offset+6]))
	pseudo := make([]byte, 0, 40+udpLength)
	if version == 4 {
		pseudo = append(pseudo, packet[12:20]...)
		pseudo = append(pseudo, 0, 17)
		var length [2]byte
		binary.BigEndian.PutUint16(length[:], uint16(udpLength))
		pseudo = append(pseudo, length[:]...)
	} else {
		pseudo = append(pseudo, packet[8:40]...)
		var length [4]byte
		binary.BigEndian.PutUint32(length[:], uint32(udpLength))
		pseudo = append(pseudo, length[:]...)
		pseudo = append(pseudo, 0, 0, 0, 17)
	}
	pseudo = append(pseudo, packet[offset:offset+udpLength]...)
	return checksumKSZ(pseudo) == 0
}
