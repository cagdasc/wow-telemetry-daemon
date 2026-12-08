package com.cacaosd.wowtelemetry.domain.companion

import kotlinx.coroutines.flow.StateFlow

data class CompanionServerStatus(
    val isRunning: Boolean = false,
    val port: Int = 8766,
    val connectedClients: Int = 0,
    val lastReceivedCommand: String? = null,
    val error: String? = null,
)

interface CompanionServerController {
    val status: StateFlow<CompanionServerStatus>
    fun start(port: Int = 8766, host: String = "127.0.0.1", onVoiceCommand: suspend (String) -> String?)
    fun setEncounterSelectionHandler(handler: suspend (List<Long>?) -> String?)
    fun setClearViewHandler(handler: suspend () -> Unit)
    fun updateState(state: CompanionMessage.StateSnapshot)
    fun stop()
    fun sendTextToCompanion(text: String, ttsText: String? = null)
    fun sendStopToCompanion()
    fun sendNarrationStarted(requestId: String)
    fun sendNarrationFinished(requestId: String, error: String? = null)
}
