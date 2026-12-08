package com.cacaosd.wowtelemetry.domain.agent

data class NarrationResult(
    val text: String,
    val inputTokens: Int?,
    val model: String,
    val ttsText: String? = null,
    val ttsError: String? = null,
)
