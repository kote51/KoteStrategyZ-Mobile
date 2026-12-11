// SPDX-License-Identifier: MIT
// KSZ bounded DNS-over-UDP packet adapter core for the pinned AWG TUN path.
package device

import (
	"context"
	"encoding/binary"
	"errors"
	"hash/crc32"
)

const (
	kszDNSPort          = 53
	kszDNSMaxQueryBytes = 4096
	kszDNSMaxReplyBytes = 1232
)

var (
	errKSZDNSNotHandled = errors.New("KSZ_DNS_NOT_HANDLED")
	errKSZDNSMalformed  = errors.New("KSZ_DNS_PACKET_MALFORMED")
	errKSZDNSResolver   = errors.New("KSZ_DNS_RESOLVER_FAILED")
)

// kszDNSResolver is deliberately injected. The packet adapter must not create
// an unbound socket or silently use the process-default/physical network.
type kszDNSResolver interface {
	ResolveDNS(ctx context.Context, query []byte) ([]byte, error)
}

type kszDNSResolverFunc func(context.Context, []byte) ([]byte, error)

func (f kszDNSResolverFunc) ResolveDNS(ctx context.Context, query []byte) ([]byte, error) {
	return f(ctx, query)
}

type kszDNSUDPFlow struct {
	ipVersion uint8
	srcIP     []byte
	dstIP     []byte
	srcPort   uint16
	dstPort   uint16
	query     []byte
}

// handleKSZDNSUDPQuery resolves one complete, unfragmented UDP/53 query and
// returns a complete IP response packet suitable for tun.Device.Write.
// The caller owns scheduling, bounded concurrency, cancellation and reinjection.
func handleKSZDNSUDPQuery(ctx context.Context, packet []byte, resolver kszDNSResolver) ([]byte, error) {
	if resolver == nil {
		return nil, errKSZDNSNotHandled
	}
	flow, err := parseKSZDNSUDPQuery(packet)
	if err != nil {
		return nil, err
	}
	if len(flow.query) < 12 || len(flow.query) > kszDNSMaxQueryBytes ||
		flow.query[2]&0x80 != 0 || binary.BigEndian.Uint16(flow.query[4:6]) == 0 {
		return nil, errKSZDNSMalformed
	}
	response, err := resolver.ResolveDNS(ctx, append([]byte(nil), flow.query...))
	if err != nil {
		return nil, errKSZDNSResolver
	}
	if !validKSZDNSResponse(flow.query, response) {
		return nil, errKSZDNSMalformed
	}
	if len(response) > kszDNSMaxReplyBytes {
		questionEnd, ok := kszDNSQuestionEnd(response)
		if !ok || questionEnd > kszDNSMaxReplyBytes {
			return nil, errKSZDNSMalformed
		}
		truncated := append([]byte(nil), response[:questionEnd]...)
		truncated[2] |= 0x02 // TC=1: client must retry using TCP.
		for i := 6; i < 12; i++ {
			truncated[i] = 0
		}
		copy(truncated[4:6], response[4:6])
		response = truncated
	}
	return buildKSZDNSUDPResponse(flow, response), nil
}

func parseKSZDNSUDPQuery(packet []byte) (kszDNSUDPFlow, error) {
	var flow kszDNSUDPFlow
	if len(packet) < 1 {
		return flow, errKSZDNSNotHandled
	}
	version := packet[0] >> 4
	var offset, total int
	switch version {
	case 4:
		if len(packet) < 20 {
			return flow, errKSZDNSMalformed
		}
		headerLen := int(packet[0]&0x0f) * 4
		total = int(binary.BigEndian.Uint16(packet[2:4]))
		if headerLen < 20 || total < headerLen+8 || total > len(packet) {
			return flow, errKSZDNSMalformed
		}
		fragment := binary.BigEndian.Uint16(packet[6:8])
		if fragment&0x3fff != 0 || packet[9] != 17 {
			return flow, errKSZDNSNotHandled
		}
		flow.ipVersion = 4
		flow.srcIP = append([]byte(nil), packet[12:16]...)
		flow.dstIP = append([]byte(nil), packet[16:20]...)
		offset = headerLen
	case 6:
		if len(packet) < 40 {
			return flow, errKSZDNSMalformed
		}
		total = 40 + int(binary.BigEndian.Uint16(packet[4:6]))
		if total > len(packet) || total < 48 {
			return flow, errKSZDNSMalformed
		}
		next := packet[6]
		offset = 40
		for hops := 0; hops < 8; hops++ {
			if next != 0 && next != 43 && next != 60 && next != 51 {
				break
			}
			if offset+2 > total {
				return flow, errKSZDNSMalformed
			}
			nextHeader := packet[offset]
			length := (int(packet[offset+1]) + 1) * 8
			if next == 51 {
				length = (int(packet[offset+1]) + 2) * 4
			}
			if length <= 0 || offset+length > total {
				return flow, errKSZDNSMalformed
			}
			offset += length
			next = nextHeader
		}
		// Fragmented IPv6 packets are deliberately left on the normal AWG path.
		if next == 44 || next != 17 {
			return flow, errKSZDNSNotHandled
		}
		flow.ipVersion = 6
		flow.srcIP = append([]byte(nil), packet[8:24]...)
		flow.dstIP = append([]byte(nil), packet[24:40]...)
	default:
		return flow, errKSZDNSNotHandled
	}
	if offset+8 > total {
		return flow, errKSZDNSMalformed
	}
	udpLength := int(binary.BigEndian.Uint16(packet[offset+4 : offset+6]))
	if udpLength < 20 || offset+udpLength > total {
		return flow, errKSZDNSMalformed
	}
	flow.srcPort = binary.BigEndian.Uint16(packet[offset : offset+2])
	flow.dstPort = binary.BigEndian.Uint16(packet[offset+2 : offset+4])
	if flow.dstPort != kszDNSPort || flow.srcPort == kszDNSPort {
		return flow, errKSZDNSNotHandled
	}
	flow.query = append([]byte(nil), packet[offset+8:offset+udpLength]...)
	return flow, nil
}

func validKSZDNSResponse(query, response []byte) bool {
	if len(query) < 12 || len(response) < 12 ||
		query[0] != response[0] || query[1] != response[1] ||
		response[2]&0x80 == 0 ||
		binary.BigEndian.Uint16(query[4:6]) != binary.BigEndian.Uint16(response[4:6]) {
		return false
	}
	qEnd, qOK := kszDNSQuestionEnd(query)
	rEnd, rOK := kszDNSQuestionEnd(response)
	return qOK && rOK && qEnd-12 == rEnd-12 &&
		string(query[12:qEnd]) == string(response[12:rEnd])
}

func kszDNSQuestionEnd(message []byte) (int, bool) {
	if len(message) < 12 || binary.BigEndian.Uint16(message[4:6]) == 0 {
		return 0, false
	}
	offset := 12
	for labels := 0; labels < 128; labels++ {
		if offset >= len(message) {
			return 0, false
		}
		length := int(message[offset])
		if length&0xc0 == 0xc0 {
			if offset+2+4 > len(message) {
				return 0, false
			}
			return offset + 2 + 4, true
		}
		if length&0xc0 != 0 || length > 63 {
			return 0, false
		}
		offset++
		if length == 0 {
			if offset+4 > len(message) {
				return 0, false
			}
			return offset + 4, true
		}
		if offset+length > len(message) {
			return 0, false
		}
		offset += length
	}
	return 0, false
}

func buildKSZDNSUDPResponse(flow kszDNSUDPFlow, dns []byte) []byte {
	udpLength := 8 + len(dns)
	packet := make([]byte, 0, 40+udpLength)
	if flow.ipVersion == 4 {
		packet = make([]byte, 20+udpLength)
		packet[0] = 0x45
		packet[1] = 0
		binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
		binary.BigEndian.PutUint16(packet[6:8], 0x4000)
		packet[8] = 64
		packet[9] = 17
		copy(packet[12:16], flow.dstIP)
		copy(packet[16:20], flow.srcIP)
		writeKSZUDP(packet, 20, flow.dstPort, flow.srcPort, dns, flow.srcIP, flow.dstIP, 4)
		binary.BigEndian.PutUint16(packet[10:12], checksumKSZ(packet[:20]))
		return packet
	}
	packet = make([]byte, 40+udpLength)
	packet[0] = 0x60
	binary.BigEndian.PutUint16(packet[4:6], uint16(udpLength))
	packet[6] = 17
	packet[7] = 64
	copy(packet[8:24], flow.dstIP)
	copy(packet[24:40], flow.srcIP)
	writeKSZUDP(packet, 40, flow.dstPort, flow.srcPort, dns, flow.srcIP, flow.dstIP, 6)
	return packet
}

func writeKSZUDP(packet []byte, offset int, srcPort, dstPort uint16, dns, srcIP, dstIP []byte, version uint8) {
	udpLength := 8 + len(dns)
	binary.BigEndian.PutUint16(packet[offset:offset+2], srcPort)
	binary.BigEndian.PutUint16(packet[offset+2:offset+4], dstPort)
	binary.BigEndian.PutUint16(packet[offset+4:offset+6], uint16(udpLength))
	copy(packet[offset+8:], dns)
	pseudo := make([]byte, 0, len(srcIP)+len(dstIP)+8+udpLength)
	pseudo = append(pseudo, srcIP...)
	pseudo = append(pseudo, dstIP...)
	if version == 4 {
		pseudo = append(pseudo, 0, 17)
		var length [2]byte
		binary.BigEndian.PutUint16(length[:], uint16(udpLength))
		pseudo = append(pseudo, length[:]...)
	} else {
		var length [4]byte
		binary.BigEndian.PutUint32(length[:], uint32(udpLength))
		pseudo = append(pseudo, length[:]...)
		pseudo = append(pseudo, 0, 0, 0, 17)
	}
	pseudo = append(pseudo, packet[offset:offset+udpLength]...)
	checksum := checksumKSZ(pseudo)
	if checksum == 0 {
		checksum = 0xffff
	}
	binary.BigEndian.PutUint16(packet[offset+6:offset+8], checksum)
}

func checksumKSZ(data []byte) uint16 {
	sum := uint32(0)
	for len(data) >= 2 {
		sum += uint32(binary.BigEndian.Uint16(data[:2]))
		data = data[2:]
	}
	if len(data) == 1 {
		sum += uint32(data[0]) << 8
	}
	for sum>>16 != 0 {
		sum = (sum & 0xffff) + (sum >> 16)
	}
	return ^uint16(sum)
}

// Keep crc32 linked in the same file for cheap, deterministic packet fingerprint
// support in the queue adapter added in the next implementation slice.
var _ = crc32.ChecksumIEEE
