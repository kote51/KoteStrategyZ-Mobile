# Bounded connection recovery policy

Added a platform-independent recovery policy for network and future service-specific adapters.

Behavior:
- Exponential reconnect delay (default 1s, 2s, 4s, 8s, 16s; capped at 30s).
- Retry limit; after the limit the policy enters safe mode instead of reconnecting forever.
- A successful probe does not immediately erase failure history. The connection must remain healthy for a stability window.
- Retry deadline is explicit so Android WorkManager/service code can schedule or gate attempts.
- Safe mode does not silently restart itself; an adapter or user action must explicitly recover.

Integration boundary:
- This module computes decisions only. It does not own timers, Android services, VPN lifecycle, connectivity callbacks, or UI.
- The Android adapter must test real service reachability, use bounded scheduling, and avoid restarting the VPN on every transient packet loss.
- Safe mode should preserve ordinary connectivity wherever possible and must never alter carrier APN settings.
