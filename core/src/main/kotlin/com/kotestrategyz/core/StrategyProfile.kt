package com.kotestrategyz.core

/** Named engine parameters; the Android adapter translates them to engine arguments. */
data class StrategyProfile(
    val id: String,
    val service: ServiceId,
    val engineArgs: List<String>,
    val description: String = "",
) {
    init {
        require(id.isNotBlank()) { "Profile id must not be blank" }
        require(engineArgs.none { it.isBlank() }) { "Engine arguments must not be blank" }
    }
}
