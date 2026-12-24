#!/usr/bin/env python3
"""Static contract for the Android physical-network socket-binding endpoint."""
from pathlib import Path

source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")
required = (
    "fun publishSelectedNetwork(",
    "fun clearSelectedNetwork(",
    "fun bindSocket(",
    "fun verifySourceAddress(",
    "fun verifySocketSourceFd(",
    "Os.getsockname(pfd.fileDescriptor)",
    "verifySourceAddress(connectivity, socketAddress.address, expectedNetworkId, expectedGeneration)",
    "network.bindSocket(descriptor)",
    "connectivity.getNetworkCapabilities(network)",
    "connectivity.getLinkProperties(network)",
    "NET_CAPABILITY_VALIDATED",
    "NET_CAPABILITY_INTERNET",
    "TRANSPORT_VPN",
    "expectedGeneration != selectedGeneration",
    "expectedNetworkId != selectedNetworkId",
    "selectedNetwork !== network",
    "SOURCE_NOT_ON_NETWORK",
    "descriptor.valid()",
    "The native caller retains ownership of its descriptor.",
    "fun bindSocketFd(",
    "ParcelFileDescriptor.fromFd(fd)",
    "duplicate.use { pfd ->",
    "bindSocket(connectivity, pfd.fileDescriptor, expectedNetworkId, expectedGeneration)",
    "FD_DUPLICATION_FAILED = -7",
    "verifySourceAddress(\n                    connectivity,\n                    socketAddress.address,\n                    expectedNetworkId,\n                    expectedGeneration,\n                )",
    "Binding success alone is not proof that the kernel selected",
)
for token in required:
    if token not in source:
        raise SystemExit(f"Physical socket-binding contract missing: {token}")
if "bindProcessToNetwork" in source:
    raise SystemExit("Per-socket bridge must not change the process-wide default network")
print("Android physical-network socket-binding endpoint contract passed.")

# The JNI-facing method must duplicate, never adopt or close, the Go-owned FD.
fd_entry = source.split("fun bindSocketFd(", 1)[1].split("/** Verify getsockname()", 1)[0]
if "ParcelFileDescriptor.fromFd(fd)" not in fd_entry or "duplicate.use" not in fd_entry:
    raise SystemExit("JNI FD bridge must bind and close only a duplicate descriptor")
if "adoptFd(" in fd_entry:
    raise SystemExit("JNI FD bridge must not adopt/close the caller-owned descriptor")
if "catch (_: IOException)" not in fd_entry or "catch (_: RuntimeException)" not in fd_entry:
    raise SystemExit("JNI FD bridge must convert duplicate-close failures into a status, not leak a JNI exception")
# The socket hook executes before connect(): protect first, bind second, and
# defer getsockname/source validation until the native caller reports connect success.
protected_entry = source.split("fun protectAndBindSocketFd(", 1)[1].split("/**", 1)[0]
if "vpnService.protect(pfd.fd)" not in protected_entry:
    raise SystemExit("Prizrak socket hook must protect the socket before binding")
if protected_entry.index("vpnService.protect(pfd.fd)") > protected_entry.index("bindSocket("):
    raise SystemExit("Prizrak socket hook must protect before binding")
if "Os.getsockname(" in protected_entry or "verifySourceAddress(" in protected_entry:
    raise SystemExit("Pre-connect socket hook must not validate an unassigned source address")
if "verifySocketSourceFd()" not in protected_entry:
    raise SystemExit("Socket hook must document mandatory post-connect source verification")
post_connect_entry = source.split("fun verifySocketSourceFd(", 1)[1].split("/**", 1)[0]
if "Os.getsockname(pfd.fileDescriptor)" not in post_connect_entry:
    raise SystemExit("Post-connect verifier must inspect the kernel-selected source address")
if "verifySourceAddress(" not in post_connect_entry:
    raise SystemExit("Post-connect verifier must validate source address/network/generation")
if "SOURCE_NOT_ON_NETWORK" not in post_connect_entry:
    raise SystemExit("Post-connect source verifier must fail closed")
