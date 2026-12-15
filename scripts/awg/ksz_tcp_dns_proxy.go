// SPDX-License-Identifier: MIT
// KSZ bounded DNS-over-TCP interception using the pinned gVisor TCP stack.
// The stack terminates TCP locally; DNS messages are forwarded over DoH only.
package device

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
)

const (
	kszTCPDNSMaxConnections = 64
	kszTCPDNSMaxAddresses   = 16
	kszTCPDNSQueueSize      = 128
	kszTCPDNSIdleTimeout    = 12 * time.Second
)

var (
	errKSZTCPDNSInvalidFrame = errors.New("KSZ_TCP_DNS_INVALID_FRAME")
	errKSZTCPDNSUnavailable  = errors.New("KSZ_TCP_DNS_PROXY_UNAVAILABLE")
)

type kszTCPDNSFragmentKey struct {
	version uint8
	source, destination netip.Addr
	identification uint32
}

type kszTCPDNSPacket struct {
	destination netip.Addr
	protocol tcpip.NetworkProtocolNumber
	fragmentKey kszTCPDNSFragmentKey
	fragmented bool
	firstFragment bool
}

type kszTCPDNSProxy struct {
	device *Device
	stack *stack.Stack
	endpoint *channel.Endpoint
	notifyHandle *channel.NotificationHandle
	listeners []*gonet.TCPListener
	mtu int
	ctx context.Context
	cancel context.CancelFunc
	closed chan struct{}
	closeOnce sync.Once
	wg sync.WaitGroup

	addressMu sync.Mutex
	addresses map[netip.Addr]struct{}
	active atomic.Int32
	fragments kszTCPDNSFragmentTracker
	outbound chan []byte
}

func kszParseTCPDNSPacket(packet []byte) (kszTCPDNSPacket, bool) {
	var out kszTCPDNSPacket
	if len(packet) < 20 {
		return out, false
	}
	switch packet[0] >> 4 {
	case 4:
		headerLen := int(packet[0]&0x0f) * 4
		totalLen := int(binary.BigEndian.Uint16(packet[2:4]))
		if headerLen < 20 || totalLen < headerLen+8 || totalLen > len(packet) || packet[9] != 6 {
			return out, false
		}
		source, sourceOK := netip.AddrFromSlice(packet[12:16])
		destination, destinationOK := netip.AddrFromSlice(packet[16:20])
		if !sourceOK || !destinationOK {
			return out, false
		}
		fragmentField := binary.BigEndian.Uint16(packet[6:8])
		fragmentOffset := fragmentField & 0x1fff
		moreFragments := fragmentField&0x2000 != 0
		if fragmentOffset != 0 {
			out.protocol = header.IPv4ProtocolNumber
			out.fragmented = true
			out.fragmentKey = kszTCPDNSFragmentKey{version: 4, source: source, destination: destination, identification: uint32(binary.BigEndian.Uint16(packet[4:6]))}
			return out, true
		}
		if totalLen < headerLen+20 {
			return out, false
		}
		tcpOffset := headerLen
		tcpLen := int(packet[tcpOffset+12]>>4) * 4
		if tcpLen < 20 || tcpOffset+tcpLen > totalLen || binary.BigEndian.Uint16(packet[tcpOffset+2:tcpOffset+4]) != 53 {
			return out, false
		}
		out.destination, out.protocol = destination, header.IPv4ProtocolNumber
		if moreFragments {
			out.fragmented, out.firstFragment = true, true
			out.fragmentKey = kszTCPDNSFragmentKey{version: 4, source: source, destination: destination, identification: uint32(binary.BigEndian.Uint16(packet[4:6]))}
		}
		return out, true
	case 6:
		if len(packet) < 40 {
			return out, false
		}
		payloadLen := int(binary.BigEndian.Uint16(packet[4:6]))
		totalLen := 40 + payloadLen
		if payloadLen < 8 || totalLen > len(packet) {
			return out, false
		}
		source, sourceOK := netip.AddrFromSlice(packet[8:24])
		destination, destinationOK := netip.AddrFromSlice(packet[24:40])
		if !sourceOK || !destinationOK {
			return out, false
		}
		next, offset, count := packet[6], 40, 0
		for next == 0 || next == 60 {
			if count >= 8 || offset+2 > totalLen {
				return out, false
			}
			extLen := (int(packet[offset+1]) + 1) * 8
			if extLen < 8 || offset+extLen > totalLen {
				return out, false
			}
			next, offset = packet[offset], offset+extLen
			count++
		}
		fragmented, firstFragment := false, false
		var fragmentKey kszTCPDNSFragmentKey
		if next == 44 {
			if offset+8 > totalLen || packet[offset] != 6 {
				return out, false
			}
			fragmentField := binary.BigEndian.Uint16(packet[offset+2:offset+4])
			fragmentOffset := fragmentField & 0xfff8
			moreFragments := fragmentField&1 != 0
			identification := binary.BigEndian.Uint32(packet[offset+4:offset+8])
			offset += 8
			next = 6
			fragmentKey = kszTCPDNSFragmentKey{version: 6, source: source, destination: destination, identification: identification}
			if fragmentOffset != 0 {
				out.protocol = header.IPv6ProtocolNumber
				out.fragmented = true
				out.fragmentKey = fragmentKey
				return out, true
			}
			fragmented, firstFragment = moreFragments, moreFragments
		}
		if next != 6 || offset+20 > totalLen {
			return out, false
		}
		tcpLen := int(packet[offset+12]>>4) * 4
		if tcpLen < 20 || offset+tcpLen > totalLen || binary.BigEndian.Uint16(packet[offset+2:offset+4]) != 53 {
			return out, false
		}
		out.destination, out.protocol = destination, header.IPv6ProtocolNumber
		out.fragmented, out.firstFragment, out.fragmentKey = fragmented, firstFragment, fragmentKey
		return out, true
	default:
		return out, false
	}
}

type kszTCPDNSFragmentTracker struct {
	mu sync.Mutex
	entries map[kszTCPDNSFragmentKey]time.Time
}

func (t *kszTCPDNSFragmentTracker) remember(key kszTCPDNSFragmentKey, now time.Time) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.entries == nil {
		t.entries = make(map[kszTCPDNSFragmentKey]time.Time)
	}
	for existing, expiry := range t.entries {
		if !expiry.After(now) {
			delete(t.entries, existing)
		}
	}
	if expiry, ok := t.entries[key]; ok && expiry.After(now) {
		t.entries[key] = now.Add(30 * time.Second)
		return true
	}
	if len(t.entries) >= 256 {
		return false
	}
	t.entries[key] = now.Add(30 * time.Second)
	return true
}

func (t *kszTCPDNSFragmentTracker) contains(key kszTCPDNSFragmentKey, now time.Time) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	expiry, ok := t.entries[key]
	if !ok {
		return false
	}
	if !expiry.After(now) {
		delete(t.entries, key)
		return false
	}
	return true
}

func kszReadTCPDNSMessage(r io.Reader) ([]byte, error) {
	var length [2]byte
	if _, err := io.ReadFull(r, length[:]); err != nil {
		return nil, err
	}
	n := int(binary.BigEndian.Uint16(length[:]))
	if n < 12 || n > kszDoHMaxDNS {
		return nil, errKSZTCPDNSInvalidFrame
	}
	message := make([]byte, n)
	if _, err := io.ReadFull(r, message); err != nil {
		return nil, err
	}
	if !kszValidateDNSQuery(message) {
		return nil, errKSZTCPDNSInvalidFrame
	}
	return message, nil
}

func kszWriteTCPDNSMessage(w io.Writer, message []byte) error {
	if len(message) < 12 || len(message) > kszDoHMaxDNS {
		return errKSZTCPDNSInvalidFrame
	}
	var frame [2]byte
	binary.BigEndian.PutUint16(frame[:], uint16(len(message)))
	for _, part := range [][]byte{frame[:], message} {
		for len(part) > 0 {
			n, err := w.Write(part)
			if err != nil {
				return err
			}
			if n <= 0 {
				return io.ErrShortWrite
			}
			part = part[n:]
		}
	}
	return nil
}

func newKSZTCPDNSProxy(device *Device, mtu int) (*kszTCPDNSProxy, error) {
	if mtu < 576 {
		mtu = 1280
	}
	ctx, cancel := context.WithCancel(context.Background())
	p := &kszTCPDNSProxy{
		device: device, mtu: mtu, ctx: ctx, cancel: cancel,
		closed: make(chan struct{}), addresses: make(map[netip.Addr]struct{}),
		outbound: make(chan []byte, kszTCPDNSQueueSize),
	}
	p.endpoint = channel.New(kszTCPDNSQueueSize, uint32(mtu), "")
	p.stack = stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol},
		HandleLocal:        true,
	})
	if tcpipErr := p.stack.CreateNIC(1, p.endpoint); tcpipErr != nil {
		p.stack.Close()
		p.endpoint.Close()
		cancel()
		return nil, errors.New("KSZ_TCP_DNS_STACK_NIC_FAILED")
	}
	p.stack.AddRoute(tcpip.Route{Destination: header.IPv4EmptySubnet, NIC: 1})
	p.stack.AddRoute(tcpip.Route{Destination: header.IPv6EmptySubnet, NIC: 1})
	sack := tcpip.TCPSACKEnabled(true)
	if tcpipErr := p.stack.SetTransportProtocolOption(tcp.ProtocolNumber, &sack); tcpipErr != nil {
		p.stack.RemoveNIC(1)
		p.stack.Close()
		p.endpoint.Close()
		cancel()
		return nil, errors.New("KSZ_TCP_DNS_STACK_TCP_OPTION_FAILED")
	}
	p.notifyHandle = p.endpoint.AddNotify(p)

	v4, tcpipErr := gonet.ListenTCP(p.stack, tcpip.FullAddress{
		NIC: 1, Addr: tcpip.AddrFromSlice(netip.IPv4Unspecified().AsSlice()), Port: 53,
	}, ipv4.ProtocolNumber)
	if tcpipErr != nil {
		p.Close()
		return nil, errors.New("KSZ_TCP_DNS_IPV4_LISTENER_FAILED")
	}
	v6, tcpipErr := gonet.ListenTCP(p.stack, tcpip.FullAddress{
		NIC: 1, Addr: tcpip.AddrFromSlice(netip.IPv6Unspecified().AsSlice()), Port: 53,
	}, ipv6.ProtocolNumber)
	if tcpipErr != nil {
		v4.Close()
		p.Close()
		return nil, errors.New("KSZ_TCP_DNS_IPV6_LISTENER_FAILED")
	}
	p.listeners = []*gonet.TCPListener{v4, v6}
	p.wg.Add(3)
	go p.writeLoop()
	go p.acceptLoop(v4)
	go p.acceptLoop(v6)
	return p, nil
}

func (p *kszTCPDNSProxy) WriteNotify() {
	for {
		packet := p.endpoint.Read()
		if packet == nil {
			return
		}
		view := packet.ToView()
		packet.DecRef()
		data := make([]byte, p.mtu)
		n, err := view.Read(data)
		if err != nil || n <= 0 {
			continue
		}
		select {
		case p.outbound <- data[:n]:
		case <-p.closed:
			return
		default:
			p.device.log.Verbosef("KSZ TCP DNS response queue full; TCP retransmission will recover")
		}
	}
}

func (p *kszTCPDNSProxy) writeLoop() {
	defer p.wg.Done()
	for {
		select {
		case <-p.closed:
			return
		case packet := <-p.outbound:
			p.device.kszTunWriteMu.Lock()
			_, err := p.device.tun.device.Write([][]byte{packet}, 0)
			p.device.kszTunWriteMu.Unlock()
			if err != nil && !p.device.isClosed() {
				p.device.log.Verbosef("KSZ TCP DNS TUN response write failed: %v", err)
			}
		}
	}
}

func (p *kszTCPDNSProxy) ensureLocalAddress(ip netip.Addr) error {
	p.addressMu.Lock()
	defer p.addressMu.Unlock()
	if _, ok := p.addresses[ip]; ok {
		return nil
	}
	if len(p.addresses) >= kszTCPDNSMaxAddresses {
		return errors.New("KSZ_TCP_DNS_ADDRESS_LIMIT")
	}
	protocol := ipv6.ProtocolNumber
	if ip.Is4() {
		protocol = ipv4.ProtocolNumber
	}
	address := tcpip.ProtocolAddress{
		Protocol: protocol,
		AddressWithPrefix: tcpip.AddrFromSlice(ip.AsSlice()).WithPrefix(),
	}
	if tcpipErr := p.stack.AddProtocolAddress(1, address, stack.AddressProperties{}); tcpipErr != nil {
		return errors.New("KSZ_TCP_DNS_LOCAL_ADDRESS_FAILED")
	}
	p.addresses[ip] = struct{}{}
	return nil
}

func (p *kszTCPDNSProxy) inject(packet []byte, meta kszTCPDNSPacket) error {
	select {
	case <-p.closed:
		return errKSZTCPDNSUnavailable
	default:
	}
	if err := p.ensureLocalAddress(meta.destination); err != nil {
		return err
	}
	copyPacket := append([]byte(nil), packet...)
	pkb := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(copyPacket)})
	p.endpoint.InjectInbound(meta.protocol, pkb)
	return nil
}

func (p *kszTCPDNSProxy) acceptLoop(listener *gonet.TCPListener) {
	defer p.wg.Done()
	for {
		conn, err := listener.Accept()
		if err != nil {
			select {
			case <-p.closed:
				return
			default:
				p.device.log.Verbosef("KSZ TCP DNS listener stopped: %v", err)
				return
			}
		}
		for {
			active := p.active.Load()
			if active >= kszTCPDNSMaxConnections {
				conn.Close()
				conn = nil
				break
			}
			if p.active.CompareAndSwap(active, active+1) {
				break
			}
		}
		if conn == nil {
			continue
		}
		p.wg.Add(1)
		go func(c net.Conn) {
			defer p.wg.Done()
			defer p.active.Add(-1)
			p.serveConn(c)
		}(conn)
	}
}

func (p *kszTCPDNSProxy) serveConn(conn net.Conn) {
	defer conn.Close()
	for {
		_ = conn.SetDeadline(time.Now().Add(kszTCPDNSIdleTimeout))
		query, err := kszReadTCPDNSMessage(conn)
		if err != nil {
			if !errors.Is(err, io.EOF) && !errors.Is(err, net.ErrClosed) {
				p.device.log.Verbosef("KSZ TCP DNS request rejected: %v", err)
			}
			return
		}
		if !p.device.isUp() || !p.device.kszDoHBootstrapRouted() {
			p.device.log.Verbosef("KSZ TCP DNS blocked: AWG route unavailable (fail-closed)")
			return
		}
		ctx, cancel := context.WithTimeout(p.ctx, kszDoHTimeout)
		response, err := kszDoHQuery(ctx, query)
		cancel()
		if err != nil {
			p.device.log.Verbosef("KSZ TCP DNS DoH request failed (fail-closed): %v", err)
			return
		}
		if !p.device.isUp() || !p.device.kszDoHBootstrapRouted() {
			p.device.log.Verbosef("KSZ TCP DNS response discarded after AWG route change")
			return
		}
		_ = conn.SetDeadline(time.Now().Add(kszDoHTimeout))
		if err := kszWriteTCPDNSMessage(conn, response); err != nil {
			return
		}
	}
}

func (p *kszTCPDNSProxy) Close() {
	if p == nil {
		return
	}
	p.closeOnce.Do(func() {
		close(p.closed)
		p.cancel()
		for _, listener := range p.listeners {
			_ = listener.Close()
		}
		p.stack.RemoveNIC(1)
		p.stack.Close()
		if p.notifyHandle != nil { p.endpoint.RemoveNotify(p.notifyHandle) }
		p.endpoint.Close()
		p.wg.Wait()
	})
}

func (device *Device) kszInterceptTCPDNS(packet []byte) bool {
	meta, ok := kszParseTCPDNSPacket(packet)
	if !ok {
		return false
	}
	proxy := device.kszTCPDNS
	if meta.fragmented {
		if meta.firstFragment {
			if proxy == nil || !proxy.fragments.remember(meta.fragmentKey, time.Now()) {
				device.log.Verbosef("KSZ TCP DNS fragment tracker full or unavailable; first fragment dropped (fail-closed)")
				return true
			}
		} else if proxy == nil || !proxy.fragments.contains(meta.fragmentKey, time.Now()) {
			// Unknown non-first fragments belong to ordinary AWG traffic.
			return false
		}
	}
	if !device.isUp() || !device.kszDoHBootstrapRouted() {
		device.log.Verbosef("KSZ TCP DNS blocked: AWG route unavailable (fail-closed)")
		return true
	}
	if proxy == nil {
		device.log.Errorf("KSZ TCP DNS proxy unavailable; packet dropped (fail-closed)")
		return true
	}
	if err := proxy.inject(packet, meta); err != nil {
		device.log.Verbosef("KSZ TCP DNS packet rejected (fail-closed): %v", err)
	}
	return true
}
