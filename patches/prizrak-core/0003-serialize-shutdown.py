#!/usr/bin/env python3
"""Apply the serialized, error-reporting Prizrak-Core shutdown adaptation."""
from pathlib import Path
import sys

root = Path(sys.argv[1])

def replace_once(relative: str, old: str, new: str, label: str) -> None:
    path = root / relative
    source = path.read_text(encoding="utf-8")
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"{label}: expected exactly one source match, found {count}")
    path.write_text(source.replace(old, new, 1), encoding="utf-8")

replace_once(
    "listener/listener.go",
    '''func Cleanup() {
\tif err := closeTunListener(); err != nil {
\t\tlog.Errorln("Close TUN listener error: %s", err.Error())
\t}
}''',
    '''func Cleanup() error {
\treturn closeTunListener()
}''',
    "listener cleanup error propagation",
)

replace_once(
    "hub/executor/executor.go",
    '''func Shutdown() {
\tlistener.Cleanup()
\ttproxy.CleanupTProxyIPTables()
\tresolver.StoreFakePoolState()

\tlog.Warnln("Mihomo shutting down")
}''',
    '''func Shutdown() error {
\t// Serialize teardown with ApplyConfig. Both operations mutate the same
\t// process-global Core state and must never overlap.
\tmux.Lock()
\tdefer mux.Unlock()
\ttunnel.OnSuspend()
\terr := listener.Cleanup()
\ttproxy.CleanupTProxyIPTables()
\tresolver.StoreFakePoolState()

\tlog.Warnln("Mihomo shutting down")
\tif err != nil {
\t\treturn fmt.Errorf("close TUN listener: %w", err)
\t}
\treturn nil
}''',
    "serialized shutdown and TUN close error propagation",
)
print("Applied serialized Prizrak-Core shutdown patch.")
