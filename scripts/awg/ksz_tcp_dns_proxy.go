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
	packetEnd int
	protocol tcpip.NetworkProtocolNumber
	fragmentKey kszTCPDNSFragmentKey
	fragmented bool
	firstFragment bool
}

type kszTCPDNSProxy struct {
	device *Device
	doHQuery func(context.Context, []byte) ([]byte, error)
	routeAvailable func() bool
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
		fragmentKey := kszTCPDNSFragmentKey{version: 4, source: source, destination: destination, identification: uint32(binary.BigEndian.Uint16(packet[4:6]))}
		out.destination, out.packetEnd, out.protocol = destination, totalLen, header.IPv4ProtocolNumber
		if fragmentOffset != 0 {
			// Non-initial fragments still need the destination address so gVisor
			// can reassemble them against the local DNS endpoint.
			out.fragmented, out.fragmentKey = true, fragmentKey
			return out, true
		}
		// The destination port is in the first four TCP bytes. A fragmented
		// first segment may not contain the full TCP header; gVisor validates
		// it after IP reassembly.
		if totalLen < headerLen+4 || binary.BigEndian.Uint16(packet[headerLen+2:headerLen+4]) != 53 {
			return out, false
		}
		if moreFragments {
			out.fragmented, out.firstFragment, out.fragmentKey = true, true, fragmentKey
		} else {
			if totalLen < headerLen+20 { return out, false }
			tcpLen := int(packet[headerLen+12]>>4) * 4
			if tcpLen < 20 || headerLen+tcpLen > totalLen { return out, false }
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
				out.destination, out.packetEnd, out.protocol = destination, totalLen, header.IPv6ProtocolNumber
				out.fragmented, out.fragmentKey = true, fragmentKey
				return out, true
			}
			fragmented, firstFragment = moreFragments, moreFragments
		}
		if next != 6 || offset+4 > totalLen || binary.BigEndian.Uint16(packet[offset+2:offset+4]) != 53 {
			return out, false
		}
		if !fragmented {
			if offset+20 > totalLen { return out, false }
			tcpLen := int(packet[offset+12]>>4) * 4
			if tcpLen < 20 || offset+tcpLen > totalLen { return out, false }
		}
		out.destination, out.packetEnd, out.protocol = destination, totalLen, header.IPv6ProtocolNumber
		out.fragmented, out.firstFragment, out.fragmentKey = fragmented, firstFragment, fragmentKey
		return out, true
	default:
		return out, false
	}
}

type kszTCPDNSFragmentState struct {
	expires time.Time
	firstSeen bool
	bypass bool
}

type kszTCPDNSFragmentTracker struct {
	mu sync.Mutex
	entries map[kszTCPDNSFragmentKey]kszTCPDNSFragmentState
}

func (t *kszTCPDNSFragmentTracker) prune(now time.Time) {
	for key, state := range t.entries {
		if !state.expires.After(now) { delete(t.entries, key) }
	}
}

// rememberFirst admits a DNS first fragment only when no continuation was
// already sent down the ordinary AWG path. Mixed handling would corrupt the
// TCP stream, so out-of-order fragment sets are consistently passed through.
func (t *kszTCPDNSFragmentTracker) rememberFirst(key kszTCPDNSFragmentKey, now time.Time) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.entries == nil { t.entries = make(map[kszTCPDNSFragmentKey]kszTCPDNSFragmentState) }
	t.prune(now)
	if state, ok := t.entries[key]; ok {
		state.expires = now.Add(30 * time.Second)
		if !state.firstSeen { state.bypass = true }
		t.entries[key] = state
		return state.firstSeen && !state.bypass
	}
	if len(t.entries) >= 256 { return false }
	t.entries[key] = kszTCPDNSFragmentState{expires: now.Add(30 * time.Second), firstSeen: true}
	return true
}

// observeContinuation tracks fragments that arrive before the first fragment.
// Such a set is kept on the normal AWG path when its first fragment appears.
func (t *kszTCPDNSFragmentTracker) observeContinuation(key kszTCPDNSFragmentKey, now time.Time) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.entries == nil { t.entries = make(map[kszTCPDNSFragmentKey]kszTCPDNSFragmentState) }
	t.prune(now)
	state, ok := t.entries[key]
	if !ok {
		if len(t.entries) >= 256 { return false }
		 t.entries[key] = kszTCPDNSFragmentState{expires: now.Add(30 * time.Second)}
		return false
	}
	state.expires = now.Add(30 * time.Second)
	t.entries[key] = state
	return state.firstSeen && !state.bypass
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
	p.routeAvailable = func() bool { return device != nil && device.isUp() && device.kszDoHBootstrapRouted() }
	p.doHQuery = func(ctx context.Context, query []byte) ([]byte, error) { return kszDoHQuery(device, ctx, query) }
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

	// gVisor's IPv6 wildcard TCP socket is dual-stack by default (V6Only=false)
	// and reserves port 53 for both IPv4 and IPv6. A second IPv4 wildcard
	// listener would collide with that same dual-stack reservation.
	listener, listenErr := gonet.ListenTCP(p.stack, tcpip.FullAddress{
		NIC: 1, Addr: tcpip.Address{}, Port: 53,
	}, ipv6.ProtocolNumber)
	if listenErr != nil {
		p.Close()
		return nil, errors.New("KSZ_TCP_DNS_DUAL_STACK_LISTENER_FAILED: " + listenErr.Error())
	}
	p.listeners = []*gonet.TCPListener{listener}
	p.wg.Add(2)
	go p.writeLoop()
	go p.acceptLoop(listener)
	return p, nil
}

func (p *kszTCPDNSProxy) logVerbosef(format string, args ...interface{}) {
	if p.device != nil && p.device.log != nil { p.device.log.Verbosef(format, args...) }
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
			p.logVerbosef("KSZ TCP DNS response queue full; TCP retransmission will recover")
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
			if p.device == nil { continue } // test-only stack instances have no TUN writer.
			p.device.kszTunWriteMu.Lock()
			_, err := p.device.tun.device.Write([][]byte{packet}, 0)
			p.device.kszTunWriteMu.Unlock()
			if err != nil && !p.device.isClosed() {
				p.logVerbosef("KSZ TCP DNS TUN response write failed: %v", err)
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
	if meta.packetEnd < 20 || meta.packetEnd > len(packet) {
		return errKSZTCPDNSInvalidFrame
	}
	if err := p.ensureLocalAddress(meta.destination); err != nil {
		return err
	}
	// TUN buffers can contain padding; inject only the IP-declared packet.
	copyPacket := append([]byte(nil), packet[:meta.packetEnd]...)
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
				p.logVerbosef("KSZ TCP DNS listener stopped: %v", err)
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
				p.logVerbosef("KSZ TCP DNS request rejected: %v", err)
			}
			return
		}
		if p.routeAvailable == nil || !p.routeAvailable() {
			p.logVerbosef("KSZ TCP DNS blocked: AWG route unavailable (fail-closed)")
			return
		}
		if p.doHQuery == nil { return }
		ctx, cancel := context.WithTimeout(p.ctx, kszDoHTimeout)
		response, err := p.doHQuery(ctx, query)
		cancel()
		if err != nil {
			p.logVerbosef("KSZ TCP DNS DoH request failed (fail-closed): %v", err)
			return
		}
		// Validate again at the TCP boundary. Production kszDoHQuery already
		// validates responses, but this prevents future alternate handlers from
		// injecting a mismatched or malformed DNS message into the client stream.
		if !kszValidateDNSResponse(query, response) {
			p.logVerbosef("KSZ TCP DNS response rejected: query/response mismatch or malformed DNS message")
			return
		}
		if p.routeAvailable == nil || !p.routeAvailable() {
			p.logVerbosef("KSZ TCP DNS response discarded after AWG route change")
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
		if proxy == nil {
			// Without the local TCP stack, do not partially divert a fragmented
			// flow. It remains on the existing AWG route as one coherent stream.
			return false
		}
		if meta.firstFragment {
			if !proxy.fragments.rememberFirst(meta.fragmentKey, time.Now()) {
				device.log.Verbosef("KSZ TCP DNS fragment set is out of order or tracker is full; retaining AWG path")
				return false
			}
		} else if !proxy.fragments.observeContinuation(meta.fragmentKey, time.Now()) {
			// Unclassified or out-of-order fragments remain on ordinary AWG.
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
