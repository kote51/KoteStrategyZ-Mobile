# VPN Config Catalog and Generator

## Goal

Add a safe configuration workflow to KoteStrategyZ without treating arbitrary public
GitHub configuration files as trusted VPN services.

## User-facing areas

1. **Import** — Android document picker, share sheet, clipboard and QR import.
2. **Catalog** — refreshable source list with protocol, maintainer, repository URL,
   license, last checked revision/time, config count and health-check status.
3. **My profiles** — locally stored profiles, rename, duplicate, export and delete.
4. **Create** — guided profile builder for a server the user owns or is authorized to use.
5. **Diagnostics** — validate syntax and metadata, then run explicit connectivity tests.

## Public source model

A catalog source is a data feed, not an executable plugin. It may point to a pinned
GitHub repository path or a raw manifest URL. A manifest entry should contain only:
- stable source and profile identifiers;
- protocol (WireGuard or AmneziaWG, including supported version);
- display name and non-sensitive description;
- exact config URL or an explicitly supported subscription URL;
- upstream repository, maintainer and license;
- revision/commit or content hash where available;
- update timestamp and optional expiry/health metadata.

Never execute scripts, shell snippets, hooks, binaries, or repository Actions from a
config source. Fetch only declared text resources over HTTPS, enforce size/time limits,
and parse them with the existing strict parser. Treat README claims and endpoint
availability as unverified metadata until independently checked.

## Trust and privacy rules

- Public configs are untrusted credentials. They may be shared, revoked, abused,
  monitored by the operator, rate-limited, or already dead.
- Do not silently connect to a newly discovered profile. Show the source and ask for
  explicit user approval.
- Never label a public endpoint "anonymous", "private", "safe", or "verified" based
  only on a GitHub star count or successful handshake.
- Do not upload imported config text, private keys, preshared keys, client identifiers,
  or endpoint history to telemetry.
- Keep secrets encrypted with Android Keystore-backed encryption. Redact secrets from
  logs, crash reports, analytics, clipboard previews and diagnostics.
- Pin or record source revisions and content hashes. Show when a source changes and
  require re-validation before replacing a saved profile.
- Support source removal and cache clearing. Do not retain deleted secrets in catalog
  caches or logs.

## Update strategy

- Refresh catalog metadata on demand and optionally on a conservative periodic schedule.
- Use GitHub API/raw URLs with conditional requests (ETag/Last-Modified) where supported.
- Parse the manifest, validate schema/version, enforce HTTPS host allow-lists per source,
  size limits, redirect limits and timeouts.
- Compare revision/hash before offering an update. Keep the previous working profile
  until the user accepts the replacement; allow rollback.
- A GitHub repository is not automatically trusted. Prefer project-maintained sources
  with transparent history and licensing; allow user-added custom sources separately.

## Generator scope

### On-device profile builder

Generate a client profile for a server the user controls or is authorized to configure.
The user supplies server endpoint, server public key, client address, DNS, AllowedIPs
and optional keepalive. Generate a local client keypair and config; private material
never leaves the device. The UI must explain that the matching client public key still
has to be provisioned on the VPN server by its administrator.

### Server provisioning

A complete one-click generator requires a server-side provisioning step (for example,
an authenticated API on the user's own VPS). This is a separate optional feature:
- authenticated, least-privilege API;
- one-time enrollment token or mutually authenticated request;
- server-side peer creation and revocation;
- no public unauthenticated key-generation endpoint;
- audit events without private keys;
- rate limiting and explicit user confirmation.

### AmneziaWG

Do not generate arbitrary AWG parameters independently on the client and assume they
will work. Client and server obfuscation parameters must be compatible. Use the
supported upstream AmneziaWG tooling/server provisioning flow and validate the
protocol version before creating a profile. WARP-specific generators are a distinct
provider integration, not a generic free VPN server.

## Suggested milestones

1. **M1 — Catalog contracts:** source/manifest models, strict validation, safe update
   semantics, tests; no auto-connect.
2. **M2 — User-added GitHub sources:** fetch a manifest and config, verify revision/hash,
   parse with the existing parser, show provenance and warnings.
3. **M3 — Profile builder:** generate client-side keys and a WireGuard client config for
   user-owned server details; export/import and test vectors.
4. **M4 — Provisioning adapter:** optional authenticated integration for the user's VPS.
5. **M5 — AmneziaWG generator integration:** supported upstream engine and compatible
   server-side parameter provisioning.
6. **M6 — Health and failover:** test endpoints without exposing credentials; never
   auto-switch to an untrusted source.

## Explicit non-goals

- No harvesting or republishing private/subscription VPN credentials.
- No promise that public GitHub configs are safe, private, anonymous, stable or legal
  to use.
- No generation of working access to a third-party VPN server without authorization
  and server-side provisioning.
- No automatic execution of downloaded scripts or config hooks.


## KSZ manager integration status

The AmneziaWG screen now exposes one **KSZ · Менеджер конфигураций** entry point.
It opens the existing, already implemented workflows:
- import an AmneziaWG configuration;
- manage encrypted saved profiles;
- manage whitelist sources;
- create a profile for a user-owned AWG server.

This is a navigation consolidation only. It deliberately reuses the existing click
handlers and does not change parsing, encrypted storage, VPN permission, connection,
routing, whitelist activation, or tunnel lifecycle behavior.

The VPN catalog repository and manifest contracts remain core-layer capabilities; a
catalog browser and user-added source management UI are not yet wired into this screen.
They must be integrated as a separate milestone with explicit source provenance,
content-hash verification, preview/diff and user approval before saving. Public catalog
entries must never auto-connect.

The manager's next implementation milestones are:
1. wire the validated VPN catalog into a read-only source browser;
2. add user-managed HTTPS sources and a preview of profile metadata before download;
3. connect the download path to encrypted profile storage only after explicit approval;
4. expose whitelist snapshot preview, diff and rollback without silently changing routes.
