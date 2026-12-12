# Unified roadmap 0–12 integration (R8 disabled)

Branch: `integration/roadmap-0-12-r8-off`  
Base: `main` at `f884f2628f3ac9b5ebdbc5722e85f01d7493c05a`  
Status: integration and validation in progress. This branch is not merged into `main`.

## Included work

- Sections 0–8: inherited from `main`, including the merged section-8 data-safety/event-log work.
- Sections 9–12: merged from the isolated `feature/roadmap-9-12` workstream; includes the deterministic service-routing policy foundation and tests. This is policy-only: it does not claim live TUN route publication or device-verified split routing.
- Build/ABI optimization scaffolding: carried from the R8 control experiment so the unified branch can build universal and per-ABI APKs in one Gradle invocation.

## R8 policy — explicitly OFF

- `KSZ_ENABLE_R8=false` is set in the Android workflow.
- The build preparation script now defaults `KSZ_ENABLE_R8` to `false` when the variable is absent.
- The optimization guard defaults to the disabled control mode.
- Minification and resource shrinking must remain false in this integration until the user explicitly authorizes an R8-on experiment.
- The R8-on optimization PR remains separate and is not merged into this integration branch.

## Integration boundaries

- Preserve the existing AmneziaWG VPN/TUN ownership and known-good MTProto relay path.
- Do not activate new split routing or claim DNS leak prevention without packet-level and device evidence.
- Treat build success, unit tests, APK installation and end-to-end service connectivity as separate acceptance gates.
- Do not publish or send APKs unless explicitly requested.
- Do not merge this integration PR into `main` without explicit approval.

## Validation sequence

1. Run portable core tests, native classifier tests and existing regression scripts.
2. Verify generated Gradle configuration has both `isMinifyEnabled = false` and `isShrinkResources = false` with default environment.
3. Build universal and ABI-specific debug APKs with R8 disabled.
4. Verify APK contents, ABI split correctness, hashes and installability.
5. Perform controlled device tests for AWG, MTProto, ByeDPI, DNS and service routing; keep the known-good release as the comparison baseline.
6. Only after the R8-off integration passes, consider a separately authorized R8-on comparison.

This document tracks integration status; it does not mark all roadmap 0–12 features complete. Existing roadmap acceptance criteria still apply.
