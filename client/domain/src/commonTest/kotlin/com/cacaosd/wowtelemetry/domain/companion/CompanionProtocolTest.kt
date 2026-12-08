package com.cacaosd.wowtelemetry.domain.companion

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompanionProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sharedStateAndSelectionRoundTrip() {
        val messages = listOf(
            CompanionMessage.StateSnapshot(
                messages = listOf(CompanionMessage.ChatMessage("user", "What happened?")),
                encounters = listOf(CompanionMessage.Encounter(3, "Boss")),
                selectedEncounterIds = listOf(3),
                players = listOf(CompanionMessage.Player("player-1", "Mage", "Mage", "Frost")),
                localPlayerName = "Mage",
                daemonStatus = "CONNECTED",
                hasActiveBatch = true,
                analyzedEvents = 10,
                isPhrasingEvent = true,
            ),
            CompanionMessage.SelectEncounters(listOf(3)),
            CompanionMessage.SelectEncounters(null),
            CompanionMessage.ClearView,
        )
        messages.forEach { message ->
            val encoded = json.encodeToString(CompanionMessage.serializer(), message)
            assertEquals(message, json.decodeFromString(CompanionMessage.serializer(), encoded))
        }
    }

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
