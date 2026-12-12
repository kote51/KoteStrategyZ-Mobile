# KSZ Premium UI Redesign

## Scope

This workstream replaces the current upstream-style settings presentation with a coherent KSZ interface. It is isolated from VPN, TUN, DNS, MTProto, and native engine behavior. It must preserve existing preference keys, service entry points, and click handlers.

Target: Android 7+; primary visual validation device Xiaomi 15T / Android 16.

## Visual system

- Deep ink/navy surfaces with restrained blue, cyan, violet, and emerald status accents.
- Large, readable headings; short explanatory copy; clear spacing and hierarchy.
- Rounded surfaces with subtle borders and depth, not a stack of identical generic cards.
- Motion is functional: connection-state transitions, progress, selection feedback, and expandable advanced settings. Respect system animator scale and reduced-motion preferences.
- Consistent top bars, back navigation, bottom-level destinations, empty/loading/error/success states.
- Every screen must remain usable on narrow devices and with large font scaling.

## Screen architecture

1. **Home** — connection state, primary connect/disconnect action, live traffic, AWG and DPI module summaries, quick access to diagnostics and activity.
2. **AmneziaWG** — tunnel state, selected config, peer/handshake and transfer summary, config management, Telegram MTProto action and its state.
3. **DPI protection** — dedicated control surface described below.
4. **DPI strategy diagnostics** — selected strategy, engine readiness, per-service probe results, last-known-good state, and actionable failure reason.
5. **Network diagnostics** — physical network, DNS/TCP/TLS split by IPv4/IPv6, Telegram TLS/WebSocket matrix, one shared copy/export report.
6. **Services and split routing** — installed-app search and selection, include/exclude mode, per-service routing state.
7. **Settings, configurations, and event log** — grouped settings, saved configurations, bounded event history and TXT export.

## DPI protection screen

The current PreferenceFragmentCompat list is not an acceptable primary DPI interface. Replace its presentation with a dedicated KSZ screen while retaining the existing preference contract.

### Main hierarchy

- Header: **DPI-защита**, short status subtitle, settings/overflow action.
- State panel: OFF / STARTING / ACTIVE / DEGRADED / ERROR, current engine, local proxy endpoint, and last state transition. The state must come from the actual service status; never show a simulated green state.
- Primary action: one prominent start/stop control wired to the existing ServiceManager / VPN permission flow.
- Mode selector: **Авто / Профиль / Вручную**. If a mode is not backed by a real implementation, it must be visibly disabled or labelled experimental rather than pretending to work.
- Strategy section: current selected profile, profile description, and a real profile selector. Only profiles accepted by the bundled native engine may be selectable.
- Service coverage: YouTube, Discord, Telegram and other supported service routes with actual manager state; unknown or unverified routes are labelled honestly.
- Protocol controls: HTTP, HTTPS, UDP as independent existing preferences. Show dependencies and explain when a setting is inactive.
- Advanced settings: expandable groups for desync method, split position, OOB, fake packet, TLS record, host rules, proxy endpoint and engine arguments. Existing preference keys and validation remain authoritative.
- Footer: open diagnostics, view recent DPI events, restore safe defaults.

### Interaction and safety rules

- Do not change engine arguments, strategy IDs, proxy ports, VPN ownership, or network routing as a side effect of visual work.
- Preserve all current keys in byedpi_ui_settings.xml and byedpi_cmd_settings.xml, including defaults and validation.
- Never expose raw engine command-line arguments as the default user workflow; keep them under an explicitly advanced section.
- Do not offer unsupported strategy combinations. The bundled ciadpi version rejects some upstream presets; the UI must use the validated KSZ strategy catalog.
- Starting/stopping must call the real existing service path and reflect broadcasts/current appStatus.
- While the VPN service is active, settings that cannot safely be changed remain disabled with an explanation.
- No fake traffic counters, fake connection quality, or hard-coded success indicators.

## Acceptance criteria

- All seven screen groups above use the same visual language and navigation model.
- DPI settings remain backward-compatible with existing SharedPreferences and existing profiles.
- Every visible action has a real handler; no decorative/inert buttons.
- The DPI screen is tested for all service states and dynamic visibility of dependent controls.
- Existing AWG and MTProto flows are unchanged by this UI-only workstream.
- CI builds universal and per-ABI APKs; the PR records exact commit and Actions run.
- Xiaomi 15T visual smoke test is required before calling the redesign device-verified.

## Delivery sequence

1. Audit actual generated upstream screens and map each visible control to its existing key/handler.
2. Implement the shared KSZ visual primitives and DPI screen first.
3. Port the same system to AWG, diagnostics, services, settings, and logs.
4. Add UI contract tests and build APKs.
5. Verify navigation and real service states on Xiaomi 15T before accepting the redesign.

No merge to main. Keep this work isolated on its own feature branch.
