package com.cacaosd.wowtelemetry.domain.companion

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface CompanionMessage {

    @Serializable
    @SerialName("state_snapshot")
    data class StateSnapshot(
        val messages: List<ChatMessage> = emptyList(),
        val encounters: List<Encounter> = emptyList(),
        val selectedEncounterIds: List<Long>? = null,
        val players: List<Player> = emptyList(),
        val localPlayerName: String? = null,
        val daemonStatus: String? = null,
        val hasActiveBatch: Boolean = false,
        val analyzedEvents: Long = 0,
        val collectedEvents: Long = 0,
        val isAnswering: Boolean = false,
        val isPhrasingEvent: Boolean = false,
        val isProcessing: Boolean = false,
        val error: String? = null,
    ) : CompanionMessage

    @Serializable
    data class ChatMessage(val role: String, val text: String)

    @Serializable
    data class Encounter(val id: Long, val label: String)

    @Serializable
    data class Player(
        val guid: String,
        val name: String,
        val className: String? = null,
        val specName: String? = null,
    )

    @Serializable
    @SerialName("select_encounters")
    data class SelectEncounters(val ids: List<Long>? = null) : CompanionMessage

    @Serializable
    @SerialName("clear_view")
    data object ClearView : CompanionMessage

    /**
     * Outgoing from Android companion -> Desktop App.
     * Voice command transcript captured by Android STT.
     */
    @Serializable
    @SerialName("voice_command")
    data class VoiceCommand(
        val text: String,
        val timestamp: Long = System.currentTimeMillis(),
        val sessionId: String? = null,
    ) : CompanionMessage

    /**
     * Outgoing from Android companion -> Desktop App.
     * Status update (e.g. STT listening state or connection details).
     */
    @Serializable
    @SerialName("status_update")
    data class StatusUpdate(
        val status: String,
        val details: String? = null,
    ) : CompanionMessage

    /**
     * Incoming to Android companion <- Desktop App.
     * Spoken summary payload to be spoken via TTS and displayed in UI.
     * [text] is the full text displayed in the UI.
     * [ttsText] is an optional short summary spoken via TTS (falls back to [text] if null).
     */
    @Serializable
    @SerialName("tts_speak")
    data class TtsSpeak(
        val text: String,
        val ttsText: String? = null,
        val priority: String? = null,
        val utteranceId: String? = null,
        val timestamp: Long = System.currentTimeMillis(),
    ) : CompanionMessage

    @Serializable
    @SerialName("narration_started")
    data class NarrationStarted(val requestId: String) : CompanionMessage

    @Serializable
    @SerialName("narration_finished")
    data class NarrationFinished(
        val requestId: String,
        val error: String? = null,
    ) : CompanionMessage

    /**
     * Incoming to Android companion <- Desktop App.
     * Command to immediately stop ongoing TTS speech (barge-in or encounter start).
     */
    @Serializable
    @SerialName("tts_stop")
    data class TtsStop(
        val reason: String? = null,
    ) : CompanionMessage

    /**
     * Incoming to Android companion <- Desktop App.
     * Encounter start notification.
     */
    @Serializable
    @SerialName("encounter_start")
    data class EncounterStart(
        val encounterName: String? = null,
    ) : CompanionMessage

    /**
     * Debug or info message from server.
     */
    @Serializable
    @SerialName("status_info")
    data class StatusInfo(
        val message: String,
    ) : CompanionMessage
}
