# KSZ visual identity and UX specification

Status: design specification v1.0; implementation and device validation are not yet complete.
Branch: `work/ksz-45-mtproto-route-modes`
Product direction: **KSZ Cyber Core — Cybernetic Network Intelligence**.

## 1. Design principles

1. **Truth before decoration.** A visual state may be shown as connected, protected, healthy, or verified only when the corresponding subsystem reports and verifies that state. Unknown is not green.
2. **One clear primary action.** The current mode and the next useful action must be obvious without reading a technical manual.
3. **Progressive disclosure.** Everyday status is concise; route details, diagnostics, and raw events live one level deeper.
4. **Ownable identity.** KSZ has an original cybernetic cat and a restrained network-control aesthetic. Do not imitate Amnezia, WireGuard, or other VPN products.
5. **Accessible by default.** Color is never the only status signal; touch targets, text scaling, contrast, and reduced motion are required.
6. **Performance is part of UX.** Avoid continuous glow loops, heavy blur, large animated backgrounds, and expensive redraws.

## 2. Brand system

### Palette tokens

| Token | Hex | Purpose |
|---|---:|---|
| `ksz.canvas` | `#0B1018` | Main dark background |
| `ksz.surface` | `#121B27` | Cards and panels |
| `ksz.surfaceRaised` | `#192536` | Dialogs and elevated panels |
| `ksz.stroke` | `#29394B` | Dividers and outlines |
| `ksz.textPrimary` | `#F2F6FA` | Main text |
| `ksz.textSecondary` | `#A7B6C7` | Supporting text |
| `ksz.cyan` | `#39D8F2` | Active controls and verified active transport |
| `ksz.violet` | `#A78BFA` | Automation and intelligence |
| `ksz.turquoise` | `#35D6C0` | DNS and resolver domain |
| `ksz.warning` | `#F4A340` | Degraded or attention-needed state |
| `ksz.critical` | `#FF647C` | Failure and security-critical state |
| `ksz.success` | `#54D69A` | Verified success only |

Light theme semantic counterparts must be defined as separate tokens; do not mechanically invert the dark palette. All text/background pairs must be contrast-checked before release. Accent colors are accents, not large glowing fills.

### Typography

- Use the platform sans-serif for primary UI text; use a restrained monospace only for addresses, ports, counters, and terminal events.
- Suggested type scale: 12sp metadata, 14sp supporting, 16sp body, 20sp section title, 24sp screen title, 28sp primary connection state.
- Use sentence case for labels. Avoid all-caps headings and long technical labels.
- Respect Android font scaling; do not bake text into images.

### Spacing, shape, and components

- Base spacing unit: 4dp. Common gaps: 8, 12, 16, 20, 24dp.
- Cards: 16dp internal padding, 16dp radius, subtle 1dp outline; avoid nested card stacks.
- Primary buttons: minimum 48dp height, clear verb + object, visible pressed/disabled/loading states.
- Icon-only controls require accessible labels and tooltips.
- Status chips always pair a short word with an icon; color is supplementary.
- Use one consistent icon family and stroke weight. Do not use emoji as production status icons.

## 3. Cyber Cat mascot

Create an original compact cybernetic cat, not a derivative of a known game, anime, or technology mascot.

### Silhouette and visual language
- Recognizable feline head silhouette with two asymmetric but balanced pointed ears.
- Graphite/near-black shell, small cyan eye accents, restrained violet circuitry detail.
- A simple central forehead mark inspired by a network node / letter K geometry, not a copied logo.
- Readable at launcher-icon size; no tiny text, thin whisker detail, or busy background.
- Primary lockup: mascot + KSZ wordmark. App icon: mascot head only, centered and safe-zone aware.

### State language
- **Idle:** relaxed ears and neutral eyes; means app is ready, not that a tunnel is active.
- **Connecting:** focused eyes and a short, finite scanning cue; show the actual connection phase in text.
- **Verified active:** calm bright eyes and a small steady cyan node; only after the selected transport/path is confirmed.
- **Degraded:** one amber status accent; explain which subsystem is degraded.
- **Error:** red accent and clear error label; avoid frightening or aggressive facial expression.
- **Diagnostics:** focused neutral expression; progress must come from real diagnostic work, not a fake looping percentage.

The mascot is decorative context and never the only status indicator. Provide a static reduced-motion variant.

## 4. Main dashboard information architecture

Recommended order:

1. **Connection core:** current mode, truthful state, one primary Connect / Disconnect action.
2. **Subsystem strip:** AmneziaWG, DNS, MTProto, IPv4/IPv6, and current underlay (Wi-Fi/mobile). Each item exposes its own real state: active, inactive, unavailable, degraded, or unknown.
3. **Quick actions:** AmneziaWG, MTProto, Diagnostics. Preserve existing behavior and permissions; do not add placeholder actions.
4. **Network summary:** current network type, route verification status, and last measured latency with timestamp/source.
5. **Details entry points:** Network Intelligence, Analytics, Live Network Terminal, settings.

Do not show a single overall green shield if only one subsystem is active. Distinguish “app ready”, “tunnel connected”, “DNS path verified”, and “service reachable”.

## 5. Network Intelligence and route visualization

- Visualize only observed/verified links as solid lines.
- Use dashed lines for inferred topology and label them “not verified”.
- Use muted unavailable nodes for inactive or unsupported components.
- Every latency value must include a measurement source and freshness; missing values are “—”, never zero.
- Explain the route in user language first, with expandable technical details.
- A configured route is not proof of actual packet egress. Device packet-capture acceptance remains required before presenting a path as leak-free.

## 6. Motion and feedback

- Connect/reconnect: short state transition tied to real lifecycle callbacks.
- DNS failover: show provider change only after selector confirms the change; no fake progress.
- Diagnostics: event-driven progress or indeterminate activity; never invent a percentage.
- Default motion should be brief and low-amplitude. Respect Android animator duration scale and provide an in-app reduce-motion option.
- No perpetual pulsing, parallax, particle fields, or animated mascots while idle.

## 7. Accessibility, localization, and resilience

- Minimum 48dp touch targets; support screen readers and descriptive state announcements.
- Text and icons accompany all semantic colors.
- Support system font scaling and narrow screens without clipping.
- Russian is the initial UI language; strings must be resource-backed for future localization.
- Provide explicit loading, empty, offline, permission-required, degraded, and error states.
- Reduced-motion and battery-saving modes must preserve all information and actions.

## 8. Implementation sequence

1. Freeze this brand and UX specification.
2. Produce original mascot/icon assets and dashboard state mockups.
3. Map existing Android screens, state sources, click handlers, and navigation before changing UI.
4. Introduce semantic theme tokens and reusable components without changing networking behavior.
5. Redesign the dashboard and diagnostics incrementally, preserving handlers and permission flows.
6. Add Network Intelligence/Analytics only where real measurements and events exist.
7. Run UI, accessibility, lifecycle, and regression tests; validate on small and large devices and Android 9+.

## 9. Acceptance checklist

- [ ] Original mascot and launcher icon assets exist in repository and render at required densities.
- [ ] Dark and light semantic palettes pass contrast checks.
- [ ] Main dashboard states are sourced from real application state.
- [ ] Existing AmneziaWG, MTProto, and Diagnostics handlers remain functional.
- [ ] No visual state implies unverified route, DNS, tunnel, or service health.
- [ ] Reduced motion, font scaling, screen readers, and touch targets are verified.
- [ ] UI regression tests and real-device screenshots cover loading, offline, permission, connected, degraded, and error states.
- [ ] Rendering and animation cost are acceptable on Android 9+ devices.

## 10. Scope boundary

This document defines the visual language and UX behavior. It does not claim that any UI has been implemented, that route visualization is backed by live telemetry, or that device acceptance has passed. Concept art is not implementation evidence.

## 11. Existing implementation audit (2026-12-16)

The repository already contains generated Android UI work; this specification is not a claim that the UI starts from zero.

### Existing generator and contract tests

- `scripts/apply-cyber-cat-icon.py` generates a custom KSZ cat-head vector icon, legacy launcher resources, adaptive launcher resources, and manifest wiring. `scripts/test_cyber_cat_icon.py` validates those resources. This is an implemented vector launcher mark, but it is not the same asset as the cinematic concept artwork; do not overwrite it without visual review.
- `scripts/apply-premium-ui.py` replaces the generated upstream main layout with a KSZ-branded dashboard and injects a short presentation-only entrance motion. `scripts/test_premium_ui.py` checks XML parsing, ViewBinding references, four real click handlers, options-menu lifecycle, and motion wiring.
- The dashboard exposes the primary local protection action, AmneziaWG, Network Lab/Diagnostics, and author-support action. The agreed navigation keeps MTProto inside the AmneziaWG screen rather than adding a duplicate main-screen MTProto button.
- `scripts/apply-ksz-dpi-visuals.py` adds a branded DPI settings shell while deliberately retaining upstream AndroidX Preference row layouts. Its test guards the fragment host and prevents unsafe custom preference holders.
- `scripts/apply-ksz-motion-settings.py` adds full/light/off animation preference and respects Android system animator settings. Its contract test guards the setting and ensures no perpetual animation loop.
- `android-adapter/.../KszTypography.kt` applies shared typography to KSZ-owned AmneziaWG and diagnostics screens. This is a shared typography helper, not yet a complete shared semantic theme system.

### CI evidence

Workflow run `49657363832` on the active work branch passed the following UI-specific steps: Cyber Cat launcher generation and test, premium dashboard generation and contract test, DPI visual shell and test, motion settings and test, and agreed UI navigation test. Android source compilation also passed. APK assembly/signing/upload were skipped by design. This CI evidence is source/contract/compile evidence only; it is not a real-device visual or accessibility acceptance.

### Remaining design and implementation gaps

- A first shared semantic color resource set is now generated by `scripts/apply-ksz-theme-tokens.py` for the dashboard, DPI shell, and their drawable assets; `scripts/test_ksz_theme_tokens.py` guards the resources. Kotlin screens still contain hard-coded colors, light-theme counterparts are not yet wired, and the new CI run is pending.
- The cinematic Cyber Cat concept is exploratory artwork. The existing launcher icon is a separate vector design; final art direction and a reviewed export set are still open.
- The main dashboard does not yet expose truthful compact live indicators for AWG, DNS, MTProto, IP family, and physical underlay as a single subsystem strip.
- No verified live topology/Network Intelligence screen or historical Network Analytics dashboard is established by this UI work.
- Responsive layout, screen-reader semantics, minimum touch target audit, contrast measurements, font-scale stress tests, and Android 9+ device screenshots remain unverified.
- Existing Android screens use a mixture of XML and programmatic views. The next safe step is a component/theme inventory and semantic token extraction, not a broad rewrite.

### Accessibility hardening (2026-12-16)

- The main connection state is exposed as a polite accessibility live region so a changed connection label can be announced by assistive technology.
- Dashboard section labels for system state, live network status, and tools are marked as accessibility headings.
- The premium UI contract test now checks these semantics and enforces a minimum 48dp height plus a visible text label for every dashboard MaterialButton.
- This is source-level regression coverage only. TalkBack behavior, large font rendering, contrast, switch access, and real-device touch usability remain unverified and must stay open in the acceptance checklist.


### Cyber Cat state expressions (2026-12-16)

- The dashboard header now uses an original KSZ vector mascot rather than a lettermark.
- Five expression variants are generated: idle, connecting, protected, degraded, and error.
- The dashboard selects the expression from observed MTProto relay state, AmneziaWG tunnel state, and physical-network validation. The mascot is presentation-only and does not control or infer VPN health independently.
- FAILED / ROUTE_ERROR map to error; DEGRADED / RECOVERING and an unvalidated visible physical network map to degraded; STARTING maps to connecting; an active AWG tunnel or READY + running MTProto maps to protected; otherwise the mascot remains idle.
- Source-level tests require all five vector variants and verify the state-mapping signals and accessible content description.
- CI compilation and generated-resource validation are required before treating this implementation as verified. Expression design, animation polish, and real-device/TalkBack acceptance remain open.
