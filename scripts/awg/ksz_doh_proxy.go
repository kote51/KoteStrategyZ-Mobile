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
		if binary.BigEndian.Uint16(p[6:8])&0x3fff != 0 { return out, false }
		out.ipVersion, out.ipHeaderLen, out.ipPayloadEnd = 4, h, total
		copy(out.source[:4], p[12:16]); copy(out.destination[:4], p[16:20])
	case 6:
		total := 40 + int(binary.BigEndian.Uint16(p[4:6]))
		// First implementation deliberately accepts only a direct UDP next-header.
		// Extension headers and fragments remain on the ordinary AWG path.
		if len(p) < total || total < 60 || p[6] != 17 { return out, false }
		out.ipVersion, out.ipHeaderLen, out.ipPayloadEnd = 6, 40, total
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
	if len(dns) > kszDoHMaxDNS || len(dns) < 12 || dns[2]&0x80 != 0 { return out, false }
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
			ForceAttemptHTTP2: true,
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

func kszDoHQuery(dns []byte) ([]byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), kszDoHTimeout)
	defer cancel()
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
	if len(body) < 12 || len(body) > kszDoHMaxDNS || body[2]&0x80 == 0 { return nil, errors.New("DOH_DNS_MESSAGE_INVALID") }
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
			if !device.kszDoHBootstrapRouted() {
				device.log.Errorf("KSZ DoH blocked: bootstrap endpoints are not covered by AWG AllowedIPs (fail-closed)")
				continue
			}
			query := packet[meta.dnsOffset:meta.dnsEnd]
			response, err := kszDoHQuery(query)
			if err == nil && (len(response) < 2 || !bytes.Equal(response[:2], query[:2])) {
				err = errors.New("DOH_DNS_TRANSACTION_ID_MISMATCH")
			}
			if err != nil {
				device.log.Errorf("KSZ DoH request failed; DNS packet dropped (fail-closed): %v", err)
				continue
			}
			reply, ok := kszBuildDNSReply(packet, response); if !ok { continue }
			if mtu := int(device.tun.mtu.Load()); mtu > 0 && len(reply) > mtu {
				device.log.Errorf("KSZ DoH reply exceeds TUN MTU; DNS packet dropped (fail-closed)")
				continue
			}
			device.kszTunWriteMu.Lock()
			_, err = device.tun.device.Write([][]byte{reply}, 0)
			device.kszTunWriteMu.Unlock()
			if err != nil && !device.isClosed() { device.log.Errorf("KSZ DoH TUN reply injection failed: %v", err) }
		}
	}
}
