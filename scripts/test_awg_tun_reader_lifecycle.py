#!/usr/bin/env python3
"""Regression guard for the pinned Android AWG TUN reader/close lifecycle."""
from pathlib import Path
import sys

if len(sys.argv) != 3:
    raise SystemExit("usage: test_awg_tun_reader_lifecycle.py <amneziawg-go-module> <android-engine-root>")

module = Path(sys.argv[1]).resolve()
android = Path(sys.argv[2]).resolve()

def read(path: Path) -> str:
    if not path.is_file():
        raise SystemExit(f"required pinned AWG lifecycle source missing: {path}")
    return path.read_text(encoding="utf-8")

api = read(android / "awg-tunnel/tools/libwg-go/api-android.go")
backend = read(android / "awg-tunnel/src/main/java/org/amnezia/awg/backend/GoBackend.java")
native_tun = read(module / "tun/tun_linux.go")
reader = read(module / "device/send.go")
device = read(module / "device/device.go")

def require(source: str, tokens: tuple[str, ...], label: str) -> None:
    for token in tokens:
        if token not in source:
            raise SystemExit(f"{label}: missing lifecycle contract: {token}")

require(backend, (
    "builder.setBlocking(true)",
    "builder.establish()",
    "tun.detachFd()",
    "awgTurnOn(tunnel.getName(), tun.detachFd(), goConfig)",
    "awgTurnOff(handleToClose)",
), "Android GoBackend")
require(api, (
    "tun.CreateUnmonitoredTUNFromFD(int(tunFd))",
    "device := device.NewDevice(tun, conn.NewStdNetBind(), logger)",
    "handle.device.Close()",
), "Android JNI handoff")
require(native_tun, (
    "func CreateUnmonitoredTUNFromFD(fd int)",
    "unix.SetNonblock(fd, true)",
    'file := os.NewFile(uintptr(fd), "/dev/tun")',
    "n, err := tun.tunFile.Read(readInto)",
    "if errors.Is(err, syscall.EBADFD)",
    "func (tun *NativeTun) Close() error",
    "err2 = tun.tunFile.Close()",
), "Native TUN descriptor")
require(reader, (
    "func (device *Device) RoutineReadFromTUN()",
    "device.state.stopping.Done()",
    "device.tun.device.Read(bufs, sizes, offset)",
    "errors.Is(readErr, tun.ErrTooManySegments)",
    "if !device.isClosed()",
    "go device.Close()",
    "return",
), "TUN reader")
require(device, (
    "func (device *Device) Close()",
    "device.tun.device.Close()",
    "device.state.stopping.Wait()",
), "Device shutdown")

close_start = device.index("func (device *Device) Close()")
close_body = device[close_start:]
close_end = close_body.index("\n}\n")
close_body = close_body[:close_end]
if close_body.index("device.tun.device.Close()") > close_body.index("device.state.stopping.Wait()"):
    raise SystemExit("Device shutdown: TUN must close before waiting for the blocked reader")
if reader.index("errors.Is(readErr, tun.ErrTooManySegments)") > reader.index("if !device.isClosed()"):
    raise SystemExit("TUN reader: recoverable segment overflow must be handled before terminal read errors")

print("AWG TUN reader lifecycle contract passed: idle reads are not treated as stalls; terminal read errors close the device; shutdown closes the TUN before joining the reader.")
