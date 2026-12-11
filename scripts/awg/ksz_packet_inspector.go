// SPDX-License-Identifier: MIT
// KSZ DNS packet boundary parser. This file deliberately does not forward,
// rewrite, drop, or inject packets; it provides validated metadata for the
// separately implemented bounded adapter.
package device

import (
	"encoding/binary"
	"net"
)

type kszDNSPacketInfo struct {
	ipVersion     uint8
	protocol      uint8
	direction     string
	source        [16]byte
	destination   [16]byte
	sourcePort    uint16
	destinationPort uint16
	payloadOffset int
	payloadLength int
}

func inspectKSZDNSPacket(packet []byte) (kszDNSPacketInfo, bool) {
	if len(packet) < 1 {
		return kszDNSPacketInfo{}, false
	}
	version := packet[0] >> 4
	var protocol uint8
	var offset, total int
	var info kszDNSPacketInfo

	switch version {
	case 4:
		if len(packet) < 20 {
			return kszDNSPacketInfo{}, false
		}
		headerLen := int(packet[0]&0x0f) * 4
		total = int(binary.BigEndian.Uint16(packet[2:4]))
		if headerLen < 20 || total < headerLen || total > len(packet) {
			return kszDNSPacketInfo{}, false
		}
		fragment := binary.BigEndian.Uint16(packet[6:8])
		// Do not attempt to parse fragmented DNS datagrams in this stage.
		if fragment&0x3fff != 0 {
			return kszDNSPacketInfo{}, false
		}
		protocol = packet[9]
		offset = headerLen
		copy(info.source[12:], packet[12:16])
		copy(info.destination[12:], packet[16:20])
	case 6:
		if len(packet) < 40 {
			return kszDNSPacketInfo{}, false
		}
		total = 40 + int(binary.BigEndian.Uint16(packet[4:6]))
		if total > len(packet) {
			return kszDNSPacketInfo{}, false
		}
		copy(info.source[:], packet[8:24])
		copy(info.destination[:], packet[24:40])
		protocol = packet[6]
		offset = 40
		for hops := 0; hops < 8; hops++ {
			if protocol != 0 && protocol != 43 && protocol != 44 && protocol != 51 && protocol != 60 {
				break
			}
			if offset+2 > total {
				return kszDNSPacketInfo{}, false
			}
			next := packet[offset]
			length := 0
			switch protocol {
			case 44:
				if offset+8 > total {
					return kszDNSPacketInfo{}, false
				}
				fragment := binary.BigEndian.Uint16(packet[offset+2 : offset+4])
				if fragment&0xfff9 != 0 {
					return kszDNSPacketInfo{}, false
				}
				length = 8
			case 51:
				length = (int(packet[offset+1]) + 2) * 4
			default:
				length = (int(packet[offset+1]) + 1) * 8
			}
			if length <= 0 || offset+length > total {
				return kszDNSPacketInfo{}, false
			}
			offset += length
			protocol = next
		}
		if protocol == 0 || protocol == 43 || protocol == 44 || protocol == 51 || protocol == 60 {
			return kszDNSPacketInfo{}, false
		}
	default:
		return kszDNSPacketInfo{}, false
	}

	if offset > total {
		return kszDNSPacketInfo{}, false
	}
	var transportHeaderLength int
	switch protocol {
	case 6:
		if offset+20 > total {
			return kszDNSPacketInfo{}, false
		}
		transportHeaderLength = int(packet[offset+12]>>4) * 4
		if transportHeaderLength < 20 || offset+transportHeaderLength > total {
			return kszDNSPacketInfo{}, false
		}
		info.sourcePort = binary.BigEndian.Uint16(packet[offset : offset+2])
		info.destinationPort = binary.BigEndian.Uint16(packet[offset+2 : offset+4])
	case 17:
		if offset+8 > total {
			return kszDNSPacketInfo{}, false
		}
		udpLength := int(binary.BigEndian.Uint16(packet[offset+4 : offset+6]))
		if udpLength < 8 || offset+udpLength > total || offset+udpLength != total {
			return kszDNSPacketInfo{}, false
		}
		transportHeaderLength = 8
		info.sourcePort = binary.BigEndian.Uint16(packet[offset : offset+2])
		info.destinationPort = binary.BigEndian.Uint16(packet[offset+2 : offset+4])
	default:
		return kszDNSPacketInfo{}, false
	}

	switch {
	case info.destinationPort == 53:
		info.direction = "query"
	case info.sourcePort == 53:
		info.direction = "response"
	default:
		return kszDNSPacketInfo{}, false
	}
	info.ipVersion = version
	info.protocol = protocol
	info.payloadOffset = offset + transportHeaderLength
	info.payloadLength = total - info.payloadOffset
	if info.payloadLength < 12 {
		return kszDNSPacketInfo{}, false
	}

	// TCP DNS is length-prefixed. Require exactly one complete DNS message;
	// stream reassembly and multi-message handling belong to the TCP adapter.
	if protocol == 6 {
		if info.payloadLength < 14 {
			return kszDNSPacketInfo{}, false
		}
		messageLength := int(binary.BigEndian.Uint16(packet[info.payloadOffset : info.payloadOffset+2]))
		if messageLength < 12 || messageLength != info.payloadLength-2 {
			return kszDNSPacketInfo{}, false
		}
		info.payloadOffset += 2
		info.payloadLength = messageLength
	}

	// Query/response direction must agree with the DNS QR bit.
	isResponse := packet[info.payloadOffset+2]&0x80 != 0
	if (info.direction == "query" && isResponse) || (info.direction == "response" && !isResponse) {
		return kszDNSPacketInfo{}, false
	}
	return info, true
}

func (info kszDNSPacketInfo) destinationIP() net.IP {
	if info.ipVersion == 4 {
		return net.IP(info.destination[12:])
	}
	return net.IP(info.destination[:])
}

// kszDNSAddressString formats the captured address for diagnostics/tests only.
func kszDNSAddressString(info kszDNSPacketInfo, source bool) string {
	address := info.destination
	if source {
		address = info.source
	}
	if info.ipVersion == 4 {
		return net.IP(address[12:]).String()
	}
	return net.IP(address[:]).String()
}
