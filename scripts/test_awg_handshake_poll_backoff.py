#!/usr/bin/env python3
"""Static integration contract for bounded AWG peer-handshake polling."""
from pathlib import Path

source = Path(
    "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt"
).read_text(encoding="utf-8")
policy = Path(
    "core/src/main/kotlin/com/kotestrategyz/core/AwgHandshakePollPolicy.kt"
).read_text(encoding="utf-8")

required_source = (
    "private fun scheduleUnderlayPeerHandshakeCheck(context: Context)",
    "private fun scheduleUnderlayPeerHandshakeAttempt(",
    "peerCheckGeneration.get() != generation",
    "peerCheckGeneration.compareAndSet(generation, generation + 1)",
    "deadlineElapsedRealtime - SystemClock.elapsedRealtime()",
    "AwgHandshakePollPolicy.nextDelayMillis(",
    "delayMillis = 0L",
    "delayMillis, TimeUnit.MILLISECONDS",
    "val snapshot = diagnostics(context)",
    "\"Пир не отвечает (\" + snapshot.network",
    "\"endpoint\" to (snapshot.endpoint ?: \"unknown\")",
    "\"network\" to snapshot.network",
)
for token in required_source:
    if token not in source:
        raise SystemExit(f"AWG handshake backoff integration missing: {token}")

if "scheduleAtFixedRate(" in source:
    raise SystemExit("AWG post-handover handshake polling must not use a fixed-rate loop")

required_policy = (
    "FIRST_RETRY_DELAY_MS = 1_000L",
    "SECOND_RETRY_DELAY_MS = 2_000L",
    "THIRD_RETRY_DELAY_MS = 4_000L",
    "MAX_RETRY_DELAY_MS = 8_000L",
    "minOf(interval, remainingMillis)",
)
for token in required_policy:
    if token not in policy:
        raise SystemExit(f"AWG handshake backoff policy missing: {token}")

print("AWG peer-handshake polling retains deadline/generation fences and reports peer endpoint plus physical network on timeout.")
