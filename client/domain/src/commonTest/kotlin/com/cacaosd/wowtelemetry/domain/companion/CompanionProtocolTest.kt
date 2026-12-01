package com.cacaosd.wowtelemetry.domain.companion

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompanionProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun speechPayloadPreservesDisplayAndSpeechText() {
        val message = CompanionMessage.TtsSpeak(
            text = "The complete answer.",
            ttsText = "A short answer.",
            timestamp = 123,
        )
        val encoded = json.encodeToString(CompanionMessage.serializer(), message)
        assertEquals(message, json.decodeFromString(CompanionMessage.serializer(), encoded))

        val noSpeech = message.copy(ttsText = "")
        val encodedNoSpeech = json.encodeToString(CompanionMessage.serializer(), noSpeech)
        assertEquals(noSpeech, json.decodeFromString(CompanionMessage.serializer(), encodedNoSpeech))
    }

    @Test
    fun olderSpeechPayloadAndNarrationEventsDecode() {
        val legacy = json.decodeFromString(
            CompanionMessage.serializer(),
            """{"type":"tts_speak","text":"Legacy response","timestamp":123}""",
        ) as CompanionMessage.TtsSpeak
        assertNull(legacy.ttsText)

        val events = listOf(
            CompanionMessage.NarrationStarted("request-1"),
            CompanionMessage.NarrationFinished("request-1", "Speech failed"),
        )
        events.forEach { event ->
            val encoded = json.encodeToString(CompanionMessage.serializer(), event)
            assertEquals(event, json.decodeFromString(CompanionMessage.serializer(), encoded))
        }
    }
}
