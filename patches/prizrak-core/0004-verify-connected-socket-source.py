#!/usr/bin/env python3
"""Patch the pinned Prizrak-Core dialer to verify connected socket source addresses."""
from pathlib import Path
import sys

root = Path(sys.argv[1])
hook = root / "component/dialer/socket_hook.go"
dialer = root / "component/dialer/dialer.go"

s = hook.read_text(encoding="utf-8")
marker = "var DefaultSocketHook SocketControl\n"
addition = marker + """
// SocketVerifier validates the kernel-selected source address after connect.
type SocketVerifier func(conn syscall.RawConn) error

// DefaultSocketVerifier is installed by the Android host alongside DefaultSocketHook.
var DefaultSocketVerifier SocketVerifier
"""
if "type SocketVerifier func(" not in s:
    if s.count(marker) != 1:
        raise SystemExit("Pinned Core socket-hook declaration changed; refusing unsafe verifier patch")
    s = s.replace(marker, addition, 1)
    hook.write_text(s, encoding="utf-8")

s = dialer.read_text(encoding="utf-8")
old_custom = """\tdefault:
\t\treturn netDialer.DialContext(ctx, network, address)
"""
new_custom = """\tdefault:
\t\tif DefaultSocketHook != nil {
\t\t\treturn nil, errors.New("custom net dialer is not permitted with the Android underlay hook")
\t\t}
\t\treturn netDialer.DialContext(ctx, network, address)
"""
if old_custom in s:
    s = s.replace(old_custom, new_custom, 1)
elif new_custom not in s:
    raise SystemExit("Pinned Core custom-dialer branch changed; refusing unsafe patch")

old_dial = "\treturn dialer.DialContext(ctx, network, address)\n"
new_dial = """\tconn, err := dialer.DialContext(ctx, network, address)
\tif err != nil {
\t\treturn nil, err
\t}
\tif DefaultSocketVerifier != nil {
\t\trawConn, ok := conn.(syscall.Conn)
\t\tif !ok {
\t\t\t_ = conn.Close()
\t\t\treturn nil, errors.New("connected socket does not expose syscall.RawConn for source verification")
\t\t}
\t\traw, rawErr := rawConn.SyscallConn()
\t\tif rawErr != nil {
\t\t\t_ = conn.Close()
\t\t\treturn nil, rawErr
\t\t}
\t\tif verifyErr := DefaultSocketVerifier(raw); verifyErr != nil {
\t\t\t_ = conn.Close()
\t\t\treturn nil, verifyErr
\t\t}
\t}
\treturn conn, nil
"""
if old_dial in s:
    s = s.replace(old_dial, new_dial, 1)
elif new_dial not in s:
    raise SystemExit("Pinned Core dial return changed; refusing unsafe post-connect verifier patch")

dialer.write_text(s, encoding="utf-8")
print("Patched pinned Prizrak-Core to verify connected TCP/UDP source addresses.")
