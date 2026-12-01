package com.cacaosd.wowtelemetry.companion

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cacaosd.wowtelemetry.companion.network.CompanionConnectionStatus
import com.cacaosd.wowtelemetry.companion.network.CompanionWebSocketClient
import com.cacaosd.wowtelemetry.companion.speech.CompanionSpeechEngine
import com.cacaosd.wowtelemetry.companion.speech.CompanionVoiceState
import com.cacaosd.wowtelemetry.domain.companion.CompanionMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class MessageSender {
    USER,
    ASSISTANT,
    SYSTEM,
}

data class CompanionChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: MessageSender,
    val fullText: String,
    val ttsSummary: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val isExpanded: Boolean = false,
) {
    /** Messages longer than 140 characters or with a distinct short summary are collapsible. */
    val isCollapsible: Boolean
        get() = fullText.length > 140 || (!ttsSummary.isNullOrBlank() && ttsSummary != fullText)
}

data class CompanionUiState(
    val connectionStatus: CompanionConnectionStatus = CompanionConnectionStatus.DISCONNECTED,
    val voiceState: CompanionVoiceState = CompanionVoiceState.IDLE,
    val isNarrating: Boolean = false,
    val host: String = "192.168.0.29",
    val port: Int = 8766,
    val messages: List<CompanionChatMessage> = emptyList(),
    val partialTranscript: String = "",
    val errorMessage: String? = null,
    val isConnectionConfigExpanded: Boolean = false,
) {
    val lastTranscribedCommand: String?
        get() = messages.lastOrNull { it.sender == MessageSender.USER }?.fullText

    val lastSpokenSummary: String?
        get() = messages.lastOrNull { it.sender == MessageSender.ASSISTANT }?.let { it.ttsSummary ?: it.fullText }
}

class CompanionViewModel(context: Context) : ViewModel() {

    val webSocketClient = CompanionWebSocketClient()
    private var activeNarrationId: String? = null
    private val _uiState = MutableStateFlow(CompanionUiState())
    val uiState: StateFlow<CompanionUiState> = _uiState.asStateFlow()

    val speechEngine = CompanionSpeechEngine(
        context = context,
        onFinalTranscript = { transcript ->
            handleFinalTranscript(transcript)
        },
        onError = { err ->
            _uiState.update { it.copy(errorMessage = err) }
        }
    )

    init {
        webSocketClient.connectionStatus
            .onEach { status ->
                if (status != CompanionConnectionStatus.CONNECTED) activeNarrationId = null
                _uiState.update {
                    it.copy(
                        connectionStatus = status,
                        isNarrating = status == CompanionConnectionStatus.CONNECTED && it.isNarrating,
                        isConnectionConfigExpanded = if (status == CompanionConnectionStatus.CONNECTED) false else it.isConnectionConfigExpanded
                    )
                }
            }
            .launchIn(viewModelScope)

        webSocketClient.incomingMessages
            .onEach { message ->
                handleIncomingMessage(message)
            }
            .launchIn(viewModelScope)

        webSocketClient.errors
            .onEach { error -> _uiState.update { it.copy(errorMessage = error) } }
            .launchIn(viewModelScope)

        speechEngine.voiceState
            .onEach { voice ->
                _uiState.update { it.copy(voiceState = voice) }
            }
            .launchIn(viewModelScope)

        speechEngine.partialText
            .onEach { partial ->
                _uiState.update { it.copy(partialTranscript = partial) }
            }
            .launchIn(viewModelScope)
    }

    fun updateHost(host: String) {
        _uiState.update { it.copy(host = host) }
    }

    fun updatePort(port: Int) {
        _uiState.update { it.copy(port = port) }
    }

    fun toggleConnectionConfig() {
        _uiState.update { it.copy(isConnectionConfigExpanded = !it.isConnectionConfigExpanded) }
    }

    fun connect() {
        val current = _uiState.value
        webSocketClient.connect(current.host, current.port)
    }

    fun disconnect() {
        webSocketClient.disconnect()
    }

    fun startListening() {
        _uiState.update { it.copy(errorMessage = null) }
        speechEngine.startListening()
    }

    fun stopListening() {
        speechEngine.stopListening()
    }

    fun stopSpeaking() {
        speechEngine.stopTts()
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearMessages() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun toggleMessageExpansion(messageId: String) {
        _uiState.update { state ->
            state.copy(
                messages = state.messages.map { msg ->
                    if (msg.id == messageId) msg.copy(isExpanded = !msg.isExpanded) else msg
                }
            )
        }
    }

    fun replayMessage(message: CompanionChatMessage) {
        val speechText = message.ttsSummary ?: message.fullText
        speechEngine.speak(speechText, "replay-${message.id}-${System.currentTimeMillis()}")
    }

    private fun handleFinalTranscript(transcript: String) {
        val userMessage = CompanionChatMessage(
            sender = MessageSender.USER,
            fullText = transcript,
        )
        _uiState.update {
            it.copy(
                messages = it.messages + userMessage,
                partialTranscript = ""
            )
        }
        webSocketClient.sendVoiceCommand(transcript) { error ->
            _uiState.update { it.copy(errorMessage = error) }
        }
    }

    private fun handleIncomingMessage(message: CompanionMessage) {
        when (message) {
            is CompanionMessage.TtsSpeak -> {
                val assistantMessage = CompanionChatMessage(
                    sender = MessageSender.ASSISTANT,
                    fullText = message.text,
                    ttsSummary = message.ttsText,
                    timestamp = message.timestamp,
                    isExpanded = false,
                )
                _uiState.update {
                    it.copy(messages = it.messages + assistantMessage)
                }
                val spokenText = message.ttsText ?: message.text
                speechEngine.speak(
                    spokenText,
                    message.utteranceId ?: UUID.randomUUID().toString(),
                    enqueue = activeNarrationId != null,
                )
            }

            is CompanionMessage.NarrationStarted -> {
                activeNarrationId = message.requestId
                val systemMessage = CompanionChatMessage(
                    sender = MessageSender.SYSTEM,
                    fullText = "Narration started.",
                )
                _uiState.update {
                    it.copy(isNarrating = true, errorMessage = null, messages = it.messages + systemMessage)
                }
            }

            is CompanionMessage.NarrationFinished -> {
                val isCurrent = activeNarrationId == message.requestId || activeNarrationId == null
                if (isCurrent) {
                    activeNarrationId = null
                }
                val systemMessage = CompanionChatMessage(
                    sender = MessageSender.SYSTEM,
                    fullText = message.error?.let { "Narration ended: $it" } ?: "Narration finished.",
                )
                _uiState.update {
                    it.copy(
                        isNarrating = if (isCurrent) false else it.isNarrating,
                        errorMessage = if (isCurrent) message.error ?: it.errorMessage else it.errorMessage,
                        messages = it.messages + systemMessage,
                    )
                }
            }

            is CompanionMessage.EncounterStart -> {
                val encounterName = message.encounterName ?: "Encounter"
                val systemMessage = CompanionChatMessage(
                    sender = MessageSender.SYSTEM,
                    fullText = "⚔️ Encounter Started: $encounterName",
                )
                _uiState.update {
                    it.copy(messages = it.messages + systemMessage)
                }
                speechEngine.stopTts()
            }

            is CompanionMessage.TtsStop -> {
                speechEngine.stopTts()
            }

            is CompanionMessage.StatusInfo -> {
                _uiState.update { it.copy(errorMessage = message.message) }
            }

            else -> {}
        }
    }

    override fun onCleared() {
        super.onCleared()
        speechEngine.destroy()
        webSocketClient.close()
    }
}
