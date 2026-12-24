# IP family selection policy

Added a platform-independent policy model for IPv4/IPv6 selection.

Modes:
- AUTO: select the reachable family with the best measured latency (IPv4 wins exact ties).
- AUTO_FAILOVER: keep the current family while its end-to-end probe succeeds; switch only after failure, and allow recovery when the other family becomes unavailable.
- IPV4_ONLY / IPV6_ONLY: force the selected family; do not silently fall back.

Important integration requirements:
- A probe must establish real connectivity using that family. An assigned address or successful DNS lookup alone is insufficient.
- Android's active network capabilities and LinkProperties should be inspected; the app must not modify the carrier APN behind the user's back.
- On Android, the VPN transport must preserve the chosen family end-to-end. Reconnecting may be required when changing family, depending on the upstream socket/tunnel implementation.
- Use bounded retries, a cooldown, and a stability window to avoid flapping between families.
- If the carrier/APN does not provide a family, that family is unavailable and cannot be conjured by the app.
- Current status: this is a tested Kotlin policy model only. The Android UI, active-network probing, socket binding, VPN restart/failover and runtime verification are not integrated yet.
