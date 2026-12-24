package com.kotestrategyz.core

data class WhitelistUpdatePreview(
    val candidate: WhitelistSnapshot,
    val expectedPreviousRevision: String?,
    val expectedPreviousSha256: String?,
    val addedRules: Int,
    val removedRules: Int,
    val requiresUserApproval: Boolean = true,
)

enum class WhitelistApplyStatus {
    APPROVAL_REQUIRED,
    PROBE_REQUIRED,
    INVALID_CANDIDATE,
    PURPOSE_NOT_ROUTABLE,
    PREVIEW_STALE,
    NO_CHANGES,
    ROUTE_APPLY_FAILED,
    APPLIED,
    ENGINE_INSTALL_FAILED_ROLLED_BACK,
    ROLLBACK_FAILED,
}

data class WhitelistApplyResult(
    val status: WhitelistApplyStatus,
    val addedRules: Int = 0,
    val removedRules: Int = 0,
)

/** Platform adapter applies only the approved rules to the existing VPN route owner. */
interface WhitelistRouteApplier {
    fun apply(sourceId: String, rules: List<WhitelistRule>): Boolean
    fun restore(sourceId: String, previousRules: List<WhitelistRule>): Boolean
}

/**
 * Two-phase apply gate. The caller must display the preview, obtain explicit user
 * approval, and complete a route health probe before commit can touch the route owner.
 */
class WhitelistUpdateCoordinator(
    private val engine: WhitelistEngine,
    private val routeApplier: WhitelistRouteApplier,
) {
    fun preview(candidate: WhitelistSnapshot): WhitelistUpdatePreview {
        require(engine.isValidSnapshot(candidate)) { "Whitelist candidate is invalid." }
        val previous = engine.snapshot(candidate.sourceId)
        val oldKeys = HashSet<Pair<WhitelistRuleType, String>>(previous?.rules?.size ?: 0)
        previous?.rules?.forEach { oldKeys.add(it.type to it.value) }
        val newKeys = HashSet<Pair<WhitelistRuleType, String>>(candidate.rules.size)
        var addedRules = 0
        candidate.rules.forEach { rule ->
            val key = rule.type to rule.value
            newKeys.add(key)
            if (key !in oldKeys) addedRules++
        }
        var removedRules = 0
        oldKeys.forEach { key -> if (key !in newKeys) removedRules++ }
        return WhitelistUpdatePreview(
            candidate = candidate.copy(rules = candidate.rules.toList()),
            expectedPreviousRevision = previous?.revision,
            expectedPreviousSha256 = previous?.contentSha256,
            addedRules = addedRules,
            removedRules = removedRules,
        )
    }

    @Synchronized
    fun commit(
        preview: WhitelistUpdatePreview,
        userApproved: Boolean,
        probePassed: Boolean,
    ): WhitelistApplyResult {
        if (!userApproved) return WhitelistApplyResult(WhitelistApplyStatus.APPROVAL_REQUIRED)
        if (!probePassed) return WhitelistApplyResult(WhitelistApplyStatus.PROBE_REQUIRED)

        val candidate = preview.candidate
        if (!engine.isValidSnapshot(candidate)) return WhitelistApplyResult(WhitelistApplyStatus.INVALID_CANDIDATE)
        if (candidate.purpose != WhitelistPurpose.DIRECT_BYPASS) {
            return WhitelistApplyResult(WhitelistApplyStatus.PURPOSE_NOT_ROUTABLE)
        }
        val previous = engine.snapshot(candidate.sourceId)
        if (previous?.revision != preview.expectedPreviousRevision ||
            previous?.contentSha256 != preview.expectedPreviousSha256
        ) {
            return WhitelistApplyResult(WhitelistApplyStatus.PREVIEW_STALE)
        }

        if (previous != null && (previous.sourceTier != candidate.sourceTier || previous.purpose != candidate.purpose)) {
            return WhitelistApplyResult(WhitelistApplyStatus.PREVIEW_STALE)
        }
        if (previous != null && previous.revision == candidate.revision &&
            previous.contentSha256 == candidate.contentSha256
        ) return WhitelistApplyResult(WhitelistApplyStatus.NO_CHANGES)

        val previousRules = previous?.rules.orEmpty()
        val applied = runCatching { routeApplier.apply(candidate.sourceId, candidate.rules) }.getOrDefault(false)
        if (!applied) return WhitelistApplyResult(WhitelistApplyStatus.ROUTE_APPLY_FAILED)

        val installed = runCatching { engine.install(candidate) }.getOrDefault(false)
        if (!installed) {
            val restored = runCatching { routeApplier.restore(candidate.sourceId, previousRules) }.getOrDefault(false)
            return WhitelistApplyResult(
                if (restored) WhitelistApplyStatus.ENGINE_INSTALL_FAILED_ROLLED_BACK
                else WhitelistApplyStatus.ROLLBACK_FAILED,
            )
        }
        return WhitelistApplyResult(
            WhitelistApplyStatus.APPLIED,
            preview.addedRules,
            preview.removedRules,
        )
    }
}
