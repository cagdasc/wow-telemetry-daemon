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
    fun start(port: Int = 8766, onVoiceCommand: (String) -> Unit)
    fun stop()
    fun sendTextToCompanion(text: String, ttsText: String? = null)
    fun sendStopToCompanion()
}

class NoOpCompanionServerController : CompanionServerController {
    override val status: StateFlow<CompanionServerStatus> =
        kotlinx.coroutines.flow.MutableStateFlow(CompanionServerStatus())

    override fun start(port: Int, onVoiceCommand: (String) -> Unit) {}
    override fun stop() {}
    override fun sendTextToCompanion(text: String, ttsText: String?) {}
    override fun sendStopToCompanion() {}
}
