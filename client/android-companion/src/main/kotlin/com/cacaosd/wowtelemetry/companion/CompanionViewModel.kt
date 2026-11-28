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

data class CompanionUiState(
    val connectionStatus: CompanionConnectionStatus = CompanionConnectionStatus.DISCONNECTED,
    val voiceState: CompanionVoiceState = CompanionVoiceState.IDLE,
    val host: String = "10.0.2.2",
    val port: Int = 8766,
    val lastTranscribedCommand: String? = null,
    val lastSpokenSummary: String? = null,
    val partialTranscript: String = "",
    val errorMessage: String? = null,
)

class CompanionViewModel(context: Context) : ViewModel() {

    val webSocketClient = CompanionWebSocketClient()

    val speechEngine = CompanionSpeechEngine(
        context = context,
        onFinalTranscript = { transcript ->
            handleFinalTranscript(transcript)
        },
        onError = { err ->
            _uiState.update { it.copy(errorMessage = err) }
        }
    )

    private val _uiState = MutableStateFlow(CompanionUiState())
    val uiState: StateFlow<CompanionUiState> = _uiState.asStateFlow()

    init {
        webSocketClient.connectionStatus
            .onEach { status ->
                _uiState.update { it.copy(connectionStatus = status) }
            }
            .launchIn(viewModelScope)

        webSocketClient.incomingMessages
            .onEach { message ->
                handleIncomingMessage(message)
            }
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

    private fun handleFinalTranscript(transcript: String) {
        _uiState.update {
            it.copy(
                lastTranscribedCommand = transcript,
                partialTranscript = ""
            )
        }
        webSocketClient.sendVoiceCommand(transcript)
    }

    private fun handleIncomingMessage(message: CompanionMessage) {
        when (message) {
            is CompanionMessage.TtsSpeak -> {
                _uiState.update { it.copy(lastSpokenSummary = message.text) }
                speechEngine.speak(message.text, message.utteranceId ?: System.currentTimeMillis().toString())
            }

            is CompanionMessage.TtsStop, is CompanionMessage.EncounterStart -> {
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
