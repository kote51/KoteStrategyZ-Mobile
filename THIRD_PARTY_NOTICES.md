# Third-party notices for KSZ (KoteStrategyZ)

KSZ is an independent Android fork based on ByeDPIAndroid. This file records
the upstream projects reviewed and the components actually included.

## Included source / data

### ByeDPIAndroid — dovecoteescapee
- Source: https://github.com/dovecoteescapee/ByeDPIAndroid
- Version used as Android transport base: tag v1.2.0
- License: GNU GPL v3.0
- Included: upstream Android VpnService/TUN application base and its native
  integration, with KSZ changes described in the build notice.
- Original copyright and GPL text are retained in the upstream tree and in
  LICENSES/ByeDPIAndroid-GPL-3.0.txt.

### ByeByeDPI — romanvht
- Source: https://github.com/romanvht/ByeByeDPI
- Reference release: v.1.8.3 (2026-12-10).
- License: GNU GPL v3.0.
- Included: proxy-test strategy data, copied to
  strategy-catalog/bye-bye-dpi-proxytest.list and bundled as
  ksz-bye-bye-dpi-strategies.list; additionally, the hufrea/ByeDPI native
  submodule is advanced by scripts/prepare-engine.sh to commit
  ba532298de7b28cfe854aea83d061369d13ca290, the native revision pinned by
  Roman's v.1.8.3 tree.
- KSZ intentionally retains the dovecoteescapee Android wrapper, KSZ JNI
  entry points, separate per-service Android processes, and KSZ's own TUN
  routing hooks. Roman's newer shared NativeEngine/NativeSession service
  runtime and HEV tunnel implementation are not copied in this migration step.
- This is a staged native-core upgrade, not a claim that the full Roman app
  runtime has been ported. Android NDK compilation and physical-device service
  lifecycle/HTTPS tests are required before treating the migration as working.
- Author credit: romanvht, hufrea and contributors.
- License text: LICENSES/ByeByeDPI-GPL-3.0.txt.

## Reviewed, not vendored

### zapret-discord-youtube — Flowseal; upstream zapret by bol-van
- Source: https://github.com/Flowseal/zapret-discord-youtube
- License stated by its LICENSE.txt: MIT (copyright bol-van and Flowseal).
- Reviewed for strategy architecture and service-specific ideas. The Windows
  nfqws / WinDivert runtime and zapret2 Lua scripts are not included in KSZ:
  they are not a drop-in Android VpnService/ByeDPI transport.
- No Flowseal or bol-van source code is copied into this repository.

### tg-ws-proxy — Flowseal
- Source: https://github.com/Flowseal/tg-ws-proxy
- License: MIT, copyright Flowseal.
- Source reviewed for local MTProto-over-WebSocket architecture and protocol behavior.
- KSZ contains independently authored Kotlin components: a bounded obfuscated-init
  parser, per-session AES-CTR stream handling, DC/media route catalog, bounded
  MTProto packet splitter, RFC 6455 frame codec, TLS WebSocket connector and an
  optional loopback relay implementation.
- No Python source from tg-ws-proxy is copied or bundled. The Kotlin code is a
  clean implementation based on protocol behavior and interoperability review,
  not a direct port. The upstream Python runtime, worker pools, Cloudflare
  fronting, fake-TLS camouflage and UI are not included.
- The relay is wired into the generated KSZ VPN service lifecycle and a one-tap
  Telegram import action is exposed in MainActivity. It has not been verified
  against live Telegram accounts or physical devices. It remains experimental
  and must not be presented as a working Telegram feature until end-to-end tests pass.
- Flowseal's MIT license is retained in LICENSES/tg-ws-proxy-MIT.txt.

### tg-ws-proxy-android — ihtfw
- Source: https://github.com/ihtfw/tg-ws-proxy-android
- License: MIT (as identified by the upstream repository).
- Reviewed for WebSocket pooling, Cloudflare Worker/Proxy fallback, route
  diagnostics, and MTProto packet/handshake test ideas.
- No ihtfw source code is copied or bundled in KSZ 44 at this stage. The
  fallback admission policy is independently authored in Kotlin. If upstream
  implementation code is later copied or adapted, preserve the exact upstream
  copyright notice and MIT license text, including applicable Flowseal credits.

## Other upstream dependencies
- ByeDPI — hufrea, included through ByeDPIAndroid's submodule.
- hev-socks5-tunnel — heiher, included through ByeDPIAndroid's submodule.
- Their own source trees and license files are retained in the corresponding
  source archive. See the upstream submodule manifests for exact revisions.
