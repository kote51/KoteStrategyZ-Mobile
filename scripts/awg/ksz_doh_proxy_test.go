// SPDX-License-Identifier: MIT
package device

import (
	"encoding/binary"
	"testing"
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
	p := testKSZIPv4DNSQuery()
	p[6] = 0x20
	if _, ok := kszParseUDPDNSQuery(p); ok { t.Fatal("fragmented packet accepted") }
	p = testKSZIPv4DNSQuery()
	binary.BigEndian.PutUint16(p[24:26], 9000)
	if _, ok := kszParseUDPDNSQuery(p); ok { t.Fatal("oversized UDP length accepted") }
}
