// SPDX-License-Identifier: MIT
// Bounded DNS-over-UDP adapter for the existing AmneziaWG TUN.
// Upstream sockets are deliberately NOT protected: Android routes them through
// the VPN TUN. Only the AWG peer's protected underlay sockets bypass the VPN.
package device

import (
	"encoding/binary"
	"errors"
	"net"
	"sync"
	"time"
)

const (
	kszDNSQueueSize       = 64
	kszDNSWorkerCount     = 2
	kszDNSMaxMessageBytes = 4096
	kszDNSMaxUpstreamBytes = 65507
	kszDNSExchangeTimeout = 3 * time.Second
)

type kszDNSQuery struct {
	ipVersion uint8
	source [16]byte
	destination [16]byte
	sourcePort uint16
	dnsMessage []byte
	remoteIP net.IP
}

type kszDNSAdapter struct {
	device *Device
	queue chan kszDNSQuery
	stop chan struct{}
	wg sync.WaitGroup
	mu sync.Mutex
	closed bool
	active map[*net.UDPConn]string
	upstream map[string]struct{}
}

func newKSZDNSAdapter(device *Device) *kszDNSAdapter {
	a := &kszDNSAdapter{
		device: device,
		queue: make(chan kszDNSQuery, kszDNSQueueSize),
		stop: make(chan struct{}),
		active: make(map[*net.UDPConn]string),
		upstream: make(map[string]struct{}),
	}
	for i := 0; i < kszDNSWorkerCount; i++ {
		a.wg.Add(1)
		go a.worker()
	}
	return a
}

func (a *kszDNSAdapter) Close() {
	a.mu.Lock()
	if a.closed {
		a.mu.Unlock()
		return
	}
	a.closed = true
	close(a.stop)
	connections := make([]*net.UDPConn, 0, len(a.active))
	for conn := range a.active {
		connections = append(connections, conn)
	}
	a.mu.Unlock()
	for _, conn := range connections {
		_ = conn.Close()
	}
	a.wg.Wait()
}

func (a *kszDNSAdapter) Enqueue(info kszDNSPacketInfo, packet []byte) bool {
	if info.protocol != 17 || info.direction != "query" ||
		info.payloadLength < 12 || info.payloadLength > kszDNSMaxMessageBytes ||
		info.payloadOffset < 0 || info.payloadOffset+info.payloadLength > len(packet) {
		return false
	}
	query := kszDNSQuery{
		ipVersion: info.ipVersion,
		source: info.source,
		destination: info.destination,
		sourcePort: info.sourcePort,
		dnsMessage: append([]byte(nil), packet[info.payloadOffset:info.payloadOffset+info.payloadLength]...),
		remoteIP: append(net.IP(nil), info.destinationIP()...),
	}
	if len(query.remoteIP) != net.IPv4len && len(query.remoteIP) != net.IPv6len {
		return false
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	if a.closed {
		return false
	}
	select {
	case a.queue <- query:
		return true
	default:
		// Fail closed under pressure: caller drops the original packet.
		return false
	}
}

func (a *kszDNSAdapter) IsUpstreamPacket(info kszDNSPacketInfo) bool {
	if info.protocol != 17 || info.direction != "query" {
		return false
	}
	key := kszDNSUpstreamKey(info.sourcePort, info.destinationIP())
	a.mu.Lock()
	_, ok := a.upstream[key]
	a.mu.Unlock()
	return ok
}

func kszDNSUpstreamKey(port uint16, address net.IP) string {
	return address.String() + "|" + string([]byte{byte(port >> 8), byte(port)})
}

func (a *kszDNSAdapter) worker() {
	defer a.wg.Done()
	for {
		select {
		case <-a.stop:
			return
		case query := <-a.queue:
			a.forward(query)
		}
	}
}

func (a *kszDNSAdapter) forward(query kszDNSQuery) {
	a.mu.Lock()
	closed := a.closed
	a.mu.Unlock()
	if closed {
		return
	}
	remote := &net.UDPAddr{IP: query.remoteIP, Port: 53}
	conn, err := net.DialUDP("udp", nil, remote)
	if err != nil {
		return
	}
	local, ok := conn.LocalAddr().(*net.UDPAddr)
	if !ok || local.Port <= 0 {
		_ = conn.Close()
		return
	}
	key := kszDNSUpstreamKey(uint16(local.Port), query.remoteIP)
	a.mu.Lock()
	if a.closed {
		a.mu.Unlock()
		_ = conn.Close()
		return
	}
	a.active[conn] = key
	a.upstream[key] = struct{}{}
	a.mu.Unlock()
	defer func() {
		a.mu.Lock()
		delete(a.active, conn)
		delete(a.upstream, key)
		a.mu.Unlock()
		_ = conn.Close()
	}()

	_ = conn.SetDeadline(time.Now().Add(kszDNSExchangeTimeout))
	if _, err = conn.Write(query.dnsMessage); err != nil {
		return
	}
	response := make([]byte, kszDNSMaxUpstreamBytes)
	n, err := conn.Read(response)
	if err != nil || n < 12 {
		return
	}
	response = response[:n]
	if response[0] != query.dnsMessage[0] || response[1] != query.dnsMessage[1] ||
		response[2]&0x80 == 0 {
		return
	}
	packet, err := buildKSZDNSResponsePacket(query, response, int(a.device.tun.mtu.Load()))
	if err != nil {
		return
	}
	select {
	case <-a.stop:
		return
	default:
	}
	a.device.tunWriteMu.Lock()
	_, writeErr := a.device.tun.device.Write([][]byte{packet}, 0)
	a.device.tunWriteMu.Unlock()
	if writeErr != nil && !a.device.isClosed() {
		a.device.log.Verbosef("KSZ DNS adapter response injection failed")
	}
}

func buildKSZDNSResponsePacket(query kszDNSQuery, response []byte, mtu int) ([]byte, error) {
	if len(response) < 12 || len(response) > kszDNSMaxUpstreamBytes ||
		response[0] != query.dnsMessage[0] || response[1] != query.dnsMessage[1] ||
		response[2]&0x80 == 0 {
		return nil, errors.New("KSZ_DNS_RESPONSE_INVALID")
	}
	ipHeaderLength := 20
	if query.ipVersion == 6 {
		ipHeaderLength = 40
	} else if query.ipVersion != 4 {
		return nil, errors.New("KSZ_DNS_IP_VERSION_INVALID")
	}
	maxDNS := mtu - ipHeaderLength - 8
	if maxDNS < 64 {
		return nil, errors.New("KSZ_DNS_MTU_TOO_SMALL")
	}
	if len(response) > maxDNS {
		end, ok := kszDNSQuestionEnd(response)
		if !ok || end > maxDNS {
			return nil, errors.New("KSZ_DNS_RESPONSE_EXCEEDS_MTU")
		}
		response = append([]byte(nil), response[:end]...)
		flags := binary.BigEndian.Uint16(response[2:4]) | 0x8200 // QR + TC
		binary.BigEndian.PutUint16(response[2:4], flags)
		binary.BigEndian.PutUint16(response[6:8], 0)
		binary.BigEndian.PutUint16(response[8:10], 0)
		binary.BigEndian.PutUint16(response[10:12], 0)
	}
	packet := make([]byte, ipHeaderLength+8+len(response))
	udpOffset := ipHeaderLength
	if query.ipVersion == 4 {
		packet[0] = 0x45
		binary.BigEndian.PutUint16(packet[2:4], uint16(len(packet)))
		packet[8] = 64
		packet[9] = 17
		copy(packet[12:16], query.destination[12:16])
		copy(packet[16:20], query.source[12:16])
		binary.BigEndian.PutUint16(packet[10:12], kszInternetChecksum(packet[:20]))
	} else {
		packet[0] = 0x60
		binary.BigEndian.PutUint16(packet[4:6], uint16(len(packet)-40))
		packet[6] = 17
		packet[7] = 64
		copy(packet[8:24], query.destination[:])
		copy(packet[24:40], query.source[:])
	}
	binary.BigEndian.PutUint16(packet[udpOffset:udpOffset+2], 53)
	binary.BigEndian.PutUint16(packet[udpOffset+2:udpOffset+4], query.sourcePort)
	binary.BigEndian.PutUint16(packet[udpOffset+4:udpOffset+6], uint16(8+len(response)))
	copy(packet[udpOffset+8:], response)
	checksum := kszUDPChecksum(query.ipVersion, packet[:ipHeaderLength], packet[udpOffset:])
	if checksum == 0 {
		checksum = 0xffff
	}
	binary.BigEndian.PutUint16(packet[udpOffset+6:udpOffset+8], checksum)
	return packet, nil
}

func kszDNSQuestionEnd(message []byte) (int, bool) {
	if len(message) < 12 {
		return 0, false
	}
	count := int(binary.BigEndian.Uint16(message[4:6]))
	if count > 64 {
		return 0, false
	}
	offset := 12
	for i := 0; i < count; i++ {
		for {
			if offset >= len(message) {
				return 0, false
			}
			length := int(message[offset])
			if length == 0 {
				offset++
				break
			}
			if length&0xc0 == 0xc0 {
				if offset+2 > len(message) {
					return 0, false
				}
				offset += 2
				break
			}
			if length > 63 || offset+1+length > len(message) {
				return 0, false
			}
			offset += 1 + length
		}
		if offset+4 > len(message) {
			return 0, false
		}
		offset += 4
	}
	return offset, true
}

func kszInternetChecksum(data []byte) uint16 {
	var sum uint32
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

func kszUDPChecksum(version uint8, ipHeader, udp []byte) uint16 {
	var sum uint32
	add := func(data []byte) {
		for len(data) >= 2 {
			sum += uint32(binary.BigEndian.Uint16(data[:2]))
			data = data[2:]
		}
		if len(data) == 1 {
			sum += uint32(data[0]) << 8
		}
	}
	if version == 4 {
		add(ipHeader[12:20])
		sum += 17
		sum += uint32(len(udp))
	} else {
		add(ipHeader[8:40])
		sum += uint32(len(udp))
		sum += 17
	}
	add(udp)
	for sum>>16 != 0 {
		sum = (sum & 0xffff) + (sum >> 16)
	}
	return ^uint16(sum)
}
