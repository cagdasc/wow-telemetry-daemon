package com.cacaosd.wowtelemetry.companion

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cacaosd.wowtelemetry.companion.network.CompanionConnectionStatus
import com.cacaosd.wowtelemetry.companion.network.CompanionWebSocketClient
import com.cacaosd.wowtelemetry.companion.speech.CompanionSpeechEngine
import com.cacaosd.wowtelemetry.companion.speech.CompanionVoiceState
import com.cacaosd.wowtelemetry.companion.speech.SpeechConfig
import com.cacaosd.wowtelemetry.companion.speech.SpeechSettingsRepository
import com.cacaosd.wowtelemetry.companion.speech.TtsEngineInfo
import com.cacaosd.wowtelemetry.data.datastore.DataStoreManager
import com.cacaosd.wowtelemetry.domain.companion.CompanionMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class MessageSender {
    USER,
    ASSISTANT,
    SYSTEM,
}

enum class SpeechSaveState {
    IDLE,
    SAVING,
    SAVED,
    ERROR,
}

data class CompanionChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: MessageSender,
    val fullText: String,
    val ttsSummary: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val isExpanded: Boolean = false,
    val narrationRequestId: String? = null,
    val isNarrating: Boolean = false,
) {
    /** Messages longer than 140 characters or with a distinct short summary are collapsible. */
    val isCollapsible: Boolean
        get() = fullText.length > 140 || (!ttsSummary.isNullOrBlank() && ttsSummary != fullText)
}

data class CompanionUiState(
    val connectionStatus: CompanionConnectionStatus = CompanionConnectionStatus.DISCONNECTED,
    val voiceState: CompanionVoiceState = CompanionVoiceState.IDLE,
    val isNarrating: Boolean = false,
    val isAnswering: Boolean = false,
    val host: String = "192.168.0.29",
    val port: Int = 8766,
    val messages: List<CompanionChatMessage> = emptyList(),
    val hasSharedState: Boolean = false,
    val encounters: List<CompanionMessage.Encounter> = emptyList(),
    val selectedEncounterIds: List<Long>? = null,
    val players: List<CompanionMessage.Player> = emptyList(),
    val localPlayerName: String? = null,
    val daemonStatus: String? = null,
    val hasActiveBatch: Boolean = false,
    val analyzedEvents: Long = 0,
    val collectedEvents: Long = 0,
    val isProcessing: Boolean = false,
    val partialTranscript: String = "",
    val errorMessage: String? = null,
    val isConnectionConfigExpanded: Boolean = false,
    val speechConfig: SpeechConfig = SpeechConfig(),
    val availableVoices: List<com.cacaosd.wowtelemetry.companion.speech.VoiceInfo> = emptyList(),
    val availableEngines: List<TtsEngineInfo> = emptyList(),
    val speechSaveState: SpeechSaveState = SpeechSaveState.IDLE,
    val speechSaveError: String? = null,
) {
    val lastTranscribedCommand: String?
        get() = messages.lastOrNull { it.sender == MessageSender.USER }?.fullText

    val lastSpokenSummary: String?
        get() = messages.lastOrNull { it.sender == MessageSender.ASSISTANT }?.let { it.ttsSummary ?: it.fullText }
}

class CompanionViewModel(
    dataStoreManager: DataStoreManager,
    val speechEngine: CompanionSpeechEngine,
) : ViewModel() {

    val webSocketClient = CompanionWebSocketClient()
    private var activeNarrationId: String? = null
    private var hasSnapshot = false
    private val _uiState = MutableStateFlow(CompanionUiState())
    val uiState: StateFlow<CompanionUiState> = _uiState.asStateFlow()

    private val speechSettingsRepository = SpeechSettingsRepository(dataStoreManager)

    init {
        // Load speech config from DataStore
        viewModelScope.launch {
            speechSettingsRepository.speechConfig
                .onEach { config ->
                    _uiState.update { it.copy(speechConfig = config) }
                    speechEngine.updateConfig(config)
                }
                .launchIn(viewModelScope)
        }

        webSocketClient.connectionStatus
            .onEach { status ->
                if (status != CompanionConnectionStatus.CONNECTED) {
                    activeNarrationId = null
                    hasSnapshot = false
                }
                _uiState.update { state ->
                    val connected = status == CompanionConnectionStatus.CONNECTED
                    state.copy(
                        connectionStatus = status,
                        isNarrating = connected && state.isNarrating,
                        isAnswering = connected && state.isAnswering,
                        hasSharedState = connected && state.hasSharedState,
                        isConnectionConfigExpanded = if (connected) false else state.isConnectionConfigExpanded,
                        messages = if (connected) {
                            state.messages
                        } else {
                            state.messages.mapNotNull { msg ->
                                when {
                                    msg.isNarrating && msg.fullText.isBlank() -> null
                                    msg.isNarrating -> msg.copy(isNarrating = false)
                                    else -> msg
                                }
                            }
                        },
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

        speechEngine.finalTranscripts
            .onEach { transcript -> handleFinalTranscript(transcript) }
            .launchIn(viewModelScope)

        speechEngine.errors
            .onEach { error -> _uiState.update { it.copy(errorMessage = error) } }
            .launchIn(viewModelScope)

        speechEngine.availableVoices
            .onEach { voices ->
                _uiState.update { it.copy(availableVoices = voices) }
            }
            .launchIn(viewModelScope)

        speechEngine.availableEngines
            .onEach { engines ->
                _uiState.update { it.copy(availableEngines = engines) }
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
        webSocketClient.clearView { error ->
            _uiState.update { it.copy(errorMessage = error) }
        }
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

    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) handleFinalTranscript(trimmed)
    }

    fun selectEncounters(ids: List<Long>?) {
        webSocketClient.selectEncounters(ids) { error ->
            _uiState.update { it.copy(errorMessage = error) }
        }
    }

    /** Update TTS settings from a complete SpeechConfig */
    fun updateTtsSettings(newConfig: SpeechConfig) {
        _uiState.update { it.copy(speechSaveState = SpeechSaveState.SAVING, speechSaveError = null) }
        viewModelScope.launch {
            runCatching {
                speechSettingsRepository.saveConfig(newConfig)
            }.onSuccess {
                _uiState.update { it.copy(speechSaveState = SpeechSaveState.SAVED) }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        speechSaveState = SpeechSaveState.ERROR,
                        speechSaveError = error.message ?: "Could not save speech settings.",
                    )
                }
            }
        }
    }

    /** Get available TTS voices */
    val availableVoices = speechEngine.availableVoices

    private fun handleFinalTranscript(transcript: String) {
        val userMessage = CompanionChatMessage(
            sender = MessageSender.USER,
            fullText = transcript,
        )
        _uiState.update {
            it.copy(
                messages = if (hasSnapshot) it.messages else it.messages + userMessage,
                partialTranscript = ""
            )
        }
        webSocketClient.sendVoiceCommand(transcript) { error ->
            _uiState.update { it.copy(errorMessage = error) }
        }
    }

    private fun handleIncomingMessage(message: CompanionMessage) {
        when (message) {
            is CompanionMessage.StateSnapshot -> {
                hasSnapshot = true
                _uiState.update { state ->
                    state.copy(
                        messages = message.messages.mapIndexed { index, item ->
                            CompanionChatMessage(
                                id = "shared-$index",
                                sender = if (item.role == "user") MessageSender.USER else MessageSender.ASSISTANT,
                                fullText = item.text,
                                timestamp = 0,
                                isExpanded = state.messages.firstOrNull { it.id == "shared-$index" }?.isExpanded
                                    ?: false,
                            )
                        },
                        hasSharedState = true,
                        encounters = message.encounters,
                        selectedEncounterIds = message.selectedEncounterIds,
                        players = message.players,
                        localPlayerName = message.localPlayerName,
                        daemonStatus = message.daemonStatus,
                        hasActiveBatch = message.hasActiveBatch,
                        analyzedEvents = message.analyzedEvents,
                        collectedEvents = message.collectedEvents,
                        isAnswering = message.isAnswering,
                        isNarrating = message.isPhrasingEvent,
                        isProcessing = message.isProcessing,
                        errorMessage = message.error ?: state.errorMessage,
                    )
                }
            }

            is CompanionMessage.TtsSpeak -> {
                if (!hasSnapshot) _uiState.update { state ->
                    val targetIndex = activeNarrationId?.let { reqId ->
                        state.messages.indexOfLast {
                            it.sender == MessageSender.ASSISTANT &&
                                    it.narrationRequestId == reqId &&
                                    it.fullText.isBlank()
                        }
                    } ?: -1
                    val updatedMessages = if (targetIndex >= 0) {
                        state.messages.toMutableList().apply {
                            this[targetIndex] = this[targetIndex].copy(
                                fullText = message.text,
                                ttsSummary = message.ttsText,
                                timestamp = message.timestamp,
                                isExpanded = false,
                                isNarrating = false,
                            )
                        }
                    } else {
                        state.messages + CompanionChatMessage(
                            sender = MessageSender.ASSISTANT,
                            fullText = message.text,
                            ttsSummary = message.ttsText,
                            timestamp = message.timestamp,
                            isExpanded = false,
                            narrationRequestId = activeNarrationId,
                            isNarrating = false,
                        )
                    }
                    state.copy(messages = updatedMessages)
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
                val narrationBubble = CompanionChatMessage(
                    sender = MessageSender.ASSISTANT,
                    fullText = "",
                    narrationRequestId = message.requestId,
                    isNarrating = true,
                )
                _uiState.update {
                    it.copy(
                        isNarrating = if (hasSnapshot) it.isNarrating else true,
                        errorMessage = null,
                        messages = if (hasSnapshot) it.messages else it.messages + narrationBubble,
                    )
                }
            }

            is CompanionMessage.NarrationFinished -> {
                val isCurrent = activeNarrationId == message.requestId || activeNarrationId == null
                if (isCurrent) {
                    activeNarrationId = null
                }
                _uiState.update { state ->
                    val updatedMessages = state.messages.mapNotNull { msg ->
                        if (msg.narrationRequestId == message.requestId) {
                            when {
                                msg.fullText.isBlank() && message.error != null -> msg.copy(
                                    fullText = "Narration ended: ${message.error}",
                                    isNarrating = false,
                                )

                                msg.fullText.isBlank() -> null
                                else -> msg.copy(isNarrating = false)
                            }
                        } else {
                            msg
                        }
                    }
                    state.copy(
                        isNarrating = if (isCurrent && !hasSnapshot) false else state.isNarrating,
                        errorMessage = if (isCurrent) message.error ?: state.errorMessage else state.errorMessage,
                        messages = updatedMessages,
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