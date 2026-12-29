# Architecture Decision Records (ADR)

This directory stores durable records of significant KSZ architectural decisions.

## When to write an ADR

Create an ADR when a change affects process ownership, lifecycle, threading, packet/data flow; VPN/TUN topology, routing, DNS, GeoIP/GeoSite, or network security; interfaces, persistence, migrations, compatibility; privacy, logging, secrets, failure/recovery; or a choice that is costly to reverse.

Routine refactors, local bug fixes, and implementation details that do not change an architectural boundary do not need an ADR.

## Workflow

1. Audit current source, tests, and architecture documents.
2. Write a numbered ADR (NNNN-short-title.md) before or alongside the architectural change.
3. Set status to Proposed, Accepted, Rejected, Superseded, or Deprecated.
4. Record alternatives and trade-offs; distinguish verified facts from assumptions and open validation.
5. Link relevant source files, tests, commits, and roadmap items.
6. Update the ADR when evidence changes. Do not silently rewrite history: create a superseding ADR for a materially changed decision.
7. Keep roadmap completion separate from documentation completion. An accepted ADR does not prove implementation or device-level correctness.
8. Re-review affected ADRs whenever implementation, tests, or acceptance evidence changes. Update [IMPLEMENTATION_REVIEW.md](IMPLEMENTATION_REVIEW.md) with the reviewed source commit, code/test evidence, status, and remaining gaps.
9. If implementation materially changes or contradicts an accepted decision, add a superseding ADR and preserve the original record; do not silently rewrite history.

## Status meanings

- **Proposed** — under review; not yet governing implementation.
- **Accepted** — selected and currently governs implementation.
- **Rejected** — considered and explicitly not selected.
- **Superseded** — replaced by a later ADR; retain and link the replacement.
- **Deprecated** — no longer recommended, retained for historical context.

## Numbering and template

Use the next available four-digit number. Copy 0000-template.md, replace every placeholder, and add the new ADR to this index.

## Index

- [ADR-0001: Keep a single Android VPN/TUN owner](0001-single-android-vpn-tun-owner.md) — Accepted.
- [ADR-0002: Separate destination classification from route enforcement](0002-separate-classification-from-route-enforcement.md) — Accepted.
- [ADR-0003: Keep DNS and DoH inside the selected route class](0003-route-consistent-dns-and-doh.md) — Accepted.
- [ADR-0004: Treat physical network handover as a new network generation](0004-network-generation-and-handover.md) — Accepted.
- [ADR-0005: Use bounded, generation-aware recovery for network services](0005-bounded-recovery-and-lifecycle.md) — Accepted.
- [ADR-0006: Minimize and redact diagnostic data by default](0006-privacy-safe-diagnostics.md) — Accepted.
- [ADR-0007: Adopt romanvht/ByeByeDPI as the DPI engine upstream](0007-byebyedpi-upstream-migration.md) — Accepted.
- [ADR-0008: Start the local MTProto relay independently of AmneziaWG](0008-local-mtproto-without-awg.md) — Accepted.
- [ADR-0009: Keep the AWG DNS resolver pool minimal](0009-minimal-awg-dns-resolver-pool.md) — Accepted.
- [ADR-0010: Treat external AWG profiles, split-routing lists, and WARP transports as untrusted inputs](0010-untrusted-awg-profiles-route-catalogs-and-warp.md) — Proposed.
- [ADR-0011: Make MTProto transport selection adaptive, endpoint-aware, and sequential](0011-adaptive-mtproto-transport-selection.md) — Accepted.
- [ADR-0012: Evaluate Prizrak-Core as the single VPN/TUN packet engine](0012-prizrak-core-single-tun-bridge.md) — Accepted.
- [ADR-0013: Import Amnezia vpn:// gateway subscriptions into AWG](0013-amnezia-vpn-uri-awg-import.md) — Proposed.

## Enforced change policy

For each commit that changes architecture-sensitive source (TUN/VPN/AWG, routing, DNS/DoH, GeoIP/GeoSite, network handover, MTProto/proxy, packet flow, lifecycle/recovery, security, or diagnostics), include one of these commit-message lines:

- `ADR: ADR-NNNN` — the referenced record must exist in `docs/adr/`.
- `ADR-EXEMPTION: <specific reason>` — use only when the change is demonstrably non-architectural; provide at least 20 characters explaining why.

Routine UI and unrelated changes do not require an ADR. The `KSZ ADR change policy` GitHub Actions workflow inspects each commit in the push or pull-request range and rejects missing or unknown references. ADR document/index/link integrity continues to be checked by `scripts/test_adr_docs.py` in the core and Android workflows.


## Implementation review

[IMPLEMENTATION_REVIEW.md](IMPLEMENTATION_REVIEW.md) tracks the current source-and-test review snapshot for every ADR. `scripts/test_adr_implementation_review.py` verifies that each record has a full reviewed commit SHA, local code and test evidence links, and explicit remaining gaps. CI runs this validator and its unit tests. `PARTIAL` is the default until all ADR acceptance criteria—including required device/network evidence—are satisfied; CI checks evidence structure, not the truth of architectural claims. A separate `KSZ ADR change policy` check also compares changed source/test paths with the evidence links in this register: if linked evidence changes, the affected ADR row and register must be refreshed, and its reviewed SHA must identify a commit in the same push/PR range. Make the implementation/test commit first, then a follow-up register commit referencing that implementation commit. The policy tests are in `scripts/test_adr_implementation_review_policy_tests.py`.
