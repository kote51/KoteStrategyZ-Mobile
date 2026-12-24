#!/usr/bin/env python3
"""Use a connected UDP socket for Android hooked ListenPacket flows.

The pinned Core's only ListenPacket caller supplies a concrete remote endpoint
through singDialer. A connected UDP socket lets the Android verifier inspect
getsockname() after connect and before the first payload. Non-Android behavior
is left unchanged.
"""
from pathlib import Path
import sys

root = Path(sys.argv[1])
path = root / "component/dialer/dialer.go"
source = path.read_text(encoding="utf-8")

anchor = '''func ListenPacket(ctx context.Context, network, address string, rAddrPort netip.AddrPort, options ...Option) (net.PacketConn, error) {
\topt := applyOptions(options...)

\tlc := &net.ListenConfig{}
'''
replacement = '''func ListenPacket(ctx context.Context, network, address string, rAddrPort netip.AddrPort, options ...Option) (net.PacketConn, error) {
\topt := applyOptions(options...)

\tif DefaultSocketHook != nil {
\t\treturn listenConnectedPacket(ctx, network, address, rAddrPort, opt)
\t}

\tlc := &net.ListenConfig{}
'''
if anchor in source:
    source = source.replace(anchor, replacement, 1)
elif replacement not in source:
    raise SystemExit("ListenPacket entry changed; refusing connected-UDP patch")

marker = '''func dialContext(ctx context.Context, network string, destination netip.Addr, port string, opt option) (net.Conn, error) {
'''
addition = '''// connectedPacketConn adapts a connected UDP net.Conn to net.PacketConn.
type connectedPacketConn struct {
\tnet.Conn
}

func (c *connectedPacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
\tn, err := c.Read(p)
\treturn n, c.RemoteAddr(), err
}

func (c *connectedPacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
\tif addr == nil || addr.String() != c.RemoteAddr().String() {
\t\treturn 0, errors.New("connected UDP packet destination does not match the protected peer")
\t}
\treturn c.Write(p)
}

func listenConnectedPacket(ctx context.Context, network, localAddress string, remote netip.AddrPort, opt option) (net.PacketConn, error) {
\tif !remote.IsValid() || !remote.Addr().IsValid() || remote.Port() == 0 {
\t\treturn nil, errors.New("Android underlay requires a concrete UDP remote endpoint")
\t}
\tif DefaultSocketVerifier == nil {
\t\treturn nil, errors.New("Android underlay requires connected UDP source verification")
\t}

\tnetDialer := &net.Dialer{}
\tswitch configured := opt.netDialer.(type) {
\tcase nil:
\tcase *net.Dialer:
\t\tcopy := *configured
\t\tnetDialer = &copy
\tdefault:
\t\treturn nil, errors.New("custom net dialer is not permitted with the Android underlay hook")
\t}
\tif localAddress != "" {
\t\tlocal, err := net.ResolveUDPAddr(network, localAddress)
\t\tif err != nil {
\t\t\treturn nil, fmt.Errorf("resolve local UDP address: %w", err)
\t\t}
\t\tnetDialer.LocalAddr = local
\t}
\tsocketHookToToDialer(netDialer)
\tconn, err := netDialer.DialContext(ctx, network, remote.String())
\tif err != nil {
\t\treturn nil, err
\t}
\trawConn, ok := conn.(syscall.Conn)
\tif !ok {
\t\t_ = conn.Close()
\t\treturn nil, errors.New("connected UDP socket does not expose syscall.RawConn")
\t}
\traw, err := rawConn.SyscallConn()
\tif err != nil {
\t\t_ = conn.Close()
\t\treturn nil, err
\t}
\tif err = DefaultSocketVerifier(raw); err != nil {
\t\t_ = conn.Close()
\t\treturn nil, err
\t}
\treturn &connectedPacketConn{Conn: conn}, nil
}

''' + marker
if addition in source:
    pass
elif source.count(marker) == 1:
    source = source.replace(marker, addition, 1)
else:
    raise SystemExit("dialContext insertion point changed; refusing connected-UDP patch")

path.write_text(source, encoding="utf-8")

test = root / "component/dialer/android_packetconn_test.go"
test.write_text(r'''package dialer

import (
	"errors"
	"context"
	"io"
	"net"
	"net/netip"
	"syscall"
	"testing"
	"time"
)

type packetTestConn struct {
	remote net.Addr
	wrote  []byte
}

func (c *packetTestConn) Read([]byte) (int, error)         { return 0, io.EOF }
func (c *packetTestConn) Write(p []byte) (int, error)      { c.wrote = append(c.wrote, p...); return len(p), nil }
func (c *packetTestConn) Close() error                     { return nil }
func (c *packetTestConn) LocalAddr() net.Addr              { return &net.UDPAddr{IP: net.IPv4(10, 0, 0, 2), Port: 40000} }
func (c *packetTestConn) RemoteAddr() net.Addr             { return c.remote }
func (c *packetTestConn) SetDeadline(time.Time) error      { return nil }
func (c *packetTestConn) SetReadDeadline(time.Time) error  { return nil }
func (c *packetTestConn) SetWriteDeadline(time.Time) error { return nil }


func TestListenConnectedPacketHooksAndVerifiesBeforePayload(t *testing.T) {
	server, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 0})
	if err != nil { t.Fatal(err) }
	defer server.Close()
	remote, err := netip.ParseAddrPort(server.LocalAddr().String())
	if err != nil { t.Fatal(err) }

	oldHook, oldVerifier := DefaultSocketHook, DefaultSocketVerifier
	defer func() { DefaultSocketHook, DefaultSocketVerifier = oldHook, oldVerifier }()
	hookCalled, verifierCalled := false, false
	DefaultSocketHook = func(network, address string, raw syscall.RawConn) error {
		hookCalled = true
		return nil
	}
	DefaultSocketVerifier = func(raw syscall.RawConn) error {
		if !hookCalled { t.Fatal("source verifier ran before socket hook") }
		verifierCalled = true
		return nil
	}

	conn, err := listenConnectedPacket(context.Background(), "udp", "", remote, option{})
	if err != nil { t.Fatal(err) }
	defer conn.Close()
	if !hookCalled || !verifierCalled { t.Fatalf("hook/verifier = %v/%v", hookCalled, verifierCalled) }

	payload := []byte("first-packet")
	peer := &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(remote.Port())}
	if _, err := conn.WriteTo(payload, peer); err != nil { t.Fatal(err) }
	if err := server.SetReadDeadline(time.Now().Add(time.Second)); err != nil { t.Fatal(err) }
	buf := make([]byte, 64)
	n, _, err := server.ReadFromUDP(buf)
	if err != nil { t.Fatal(err) }
	if string(buf[:n]) != string(payload) { t.Fatalf("server received %q", buf[:n]) }

	if _, err := server.WriteToUDP([]byte("reply"), conn.LocalAddr().(*net.UDPAddr)); err != nil { t.Fatal(err) }
	if err := conn.SetReadDeadline(time.Now().Add(time.Second)); err != nil { t.Fatal(err) }
	n, addr, err := conn.ReadFrom(buf)
	if err != nil { t.Fatal(err) }
	if string(buf[:n]) != "reply" || addr.String() != conn.RemoteAddr().String() {
		t.Fatalf("ReadFrom = %q from %v, want reply from %v", buf[:n], addr, conn.RemoteAddr())
	}
}

func TestConnectedPacketConnRejectsDifferentPeer(t *testing.T) {
	peer := &net.UDPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 53}
	raw := &packetTestConn{remote: peer}
	conn := &connectedPacketConn{Conn: raw}
	if _, err := conn.WriteTo([]byte("payload"), &net.UDPAddr{IP: net.IPv4(8, 8, 8, 8), Port: 53}); err == nil {
		t.Fatal("WriteTo accepted a destination different from the protected peer")
	}
	if len(raw.wrote) != 0 {
		t.Fatal("payload was written before destination validation")
	}
}

func TestConnectedPacketConnWritesOnlyToPeer(t *testing.T) {
	peer := &net.UDPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 53}
	raw := &packetTestConn{remote: peer}
	conn := &connectedPacketConn{Conn: raw}
	n, err := conn.WriteTo([]byte("payload"), peer)
	if err != nil || n != len("payload") {
		t.Fatalf("WriteTo(peer) = %d, %v", n, err)
	}
	if string(raw.wrote) != "payload" {
		t.Fatalf("unexpected payload %q", raw.wrote)
	}
}

func TestConnectedPacketConnReadFromReturnsPeer(t *testing.T) {
	peer := &net.UDPAddr{IP: net.IPv4(1, 1, 1, 1), Port: 53}
	conn := &connectedPacketConn{Conn: &packetTestConn{remote: peer}}
	_, addr, err := conn.ReadFrom(make([]byte, 8))
	if !errors.Is(err, io.EOF) {
		t.Fatalf("ReadFrom error = %v, want EOF", err)
	}
	if addr == nil || addr.String() != peer.String() {
		t.Fatalf("ReadFrom address = %v, want %v", addr, peer)
	}
}
''', encoding="utf-8")
print("Patched Android hooked ListenPacket to use a connected UDP socket with pre-payload source verification.")
