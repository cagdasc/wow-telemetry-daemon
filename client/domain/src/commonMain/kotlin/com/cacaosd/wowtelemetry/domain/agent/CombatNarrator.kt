package com.cacaosd.wowtelemetry.domain.agent

import com.cacaosd.wowtelemetry.domain.CharacterProfile

interface CombatNarrator {
    suspend fun respond(
        sessionId: String,
        profile: CharacterProfile?,
        statistics: String,
    ): NarrationResult

    suspend fun summarize(
        sessionId: String,
        profile: CharacterProfile?,
        statistics: String,
        prepareSpeech: Boolean = false,
    ): NarrationResult

    suspend fun answer(
        sessionId: String,
        profile: CharacterProfile?,
        statistics: String,
        question: String,
        prepareSpeech: Boolean = false,
    ): NarrationResult

    suspend fun clearChat(sessionId: String)
}
