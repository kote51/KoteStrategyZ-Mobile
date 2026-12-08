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
- License: GNU GPL v3.0
- Included: the community proxy-test strategy list, copied as data to
  strategy-catalog/bye-bye-dpi-proxytest.list and bundled into the app as
  ksz-bye-bye-dpi-strategies.list. The catalog loader filters options known to
  be unsupported on Android. The strategy-testing workflow is independently
  implemented in KSZ; the original ByeByeDPI UI and service code are not copied.
- Author credit: romanvht and ByeByeDPI contributors.
- License text: LICENSES/ByeByeDPI-GPL-3.0.txt.

## Reviewed, not vendored

### zapret-discord-youtube — Flowseal; upstream zapret by bol-van
- Source: https://github.com/Flowseal/zapret-discord-youtube
- License stated by its LICENSE.txt: MIT (copyright bol-van and Flowseal).
- Reviewed for strategy architecture and service-specific ideas. The Windows
  nfqws / WinDivert runtime and zapret2 Lua scripts are not included in KSZ:
  they are not a drop-in Android VpnService/ByeDPI transport.
- No Flowseal or bol-van source code is copied into this repository at this stage.

### tg-ws-proxy — Flowseal
- Source: https://github.com/Flowseal/tg-ws-proxy
- License: MIT, copyright Flowseal.
- Reviewed for local MTProto-over-WebSocket transport architecture. KSZ has an
  independently written Kotlin parser for the 64-byte obfuscated MTProto init
  packet (AES-CTR, transport tag, DC/media identification), based on the
  documented protocol behavior. The Python runtime, WebSocket relay, fallback
  logic and UI are not copied or bundled. A native Android relay and explicit
  Telegram proxy setup are still required before this can be used.
- Keep Flowseal's MIT license and copyright notice for any future derived or
  substantial ported components; the current Kotlin parser is independent code.

## Other upstream dependencies
- ByeDPI — hufrea, included through ByeDPIAndroid's submodule.
- hev-socks5-tunnel — heiher, included through ByeDPIAndroid's submodule.
- Their own source trees and license files are retained in the corresponding
  source archive. See the upstream submodule manifests for exact revisions.
