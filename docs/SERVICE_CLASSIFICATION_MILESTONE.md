# Service classification milestone

## Added

- `ServiceDomainClassifier` maps normalized DNS hostnames or TLS SNI names to
  YouTube, Discord, or Telegram.
- Matching is suffix-aware and boundary-safe: `api.telegram.org` matches,
  while `telegram.org.example.net` does not.
- Rules can be injected for tests and future updates.
- Unit tests cover normalization, subdomains, lookalikes, unknown hosts, and
  custom rule sets.
- The Android preparation script copies all portable core Kotlin sources into
  the Android app source tree, so this classifier is included in the APK build.

## Not yet connected to packet routing

This is a hostname classifier, not a packet parser. It does not inspect encrypted
payloads, extract TLS SNI, decode DNS, or identify Telegram MTProto flows by IP.
The current upstream VPN service still feeds all traffic through one ByeDPI
listener and one global parameter set.

The next data-plane milestone must:

1. Extract DNS names and TLS ClientHello SNI from flows without assuming every
   flow has visible SNI.
2. Maintain a flow-to-service decision for the lifetime of each connection.
3. Handle QUIC/UDP and Discord voice separately from TCP/TLS.
4. Handle Telegram endpoints that use raw IP / MTProto without hostname clues.
5. Apply service-specific engine policies without mutating global ByeDPI state.
6. Fall back safely to the existing global policy for unknown traffic.

Until those pieces are implemented and tested, independent per-service strategy
switching is not advertised as functional.
