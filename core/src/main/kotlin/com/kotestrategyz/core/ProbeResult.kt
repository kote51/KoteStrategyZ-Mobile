package com.kotestrategyz.core

/** A service-specific end-to-end probe, not a generic internet check. */
data class ProbeResult(
    val service: ServiceId,
    val profileId: String,
    val passed: Boolean,
    val latencyMs: Long?,
    val checkedAtEpochMs: Long,
    val detail: String? = null,
) {
    init {
        require(profileId.isNotBlank())
        require(latencyMs == null || latencyMs >= 0)
    }
}
