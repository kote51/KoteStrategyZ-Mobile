// SPDX-License-Identifier: MIT
// KSZ packet-boundary observer. It is intentionally read-only and never
// changes packet bytes, routing, peer selection, or WireGuard encryption.
package device

import "encoding/binary"

type kszDNSPacketInfo struct {
    ipVersion uint8
    protocol  uint8
    direction string
}

func inspectKSZDNSPacket(packet []byte) (kszDNSPacketInfo, bool) {
    if len(packet) < 1 {
        return kszDNSPacketInfo{}, false
    }
    version := packet[0] >> 4
    var protocol uint8
    var offset, total int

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
        if fragment&0x3fff != 0 {
            return kszDNSPacketInfo{}, false
        }
        protocol = packet[9]
        offset = headerLen
    case 6:
        if len(packet) < 40 {
            return kszDNSPacketInfo{}, false
        }
        total = 40 + int(binary.BigEndian.Uint16(packet[4:6]))
        if total > len(packet) {
            return kszDNSPacketInfo{}, false
        }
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
    var sourcePort, destinationPort uint16
    switch protocol {
    case 6:
        if offset+20 > total {
            return kszDNSPacketInfo{}, false
        }
        headerLen := int(packet[offset+12]>>4) * 4
        if headerLen < 20 || offset+headerLen > total {
            return kszDNSPacketInfo{}, false
        }
        sourcePort = binary.BigEndian.Uint16(packet[offset : offset+2])
        destinationPort = binary.BigEndian.Uint16(packet[offset+2 : offset+4])
    case 17:
        if offset+8 > total {
            return kszDNSPacketInfo{}, false
        }
        udpLength := int(binary.BigEndian.Uint16(packet[offset+4 : offset+6]))
        if udpLength < 8 || offset+udpLength > total {
            return kszDNSPacketInfo{}, false
        }
        sourcePort = binary.BigEndian.Uint16(packet[offset : offset+2])
        destinationPort = binary.BigEndian.Uint16(packet[offset+2 : offset+4])
    default:
        return kszDNSPacketInfo{}, false
    }

    direction := ""
    switch {
    case destinationPort == 53:
        direction = "query"
    case sourcePort == 53:
        direction = "response"
    default:
        return kszDNSPacketInfo{}, false
    }
    return kszDNSPacketInfo{ipVersion: version, protocol: protocol, direction: direction}, true
}
