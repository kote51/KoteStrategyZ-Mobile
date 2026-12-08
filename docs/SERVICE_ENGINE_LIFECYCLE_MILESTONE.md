# Per-service engine lifecycle registry

The portable core now includes `ServiceEngineRegistry`, a thread-safe lifecycle model for the future native engine handles.

Each service (YouTube, Discord, Telegram) has its own lifecycle slot:
- STOPPED → STARTING → RUNNING → STOPPING → STOPPED
- startup/runtime failures are recorded only against the matching service slot;
- every start increments a generation number;
- late callbacks from an older generation are ignored after a replacement start.

This prevents asynchronous completion from an old engine instance from overwriting the status of a replacement instance. It also ensures a Telegram failure does not mutate YouTube or Discord state.

The registry is a control-plane primitive only. It does not allocate JNI handles, start ByeDPI, classify live packets, or route traffic. Those require the native context and TUN/SOCKS integration described in `NATIVE_ENGINE_ISOLATION_DESIGN.md`.
