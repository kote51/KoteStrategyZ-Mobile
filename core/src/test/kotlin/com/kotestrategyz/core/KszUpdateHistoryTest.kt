package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KszUpdateHistoryTest {
    private fun release(
        tag: String,
        code: Long,
        channel: ReleaseChannel = ReleaseChannel.STABLE,
        published: Long? = code,
    ) = KszRelease(
        tag = tag,
        versionName = "1.$code",
        versionCode = code,
        channel = channel,
        publishedAtEpochMs = published,
        sourceCommit = "commit-$code",
        workflowRunId = code,
        assetNames = listOf("ksz.apk"),
        sha256ByAsset = mapOf("ksz.apk" to "a".repeat(64)),
        signingCertificateSha256 = "b".repeat(64),
        releaseNotes = "Release $code",
    )

    private fun attempt(state: UpdateAttemptState = UpdateAttemptState.CHECK_STARTED) =
        UpdateAttemptRecord(
            id = "attempt-1",
            startedAtEpochMs = 10,
            updatedAtEpochMs = 10,
            previousVersionName = "1.0",
            previousVersionCode = 1,
            targetVersionName = "1.2",
            targetVersionCode = 2,
            releaseTag = "v1.2",
            channel = ReleaseChannel.STABLE,
            sourceCommit = "abc123",
            workflowRunId = 42,
            assetName = "ksz.apk",
            downloadedBytes = 0,
            expectedSha256 = null,
            observedSha256 = null,
            signingCertificateSha256 = null,
            state = state,
            reasonCode = null,
        )

    @Test fun historyFiltersChannelDeduplicatesTagsAndSortsNewestFirst() {
        val selected = KszReleaseHistory.select(
            listOf(release("v1", 1), release("v2", 2), release("v2", 99), release("p3", 3, ReleaseChannel.PREVIEW)),
            ReleaseChannel.STABLE,
        )
        assertEquals(listOf("v2", "v1"), selected.map { it.tag })
    }

    @Test fun releaseComparisonUsesVersionCodeNotLexicalVersionName() {
        assertTrue(release("v1.10", 110).isNewerThan(InstalledAppVersion("com.kotestrategyz.mobile", "1.9", 109)))
        assertFalse(release("v1.8", 108).isNewerThan(InstalledAppVersion("com.kotestrategyz.mobile", "1.9", 109)))
    }

    @Test fun updateAttemptTransitionsAreExplicitAndRejectSkippedStages() {
        assertTrue(UpdateAttemptPolicy.canTransition(UpdateAttemptState.CHECK_STARTED, UpdateAttemptState.UPDATE_AVAILABLE))
        assertFalse(UpdateAttemptPolicy.canTransition(UpdateAttemptState.CHECK_STARTED, UpdateAttemptState.INSTALLED_VERIFIED))
        assertFailsWith<IllegalArgumentException> {
            UpdateAttemptPolicy.transition(attempt(), UpdateAttemptState.INSTALLED_VERIFIED, 20)
        }
    }

    @Test fun installerHandoffIsNotInstallationSuccess() {
        val available = UpdateAttemptPolicy.transition(
            attempt(UpdateAttemptState.UPDATE_AVAILABLE), UpdateAttemptState.INSTALLER_LAUNCHED, 20,
        )
        assertEquals(UpdateAttemptState.INSTALLER_LAUNCHED, available.state)
        assertTrue(UpdateAttemptPolicy.canTransition(available.state, UpdateAttemptState.INSTALL_PENDING))
        assertTrue(UpdateAttemptPolicy.canTransition(available.state, UpdateAttemptState.USER_CANCELLED))
    }

    @Test fun installConfirmationRequiresExactPackageAndVersion() {
        val pending = attempt(UpdateAttemptState.INSTALL_PENDING)
        assertFailsWith<IllegalArgumentException> {
            UpdateAttemptPolicy.confirmInstalled(pending, "other.package", "com.kotestrategyz.mobile", 2, 20)
        }
        assertFailsWith<IllegalArgumentException> {
            UpdateAttemptPolicy.confirmInstalled(pending, "com.kotestrategyz.mobile", "com.kotestrategyz.mobile", 3, 20)
        }
        val verified = UpdateAttemptPolicy.confirmInstalled(
            pending, "com.kotestrategyz.mobile", "com.kotestrategyz.mobile", 2, 20,
        )
        assertEquals(UpdateAttemptState.INSTALLED_VERIFIED, verified.state)
    }

    @Test fun journalIsBoundedDeduplicatedAndClearable() {
        val records = (1L..105L).map { attempt().copy(id = "a$it", startedAtEpochMs = it, updatedAtEpochMs = it) }
        val bounded = UpdateAttemptJournal.append(records, attempt().copy(id = "a105", startedAtEpochMs = 106, updatedAtEpochMs = 106))
        assertEquals(100, bounded.size)
        assertEquals(106, bounded.first().updatedAtEpochMs)
        assertEquals(1, bounded.count { it.id == "a105" })
        assertTrue(UpdateAttemptJournal.clear().isEmpty())
    }

    @Test fun recordRejectsUnsafeReasonAndMalformedDigest() {
        assertFailsWith<IllegalArgumentException> {
            attempt().copy(reasonCode = "https://private.example/token")
        }
        assertFailsWith<IllegalArgumentException> {
            attempt().copy(expectedSha256 = "not-a-digest")
        }
    }
}
