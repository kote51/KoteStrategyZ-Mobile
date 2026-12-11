# Roadmap 21 — Privacy Center

Status: implementation workstream opened. This document is a scope and acceptance contract; it does not claim that the Privacy Center UI is implemented.

## Existing foundations to reuse
- `KszEventLog`: bounded event journal, allow-listed metadata, redaction, latest-report snapshot.
- `PrivacyAssessmentPolicy`: explanatory model of the actually active transport; not an anonymity score.
- Existing diagnostic/export paths must be audited before adding a second history store.

## Implementation scope
1. Add a Privacy Center screen reachable from existing navigation without changing VPN/TUN ownership.
2. Explain local processing, stored data, diagnostic contents, and what is never collected.
3. Keep analytics/network-learning data local by default; no hidden telemetry or background upload.
4. Provide inspect, clear, and export controls for eligible diagnostic/history data, with confirmation for destructive clear.
5. Apply one redaction boundary to every shareable report; never export keys, tokens, private config, raw DNS payloads, message contents, or unnecessary identifiers.
6. Define bounded retention/rotation and show the actual retention behavior to the user.
7. Any future data sharing must be separately scoped, granular, disabled by default, and opt-in.

## Acceptance gates
- Unit tests cover redaction bypasses, URL query secrets, bearer tokens, local identifiers, and bounded export size.
- UI tests cover navigation, empty state, confirmation, clear, export, and failure states.
- Exported sample reports contain no test secrets or private configuration.
- No network telemetry endpoint or upload path is introduced.
- Screen language distinguishes encryption, privacy, and anonymity; never promises anonymity.
- Existing event log and diagnostic behavior remain backward-compatible.

## Out of scope
- No new telemetry service.
- No claims that VPN providers or destination services cannot observe traffic.
- No deletion of unrelated app settings, VPN profiles, or credentials when clearing diagnostics.
