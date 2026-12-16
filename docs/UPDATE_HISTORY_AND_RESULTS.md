# KSZ Version History and Update Results

## Purpose

Provide a trustworthy, user-readable history of KSZ releases and a persistent record of update attempts and their verified outcomes. The app now has a read-only, user-triggered GitHub Releases listing filtered by the persisted Stable/Preview channel, alongside the local update-attempt timeline. APK download, verification, and installer handoff are not implemented.

## Sources of truth

- **Installed version:** Android package metadata for `com.kotestrategyz.mobile` (version name and version code). Do not infer the installed version from a release tag or cached UI state.
- **Release history:** published GitHub Releases for the KSZ repository. Each entry is identified by its immutable tag and source commit.
- **Update attempt history:** a bounded local journal stored in app-private storage. It is not uploaded and is not mixed with the general network event log.
- **Release evidence:** release asset name, SHA-256, APK signing-certificate fingerprint, source commit, workflow run, and release publication date where available.

The current release workflow publishes APKs, SHA-256 checksums, corresponding source, and generated release notes. The read-only client uses the public GitHub Releases API with bounded response size and timeouts, rejects redirects, filters by GitHub's prerelease flag, and displays only validated GitHub release-page links. Existing legacy releases do not consistently publish versionCode, source commit, workflow run, or signing-certificate fingerprint as structured metadata; these values remain unknown until the release pipeline publishes them.

## User experience

Add **Settings → About → Version history / Updates** with:

1. Current installed KSZ version and version code.
2. Selected update channel (stable / preview) and the last check time.
3. A read-only release-history list, newest first. The current first stage shows release title/tag, publication date, notes, APK asset names, and GitHub-published SHA-256 digests. Missing versionCode, source commit, or signing-certificate metadata must remain explicitly unknown; it must not be inferred from tag text.
4. A release detail view with full release notes, source commit, workflow run, APK ABI/variant, SHA-256, and signing-certificate identity when published.
5. A separate **Update attempts** timeline showing the result of each check, download, verification, installer handoff, and post-install confirmation. Show plain-language failure reasons and the next safe action.

Release history and update attempts must be visually distinct: a published release is not proof that this device downloaded or installed it.

## Update result state model

Use explicit, persisted outcomes rather than a single ambiguous “updated” flag:

- `CHECK_STARTED`, `UP_TO_DATE`, `UPDATE_AVAILABLE`
- `RELEASE_LOOKUP_FAILED`, `ASSET_NOT_FOUND`, `DOWNLOAD_FAILED`
- `CHECKSUM_MISMATCH`, `SIGNATURE_INVALID`, `INCOMPATIBLE_PACKAGE`
- `INSTALLER_LAUNCHED`, `USER_CANCELLED`, `INSTALL_PENDING`
- `INSTALL_FAILED`, `INSTALLED_VERIFIED`, `OUTCOME_UNKNOWN`

An update is **not** successful merely because the download completed or Android's package installer was opened. Mark `INSTALLED_VERIFIED` only after a later package inspection confirms the expected package identity and version code. If the process is interrupted or confirmation is unavailable, retain `INSTALL_PENDING` or `OUTCOME_UNKNOWN`; do not manufacture success.

## Local update-attempt record

Each record should contain only the minimum needed to explain the operation:

- UTC wall-clock timestamp and monotonic elapsed duration where available.
- Previous installed version name/code and target version name/code.
- Release tag, channel, source commit, workflow run ID, and selected asset name.
- Download byte count and expected/observed SHA-256.
- APK signing-certificate fingerprint and verification result.
- Final state, stable reason code, and a short user-readable explanation.
- Whether the Android installer was launched and whether the target version was later observed.

Never store signing keys, passwords, proxy secrets, full private configuration, authorization headers, or signed download URLs. Do not log raw response bodies that may contain credentials or transient tokens.

Keep the journal app-private, bounded, crash-safe, and rotated (initial target: last 100 attempts). Provide clear-history and export-redacted-history controls. Export must not include transient download URLs or private identifiers.

## Security and Android constraints

- Require HTTPS for release metadata and artifact retrieval. The current release-history lookup is HTTPS-only, bounded to 2 MiB / 50 displayed releases, uses finite connect/read timeouts, rejects redirects, and does not download artifacts.
- Verify the downloaded APK SHA-256 against trusted release metadata and verify the APK signature against the expected KSZ signing-certificate identity. A checksum alone is not an authenticity guarantee.
- Reject package-name mismatches, invalid signatures, unsupported ABI/device combinations, and version metadata inconsistencies before opening the installer.
- Require the same trusted signing identity for normal in-place updates. Do not attempt silent installation or bypass Android's user confirmation.
- Treat downgrade/rollback as a separate recovery workflow. Android package-manager rules and signing identity constrain what can be installed; never promise that KSZ can silently downgrade an installed package.
- Keep stable and preview channels explicit. A preview must not silently replace a stable installation unless the user selects that channel.
- Do not use analytics or send update-attempt history to a server. Release lookup is read-only and user-triggered or explicitly scheduled with a conservative cadence.

## Version metadata and release pipeline

- Establish one canonical version source for version name and version code; fail CI if Gradle/package metadata, release tag, and workflow inputs disagree.
- Publish release notes, source commit, workflow run reference, APK variant/ABI, SHA-256, and signing-certificate fingerprint as structured release evidence.
- Keep the existing opt-in APK build behavior for ordinary CI; a successful source/test workflow must not be presented as a published or installable release.
- Ensure release history gracefully handles missing, malformed, or temporarily unavailable release metadata and retains the last successfully loaded display cache without treating it as the latest truth. The current stage reports safe reason codes but does not yet persist a successful remote-list cache. The signed release workflow now generates a `release-metadata.json` asset containing package/version identity, APK and source-archive SHA-256 digests, source commit, workflow run ID/attempt, and signing-certificate SHA-256. It validates that the release tag's semantic version matches the APK version metadata before publishing.

## Acceptance criteria

1. Installed version always matches Android package metadata, including after process recreation and update.
2. Release list is sorted and deduplicated by immutable tag; stable and preview channels are filtered correctly.
3. Release notes and artifact evidence correspond to the same source commit and workflow run as the published APK.
4. Update attempt state transitions are deterministic and survive process death at every stage.
5. A successful download with a bad checksum or invalid signing identity is rejected before installer handoff.
6. Installer cancellation, pending installation, failed installation, process interruption, and verified success are reported distinctly.
7. Update history is bounded, app-private, exportable with redaction, and clearable by the user.
8. No update history or telemetry is transmitted from the device.
9. Tests cover core history selection, state transitions, retention, redaction, and static contracts for bounded GitHub API parsing/channel filtering; parser runtime fixtures, version metadata mapping, and interrupted remote lookup tests remain required.
10. Android integration tests cover package metadata inspection and installer handoff; real-device tests cover install, cancel, update, and post-install verification on Android 9+.
11. Release CI verifies version consistency, signing identity, checksum generation, artifact presence, and source/workflow traceability.
12. UI never claims an update succeeded without observing the expected installed version.

## Implementation boundary

This feature is separate from the existing whitelist/catalog update coordinator. That coordinator's preview/apply/rollback statuses concern routing-rule updates, not APK installation or app-version history. Reuse its explicit-result design principle, but do not conflate the two update domains.
