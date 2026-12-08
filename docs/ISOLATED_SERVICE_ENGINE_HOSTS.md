# Isolated Android Service Engine Hosts

## Implemented foundation

- YouTube, Discord and Telegram now have dedicated Android Service components.
- The build integration registers each component with a distinct Android process: :ksz_youtube_engine, :ksz_discord_engine, :ksz_telegram_engine.
- Each process creates its own ByeDpiProxy instance and therefore its own copy of the upstream process-global native ByeDPI state.
- Each worker binds a unique loopback SOCKS port: 18101, 18102, 18103.
- Worker startup is reported as ready only after a SOCKS5 greeting/handshake succeeds.
- SNI placeholders are replaced with a service-specific hostname.
- KSZServiceEngineManager starts/stops workers and receives package-scoped state broadcasts.

## Not yet connected to live traffic

This milestone does not make the three engines active routes for applications yet.

The current upstream TUN adapter still sends traffic to its existing shared SOCKS endpoint. The portable PacketClassificationPipeline is not yet called from the upstream TUN packet loop, and the ServiceEngineRouteTable is not yet connected to a live SOCKS/TUN dispatcher.

Until that integration and device validation are complete:
- the existing shared engine remains the live traffic path;
- the isolated workers are an available process/lifecycle foundation, not proof of per-app routing;
- unknown, UDP and IP-only flows must not be silently sent to the wrong service engine.

## Required next integration

1. Feed TUN packet observations into DNS/SNI classification while preserving TCP flow identity.
2. Route classified TCP flows to the matching worker's SOCKS port.
3. Preserve a safe default route for unknown traffic and define explicit UDP handling.
4. Verify startup/stop/restart races, endpoint liveness and profile binding.
5. Run Android device tests on Wi-Fi and cellular before enabling the dispatcher by default.
