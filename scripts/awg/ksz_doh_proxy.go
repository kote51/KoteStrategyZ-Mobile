// SPDX-License-Identifier: MIT
// KSZ UDP DNS interception and fail-closed DNS-over-HTTPS forwarding.
// DoH bootstrap sockets are deliberately unprotected so Android routes them
// through the active VPN. The dialer uses literal bootstrap IPs; it never
// resolves the DoH hostname through system DNS.
package device

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"sync"
	"time"
)

const (
	kszDoHHost = "cloudflare-dns.com"
	kszDoHURL = "https://cloudflare-dns.com/dns-query"
	kszDoHMaxDNS = 4096
	kszDoHTimeout = 8 * time.Second
)

var kszDoHBootstrap = []string{"1.1.1.1", "1.0.0.1"}

type kszDNSPacket struct {
	ipVersion int
	ipHeaderLen int
	ipPayloadEnd int
	udpOffset int
	dnsOffset int
	dnsEnd int
	source [16]byte
	destination [16]byte
}

func kszParseUDPDNSQuery(p []byte) (kszDNSPacket, bool) {
	var out kszDNSPacket
	if len(p) < 28 { return out, false }
	switch p[0] >> 4 {
	case 4:
		h := int(p[0]&15)*4
		total := int(binary.BigEndian.Uint16(p[2:4]))
		if h < 20 || total > len(p) || total < h+8+12 || p[9] != 17 { return out, false }
		// Any IPv4 fragmentation requires reassembly; leave it on the ordinary AWG path.
		if binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 { return out, false }
		out.ipVersion, out.ipHeaderLen, out.ipPayloadEnd = 4, h, total
		copy(out.source[:4], p[12:16]); copy(out.destination[:4], p[16:20])
	case 6:
		total := 40 + int(binary.BigEndian.Uint16(p[4:6]))
		if len(p) < total || total < 60 { return out, false }
		next, offset, count := p[6], 40, 0
		// Walk only Hop-by-Hop and Destination Options. Fragment, Routing,
		// AH, ESP and unknown headers are deliberately not intercepted.
		for next == 0 || next == 60 {
			if count >= 8 || offset+2 > total { return out, false }
			extLen := (int(p[offset+1])+1)*8
			if extLen < 8 || offset+extLen > total { return out, false }
			next, offset = p[offset], offset+extLen
			count++
		}
		if next != 17 || offset+8+12 > total { return out, false }
		out.ipVersion, out.ipHeaderLen, out.ipPayloadEnd = 6, offset, total
		copy(out.source[:], p[8:24]); copy(out.destination[:], p[24:40])
	default:
		return out, false
	}
	out.udpOffset = out.ipHeaderLen
	if out.udpOffset+8+12 > out.ipPayloadEnd { return out, false }
	if binary.BigEndian.Uint16(p[out.udpOffset+2:out.udpOffset+4]) != 53 { return out, false }
	udpLen := int(binary.BigEndian.Uint16(p[out.udpOffset+4:out.udpOffset+6]))
	if udpLen < 20 || out.udpOffset+udpLen > out.ipPayloadEnd { return out, false }
	out.dnsOffset = out.udpOffset+8
	out.dnsEnd = out.udpOffset+udpLen
	dns := p[out.dnsOffset:out.dnsEnd]
	if !kszValidateDNSQuery(dns) { return out, false }
	return out, true
}

// kszDNSName decodes a DNS name while bounding compression-pointer traversal.
// It returns the next byte after the encoded name and a canonical, lower-case name.
func kszDNSName(msg []byte, start int) (int, string, bool) {
	if start < 0 || start >= len(msg) { return 0, "", false }
	pos, next, jumped, steps := start, 0, false, 0
	labels := make([]byte, 0, 64)
	for {
		if pos >= len(msg) || steps > 128 { return 0, "", false }
		steps++
		n := int(msg[pos])
		if n&0xc0 == 0xc0 {
			if pos+1 >= len(msg) { return 0, "", false }
			target := ((n & 0x3f) << 8) | int(msg[pos+1])
			// Compression pointers must point backward; this also prevents loops.
			if target >= pos || target >= len(msg) { return 0, "", false }
			if !jumped { next = pos + 2; jumped = true }
			pos = target
			continue
		}
		if n&0xc0 != 0 || n > 63 { return 0, "", false }
		pos++
		if n == 0 {
			if !jumped { next = pos }
			if len(labels) > 255 { return 0, "", false }
			return next, string(labels), true
		}
		if pos+n > len(msg) || len(labels)+n+1 > 255 { return 0, "", false }
		if len(labels) != 0 { labels = append(labels, '.') }
		for _, c := range msg[pos:pos+n] {
			if c >= 'A' && c <= 'Z' { c += 'a' - 'A' }
			labels = append(labels, c)
		}
		pos += n
	}
}

type kszDNSQuestion struct { name string; qtype, qclass uint16 }

func kszDNSQuestions(msg []byte) ([]kszDNSQuestion, int, bool) {
	if len(msg) < 12 { return nil, 0, false }
	count := int(binary.BigEndian.Uint16(msg[4:6]))
	if count < 1 || count > 16 { return nil, 0, false }
	questions := make([]kszDNSQuestion, 0, count)
	pos := 12
	for i := 0; i < count; i++ {
		next, name, ok := kszDNSName(msg, pos)
		if !ok || next+4 > len(msg) { return nil, 0, false }
		questions = append(questions, kszDNSQuestion{name: name, qtype: binary.BigEndian.Uint16(msg[next:next+2]), qclass: binary.BigEndian.Uint16(msg[next+2:next+4])})
		pos = next + 4
	}
	return questions, pos, true
}

// kszDNSMessageEnd validates all counted sections and rejects trailing or
// truncated bytes. RDATA is opaque but its declared length must be in bounds.
func kszDNSMessageEnd(msg []byte) (int, bool) {
	if len(msg) < 12 { return 0, false }
	_, pos, ok := kszDNSQuestions(msg)
	if !ok { return 0, false }
	counts := []int{int(binary.BigEndian.Uint16(msg[6:8])), int(binary.BigEndian.Uint16(msg[8:10])), int(binary.BigEndian.Uint16(msg[10:12]))}
	for _, count := range counts {
		for i := 0; i < count; i++ {
			next, _, valid := kszDNSName(msg, pos)
			if !valid || next+10 > len(msg) { return 0, false }
			rdlen := int(binary.BigEndian.Uint16(msg[next+8:next+10]))
			pos = next + 10
			if rdlen > len(msg)-pos { return 0, false }
			pos += rdlen
		}
	}
	if pos != len(msg) { return 0, false }
	return pos, true
}

func kszValidateDNSQuery(msg []byte) bool {
	if len(msg) < 12 || len(msg) > kszDoHMaxDNS || msg[2]&0x80 != 0 { return false }
	// The reserved Z bit must be clear; AD/CD remain permitted.
	if binary.BigEndian.Uint16(msg[2:4])&0x0040 != 0 { return false }
	_, ok := kszDNSMessageEnd(msg)
	return ok
}

func kszValidateDNSResponse(query, response []byte) bool {
	if !kszValidateDNSQuery(query) || len(response) < 12 || len(response) > kszDoHMaxDNS { return false }
	qflags := binary.BigEndian.Uint16(query[2:4])
	rflags := binary.BigEndian.Uint16(response[2:4])
	if rflags&0x8000 == 0 || rflags&0x0040 != 0 { return false }
	if binary.BigEndian.Uint16(query[:2]) != binary.BigEndian.Uint16(response[:2]) { return false }
	if (qflags&0x7800) != (rflags&0x7800) { return false }
	qQuestions, _, qok := kszDNSQuestions(query)
	rQuestions, _, rok := kszDNSQuestions(response)
	if !qok || !rok || len(qQuestions) != len(rQuestions) { return false }
	for i := range qQuestions {
		if qQuestions[i] != rQuestions[i] { return false }
	}
	_, ok := kszDNSMessageEnd(response)
	return ok
}

func kszDNSQuestionEnd(msg []byte) (int, bool) {
	if len(msg) < 12 { return 0, false }
	qd := int(binary.BigEndian.Uint16(msg[4:6]))
	if qd == 0 { return 12, true }
	pos := 12
	for q := 0; q < qd; q++ {
		for {
			if pos >= len(msg) { return 0, false }
			n := int(msg[pos]); pos++
			if n == 0 { break }
			if n&0xc0 != 0 || n > 63 || pos+n > len(msg) { return 0, false }
			pos += n
		}
		if pos+4 > len(msg) { return 0, false }
		pos += 4
	}
	return pos, true
}

func kszTruncateDNSResponse(msg []byte, maxPayload int) ([]byte, bool) {
	end, ok := kszDNSQuestionEnd(msg)
	if !ok || maxPayload < 12 || end > maxPayload { return nil, false }
	out := append([]byte(nil), msg[:end]...)
	out[2] |= 0x02
	binary.BigEndian.PutUint16(out[6:8], 0)
	binary.BigEndian.PutUint16(out[8:10], 0)
	binary.BigEndian.PutUint16(out[10:12], 0)
	return out, true
}

func kszChecksum(data []byte) uint16 {
	var sum uint32
	for len(data) >= 2 { sum += uint32(binary.BigEndian.Uint16(data[:2])); data = data[2:] }
	if len(data) == 1 { sum += uint32(data[0]) << 8 }
	for sum>>16 != 0 { sum = (sum & 0xffff) + (sum >> 16) }
	return ^uint16(sum)
}

func kszBuildDNSReply(original, dns []byte) ([]byte, bool) {
	meta, ok := kszParseUDPDNSQuery(original)
	if !ok || len(dns) < 12 || len(dns) > kszDoHMaxDNS || dns[2]&0x80 == 0 { return nil, false }
	out := make([]byte, meta.ipHeaderLen+8+len(dns))
	copy(out[:meta.ipHeaderLen+8], original[:meta.ipHeaderLen+8])
	copy(out[meta.dnsOffset:], dns)
	// Reverse IP addresses and UDP ports.
	if meta.ipVersion == 4 {
		copy(out[12:16], original[16:20]); copy(out[16:20], original[12:16])
		binary.BigEndian.PutUint16(out[2:4], uint16(len(out)))
		out[10], out[11] = 0, 0
		binary.BigEndian.PutUint16(out[10:12], kszChecksum(out[:meta.ipHeaderLen]))
	} else {
		copy(out[8:24], original[24:40]); copy(out[24:40], original[8:24])
		binary.BigEndian.PutUint16(out[4:6], uint16(len(out)-40))
	}
	binary.BigEndian.PutUint16(out[meta.udpOffset:meta.udpOffset+2], 53)
	binary.BigEndian.PutUint16(out[meta.udpOffset+2:meta.udpOffset+4], binary.BigEndian.Uint16(original[meta.udpOffset:meta.udpOffset+2]))
	binary.BigEndian.PutUint16(out[meta.udpOffset+4:meta.udpOffset+6], uint16(8+len(dns)))
	out[meta.udpOffset+6], out[meta.udpOffset+7] = 0, 0
	var pseudo []byte
	if meta.ipVersion == 4 {
		pseudo = make([]byte, 12+8+len(dns))
		copy(pseudo[0:4], out[12:16]); copy(pseudo[4:8], out[16:20])
		pseudo[9] = 17; binary.BigEndian.PutUint16(pseudo[10:12], uint16(8+len(dns)))
		copy(pseudo[12:], out[meta.udpOffset:])
	} else {
		pseudo = make([]byte, 40+8+len(dns))
		copy(pseudo[0:16], out[8:24]); copy(pseudo[16:32], out[24:40])
		binary.BigEndian.PutUint32(pseudo[32:36], uint32(8+len(dns)))
		pseudo[39] = 17; copy(pseudo[40:], out[meta.udpOffset:])
	}
	checksum := kszChecksum(pseudo)
	if checksum == 0 { checksum = 0xffff }
	binary.BigEndian.PutUint16(out[meta.udpOffset+6:meta.udpOffset+8], checksum)
	return out, true
}

var (
	kszDoHClientOnce sync.Once
	kszDoHClient *http.Client
)

func kszGetDoHClient() *http.Client {
	kszDoHClientOnce.Do(func() {
		transport := &http.Transport{
			TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12, ServerName: kszDoHHost},
			// Never reuse a resolver socket across AWG underlay or route changes.
			// A fresh socket must traverse the current VPN routing table per query.
			DisableKeepAlives: true,
			ForceAttemptHTTP2: false,
			DisableCompression: true,
			DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
				d := net.Dialer{Timeout: 3*time.Second, KeepAlive: 30*time.Second}
				var errs []error
				for _, literal := range kszDoHBootstrap {
					ip, err := netip.ParseAddr(literal); if err != nil { continue }
					conn, err := d.DialContext(ctx, network, net.JoinHostPort(ip.String(), "443"))
					if err == nil { return conn, nil }
					errs = append(errs, err)
				}
				return nil, errors.Join(errs...)
			},
		}
		kszDoHClient = &http.Client{Transport: transport, Timeout: kszDoHTimeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	})
	return kszDoHClient
}

func kszDoHQuery(ctx context.Context, dns []byte) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, kszDoHURL, bytes.NewReader(dns))
	if err != nil { return nil, err }
	req.Header.Set("Accept", "application/dns-message")
	req.Header.Set("Content-Type", "application/dns-message")
	req.Header.Set("Cache-Control", "no-store")
	resp, err := kszGetDoHClient().Do(req)
	if err != nil { return nil, err }
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK || resp.Header.Get("Content-Type") != "application/dns-message" { return nil, errors.New("DOH_RESPONSE_REJECTED") }
	body, err := io.ReadAll(io.LimitReader(resp.Body, kszDoHMaxDNS+1))
	if err != nil { return nil, err }
	if !kszValidateDNSResponse(dns, body) { return nil, errors.New("DOH_DNS_MESSAGE_INVALID") }
	return body, nil
}

func (device *Device) kszInterceptDNS(packet []byte) bool {
	meta, ok := kszParseUDPDNSQuery(packet)
	if !ok { return false }
	// Copy before the TUN read buffer is returned to the upstream packet pool.
	copyPacket := append([]byte(nil), packet[:meta.ipPayloadEnd]...)
	select {
	case device.kszDoHQueue <- copyPacket:
		return true
	default:
		device.log.Errorf("KSZ DoH queue full; DNS packet dropped (fail-closed)")
		return true
	}
}

func (device *Device) kszDoHBootstrapRouted() bool {
	// Require every literal bootstrap endpoint to be covered by an AWG peer
	// AllowedIP before opening a socket. Missing routes fail closed.
	for _, literal := range kszDoHBootstrap {
		ip, err := netip.ParseAddr(literal)
		if err != nil || device.allowedips.Lookup(ip.AsSlice()) == nil { return false }
	}
	return true
}

func (device *Device) kszDoHWorker() {
	for {
		select {
		case <-device.closed:
			return
		case packet := <-device.kszDoHQueue:
			meta, ok := kszParseUDPDNSQuery(packet); if !ok { continue }
			if !device.isUp() || !device.kszDoHBootstrapRouted() {
				device.log.Errorf("KSZ DoH blocked: AWG is down or bootstrap endpoints are not covered by AllowedIPs (fail-closed)")
				continue
			}
			query := packet[meta.dnsOffset:meta.dnsEnd]
			ctx, cancel := context.WithTimeout(context.Background(), kszDoHTimeout)
			stopCancel := make(chan struct{})
			go func() {
				select {
				case <-device.closed:
					cancel()
				case <-ctx.Done():
				case <-stopCancel:
				}
			}()
			response, err := kszDoHQuery(ctx, query)
			close(stopCancel)
			cancel()

			if err != nil {
				device.log.Errorf("KSZ DoH request failed; DNS packet dropped (fail-closed): %v", err)
				continue
			}
			if !device.isUp() || !device.kszDoHBootstrapRouted() {
				device.log.Errorf("KSZ DoH reply discarded after AWG route/state changed")
				continue
			}
			reply, ok := kszBuildDNSReply(packet, response); if !ok { continue }
			if mtu := int(device.tun.mtu.Load()); mtu > 0 && len(reply) > mtu {
				truncated, valid := kszTruncateDNSResponse(response, mtu-meta.ipHeaderLen-8)
				if !valid { device.log.Errorf("KSZ DoH reply exceeds TUN MTU and cannot be safely truncated"); continue }
				reply, ok = kszBuildDNSReply(packet, truncated)
				if !ok || len(reply) > mtu { device.log.Errorf("KSZ truncated DNS reply still exceeds TUN MTU"); continue }
			}
			device.kszTunWriteMu.Lock()
			_, err = device.tun.device.Write([][]byte{reply}, 0)
			device.kszTunWriteMu.Unlock()
			if err != nil && !device.isClosed() { device.log.Errorf("KSZ DoH TUN reply injection failed: %v", err) }
		}
	}
}
