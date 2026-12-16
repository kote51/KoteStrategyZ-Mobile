#!/usr/bin/env python3
"""Static contract for the Android physical-network socket-binding endpoint."""
from pathlib import Path

source = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/KszPhysicalNetworkSocketBinder.kt").read_text(encoding="utf-8")
required = (
    "fun publishSelectedNetwork(",
    "fun clearSelectedNetwork(",
    "fun bindSocket(",
    "fun verifySourceAddress(",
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
    "On any non-OK result, the native owner must close the descriptor.",
)
for token in required:
    if token not in source:
        raise SystemExit(f"Physical socket-binding contract missing: {token}")
if "bindProcessToNetwork" in source:
    raise SystemExit("Per-socket bridge must not change the process-wide default network")
print("Android physical-network socket-binding endpoint contract passed.")
