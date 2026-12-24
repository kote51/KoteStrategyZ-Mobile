package com.kotestrategyz.core

/** Release channel is explicit; preview releases never silently replace stable installs. */
enum class ReleaseChannel { STABLE, PREVIEW }

data class InstalledAppVersion(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
) {
    init {
        require(packageName.isNotBlank())
        require(versionName.isNotBlank())
        require(versionCode >= 0)
    }
}

data class KszRelease(
    val tag: String,
    val versionName: String,
    val versionCode: Long,
    val channel: ReleaseChannel,
    val publishedAtEpochMs: Long?,
    val sourceCommit: String,
    val workflowRunId: Long?,
    val assetNames: List<String>,
    val sha256ByAsset: Map<String, String>,
    val signingCertificateSha256: String?,
    val releaseNotes: String,
) {
    init {
        require(tag.isNotBlank() && versionName.isNotBlank() && sourceCommit.isNotBlank())
        require(versionCode >= 0)
        require(workflowRunId == null || workflowRunId > 0)
        require(sha256ByAsset.values.all { it.matches(Regex("(?i)[a-f0-9]{64}")) })
    }

    fun isNewerThan(installed: InstalledAppVersion): Boolean = versionCode > installed.versionCode
}

object KszReleaseHistory {
    /** Deduplicate immutable tags, retain the newest published releases first, and filter channel. */
    fun select(
        releases: Iterable<KszRelease>,
        channel: ReleaseChannel,
        limit: Int = DEFAULT_LIMIT,
    ): List<KszRelease> {
        require(limit >= 0)
        return releases.asSequence()
            .filter { it.channel == channel }
            .distinctBy { it.tag }
            .sortedWith(
                compareByDescending<KszRelease> { it.publishedAtEpochMs ?: Long.MIN_VALUE }
                    .thenByDescending { it.versionCode }
                    .thenBy { it.tag },
            )
            .take(limit)
            .toList()
    }

    const val DEFAULT_LIMIT = 50
}

enum class UpdateAttemptState {
    CHECK_STARTED,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    RELEASE_LOOKUP_FAILED,
    ASSET_NOT_FOUND,
    DOWNLOAD_FAILED,
    CHECKSUM_MISMATCH,
    SIGNATURE_INVALID,
    INCOMPATIBLE_PACKAGE,
    INSTALLER_LAUNCHED,
    USER_CANCELLED,
    INSTALL_PENDING,
    INSTALL_FAILED,
    INSTALLED_VERIFIED,
    OUTCOME_UNKNOWN,
}

data class UpdateAttemptRecord(
    val id: String,
    val startedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val previousVersionName: String?,
    val previousVersionCode: Long?,
    val targetVersionName: String?,
    val targetVersionCode: Long?,
    val releaseTag: String?,
    val channel: ReleaseChannel,
    val sourceCommit: String?,
    val workflowRunId: Long?,
    val assetName: String?,
    val downloadedBytes: Long,
    val expectedSha256: String?,
    val observedSha256: String?,
    val signingCertificateSha256: String?,
    val state: UpdateAttemptState,
    val reasonCode: String?,
) {
    init {
        require(id.isNotBlank())
        require(startedAtEpochMs >= 0 && updatedAtEpochMs >= startedAtEpochMs)
        require(previousVersionCode == null || previousVersionCode >= 0)
        require(targetVersionCode == null || targetVersionCode >= 0)
        require(workflowRunId == null || workflowRunId > 0)
        require(downloadedBytes >= 0)
        require(expectedSha256 == null || expectedSha256.matches(Regex("(?i)[a-f0-9]{64}")))
        require(observedSha256 == null || observedSha256.matches(Regex("(?i)[a-f0-9]{64}")))
        require(signingCertificateSha256 == null ||
            signingCertificateSha256.matches(Regex("(?i)[a-f0-9]{64}")))
        require(reasonCode == null || reasonCode.matches(Regex("[A-Z0-9_]{1,64}")))
        // Never allow URLs, credentials, or raw exception text in the persisted reason field.
    }
}

/** Pure state transition policy. Persistence and Android installer calls belong to the adapter. */
object UpdateAttemptPolicy {
    private val transitions = mapOf(
        UpdateAttemptState.CHECK_STARTED to setOf(
            UpdateAttemptState.UP_TO_DATE,
            UpdateAttemptState.UPDATE_AVAILABLE,
            UpdateAttemptState.RELEASE_LOOKUP_FAILED,
            UpdateAttemptState.OUTCOME_UNKNOWN,
        ),
        UpdateAttemptState.UPDATE_AVAILABLE to setOf(
            UpdateAttemptState.ASSET_NOT_FOUND,
            UpdateAttemptState.DOWNLOAD_FAILED,
            UpdateAttemptState.CHECKSUM_MISMATCH,
            UpdateAttemptState.SIGNATURE_INVALID,
            UpdateAttemptState.INCOMPATIBLE_PACKAGE,
            UpdateAttemptState.INSTALLER_LAUNCHED,
            UpdateAttemptState.OUTCOME_UNKNOWN,
        ),
        UpdateAttemptState.INSTALLER_LAUNCHED to setOf(
            UpdateAttemptState.USER_CANCELLED,
            UpdateAttemptState.INSTALL_PENDING,
            UpdateAttemptState.INSTALL_FAILED,
            UpdateAttemptState.INSTALLED_VERIFIED,
            UpdateAttemptState.OUTCOME_UNKNOWN,
        ),
        UpdateAttemptState.INSTALL_PENDING to setOf(
            UpdateAttemptState.INSTALL_FAILED,
            UpdateAttemptState.INSTALLED_VERIFIED,
            UpdateAttemptState.OUTCOME_UNKNOWN,
        ),
        UpdateAttemptState.OUTCOME_UNKNOWN to setOf(
            UpdateAttemptState.INSTALL_PENDING,
            UpdateAttemptState.INSTALL_FAILED,
            UpdateAttemptState.INSTALLED_VERIFIED,
        ),
    )

    fun canTransition(from: UpdateAttemptState, to: UpdateAttemptState): Boolean =
        to in transitions[from].orEmpty()

    fun transition(
        record: UpdateAttemptRecord,
        next: UpdateAttemptState,
        nowEpochMs: Long,
        reasonCode: String? = null,
    ): UpdateAttemptRecord {
        require(nowEpochMs >= record.updatedAtEpochMs)
        require(canTransition(record.state, next)) { "Illegal update state transition: ${record.state} -> $next" }
        require(reasonCode == null || reasonCode.matches(Regex("[A-Z0-9_]{1,64}")))
        return record.copy(state = next, updatedAtEpochMs = nowEpochMs, reasonCode = reasonCode)
    }

    /** Android package inspection is the only evidence that may confirm installation. */
    fun confirmInstalled(
        record: UpdateAttemptRecord,
        observedPackageName: String,
        expectedPackageName: String,
        observedVersionCode: Long,
        nowEpochMs: Long,
    ): UpdateAttemptRecord {
        require(observedPackageName == expectedPackageName) { "Installed package identity mismatch." }
        val expected = requireNotNull(record.targetVersionCode) { "Target version is missing." }
        require(observedVersionCode == expected) { "Installed version does not match the target." }
        return transition(record, UpdateAttemptState.INSTALLED_VERIFIED, nowEpochMs)
    }
}

/** Immutable bounded journal helper; an Android adapter can persist its returned snapshot atomically. */
object UpdateAttemptJournal {
    const val DEFAULT_CAPACITY = 100

    fun append(
        current: List<UpdateAttemptRecord>,
        record: UpdateAttemptRecord,
        capacity: Int = DEFAULT_CAPACITY,
    ): List<UpdateAttemptRecord> {
        require(capacity >= 1)
        return (current.filterNot { it.id == record.id } + record)
            .sortedByDescending { it.updatedAtEpochMs }
            .take(capacity)
    }

    fun clear(): List<UpdateAttemptRecord> = emptyList()
}
