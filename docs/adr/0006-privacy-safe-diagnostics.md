# ADR-0006: Minimize and redact diagnostic data by default

- **Status:** Accepted
- **Date:** 2026-12-16
- **Owners:** KSZ maintainers
- **Related roadmap items:** 5 (layered diagnostics), 8 (configuration, data safety, and diagnostics), 25.7 (unified event timeline), 27 (ADR adoption), 29 (user-visible operation states)
- **Supersedes:** None
- **Superseded by:** None

## Context

KSZ diagnostics span the Android app, VPN/TUN packet path, AmneziaWG, DNS/DoH, physical-network handover, MTProto, and recovery. A useful timeline needs enough structured evidence to distinguish DNS, TCP, TLS, WSS, MTProto, tunnel, and lifecycle failures and correlate related operations. At the same time, raw diagnostic data can expose credentials, proxy configurations, DNS names, destination IPs, local network identifiers, and user activity.

The roadmap already requires bounded persistent logs, redacted TXT exports, secret-safe event records, and a shared event timeline. It also records that sensitive values must not be written to logs or diagnostic exports. Existing logging/export work is partial; the presence of a bounded journal or a redaction helper does not establish that every producer and every export path is safe.

## Decision

1. **Default to data minimization.** Persist only fields needed to explain component state transitions and failure stages. Prefer stable reason codes, component/stage identifiers, severity, operation/correlation IDs, build identity, monotonic elapsed time, and ephemeral network-generation numbers over raw user/network data.
2. **Never log secrets or raw payloads.** Prohibited fields include private keys, passwords, tokens, authorization headers, proxy credentials, full imported configurations, raw packets, DNS message contents, TLS key material, and complete URLs containing query strings or user information. Do not log full environment dumps or exception messages without sanitization.
3. **Treat destinations and network identifiers as sensitive.** Do not persist DNS QNAMEs, full destination IP/port tuples, URLs, SSIDs, BSSIDs, subscriber identifiers, public IP addresses, or stable device/network identifiers in ordinary logs or default exports. Use coarse protocol/family labels and reason codes. If a diagnostic requires a destination-specific test, keep the target transient in memory and omit it from the exported record.
4. **Redact at the event boundary and again at export.** Producers must construct typed, allow-listed event fields rather than arbitrary maps or concatenated strings. The journal/export layer must apply defense-in-depth redaction to known secret patterns and sensitive URL components. Redaction is not permission to log a secret first and hope a later export filter catches it.
5. **Use bounded, crash-safe retention.** Persistent event storage and diagnostic reports must have explicit size/record limits, rotation, atomic replacement where appropriate, and deterministic behavior on corruption or interrupted writes. Do not retain unbounded packet or per-destination histories.
6. **Keep diagnostics local and user-controlled.** Do not upload logs or diagnostic reports automatically. Export is an explicit user action; explain what the report contains and allow the user to inspect it before sharing. Clearing diagnostic history must not erase unrelated configurations or credentials.
7. **Preserve evidence quality without overstating certainty.** Distinguish observed facts, inferred hypotheses, unavailable measurements, and user-reported symptoms. Record the failed stage and stable reason code; never label a later TCP/TLS/WSS failure as DNS failure if DNS succeeded. A missing measurement must remain UNKNOWN rather than be fabricated.
8. **Correlate without long-term tracking.** Correlation IDs and network-generation values must be random or process/session scoped and must not become stable cross-session user identifiers. Use monotonic time for durations and wall-clock time only where needed for human-readable event ordering.
9. **Test both producer and export boundaries.** Add tests with representative secrets, URL credentials/query parameters, DNS names, IP addresses, malformed input, Unicode, and exception text. Verify that prohibited values are absent from persisted journal bytes, exported reports, copied text, and failure paths—not merely hidden in the UI.

## Alternatives considered

1. **Log raw diagnostic details and redact only when exporting** — Rejected. Raw values remain in persistent storage and can leak through copy, crash, debug, or alternate export paths.
2. **Disable all persistent diagnostics** — Rejected. It prevents useful recovery and regression analysis and is unnecessary if events are structured, minimized, bounded, and redacted.
3. **Persist full destinations but hash them in reports** — Rejected as the default. Stable hashes can still correlate user activity across reports and do not provide a clear operational need.
4. **Automatically upload reports for troubleshooting** — Rejected. Diagnostics can reveal sensitive network and usage metadata; sharing must remain explicit and user-controlled.

## Consequences

### Positive
- Diagnostic records retain actionable failure stages and reason codes while minimizing sensitive content.
- Redaction is enforced at both event construction and persistence/export boundaries.
- Reports can be shared deliberately without silently transmitting user activity.
- Privacy requirements become testable against actual stored and exported bytes.

### Trade-offs and limitations
- Some destination-specific failures will require a user to reproduce the issue with a deliberately scoped test rather than relying on retained destination history.
- Redaction rules must evolve as new protocols, configuration formats, and secret types are introduced.
- A privacy-safe schema does not prove that every existing log producer follows it; migration and audits remain necessary.
- This ADR does not certify the current journal or every diagnostic producer as fully redacted.

## Verification and evidence

- `ROADMAP.md` sections 5, 8, and 25.7 define layered diagnostics, bounded persistent logging, redacted export, and a unified event timeline; these items remain partially implemented or planned.
- `ROADMAP.md` section 8 records the current bounded journal and atomic diagnostic-report replacement, while explicitly requiring audit/migration of remaining sensitive settings and prohibiting secrets in logs/exports.
- `ROADMAP.md` section 25.7 requires correlation IDs, network generation, reason codes, redaction/minimization, and clear separation of observed facts from hypotheses.
- `scripts/test_adr_docs.py` validates ADR metadata, index consistency, required sections, and local Markdown links. It does not validate runtime logging privacy.
- Required acceptance: source audit of every log/event producer; automated canary tests against persisted journal and all export/copy paths; verification of crash and exception paths; manual review of representative reports. No automatic upload may be introduced without a separate explicit privacy/security decision.

## Change history

- 2026-12-16 — Accepted data-minimization, redaction, local-export, and diagnostic-evidence rules. No runtime logging code was changed by this record.
