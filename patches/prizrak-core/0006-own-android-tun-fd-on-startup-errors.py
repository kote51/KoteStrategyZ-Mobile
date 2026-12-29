#!/usr/bin/env python3
"""Close the detached Android TUN FD when sing_tun.New fails before adopting it."""
from pathlib import Path
import sys

root = Path(sys.argv[1])
path = root / "listener/sing_tun/server.go"
source = path.read_text(encoding="utf-8")

old_import = '\t"github.com/metacubex/sing/common/ranges"\n'
new_import = old_import + '\t"golang.org/x/sys/unix"\n'
if source.count(old_import) != 1:
    raise SystemExit("Android TUN FD ownership: expected one sing-tun ranges import")
source = source.replace(old_import, new_import, 1)

old_listener = """\tl = &Listener{
\t\tclosed:  false,
\t\toptions: options,
\t\thandler: handler,
\t\ttunName: tunName,
\t}
\tdefer func() {
\t\tif err != nil {
\t\t\tl.Close()
\t\t\tl = nil
\t\t}
\t}()
"""
new_listener = """\tl = &Listener{
\t\tclosed:  false,
\t\toptions: options,
\t\thandler: handler,
\t\ttunName: tunName,
\t}
\t// Android detached the VPN TUN FD before entering Core. Until tunIf is
\t// assigned below, this constructor must close the FD on every early error.
\t// Once assigned, l.Close owns teardown and closes it exactly once.
\ttunFDTransferred := options.FileDescriptor <= 0
\tdefer func() {
\t\tif err != nil && options.FileDescriptor > 0 && !tunFDTransferred {
\t\t\t_ = unix.Close(options.FileDescriptor)
\t\t}
\t}()
\tdefer func() {
\t\tif err != nil {
\t\t\tl.Close()
\t\t\tl = nil
\t\t}
\t}()
"""
if source.count(old_listener) != 1:
    raise SystemExit("Android TUN FD ownership: expected one listener constructor block")
source = source.replace(old_listener, new_listener, 1)

old_transfer = "\tl.tunIf = tunIf\n"
new_transfer = "\tl.tunIf = tunIf\n\ttunFDTransferred = true\n"
if source.count(old_transfer) != 1:
    raise SystemExit("Android TUN FD ownership: expected one tunIf ownership transfer")
source = source.replace(old_transfer, new_transfer, 1)

path.write_text(source, encoding="utf-8")
print("Applied Android TUN FD startup ownership guard.")
