# Android underlay callback contract

The native callback path is:

`dialer.DefaultSocketHook` -> Go `syscall.RawConn.Control` -> C JNI trampoline ->
Kotlin `KszPhysicalNetworkSocketBinder.protectAndBindSocketFd`.

The service must first publish a validated physical `Network` through the binder,
then register that network ID and monotonically increasing generation through
`PrizrakCoreNative.registerUnderlay`. On loss or before teardown it must clear
the native callback with a newer generation.

Each socket is protected before binding. The Kotlin endpoint duplicates the
descriptor with `ParcelFileDescriptor.fromFd`, so it never adopts or closes the
Go-owned original. Missing/stale network state and JNI exceptions fail closed.
No process-wide network binding or default-route retry is permitted.

This contract is not yet a full VPN implementation. Connected TCP/UDP `DialContext` sockets are source-verified after connect;
unconnected `ListenPacket` UDP sockets still lack post-send source verification.
The dedicated service, TUN handoff, DNS/data-plane integration, and Android
device tests remain blockers.
