package com.cacaosd.wowtelemetry.data.companion

import com.cacaosd.wowtelemetry.domain.companion.CompanionMessage
import com.cacaosd.wowtelemetry.domain.companion.CompanionServerController
import com.cacaosd.wowtelemetry.domain.companion.CompanionServerStatus
import com.cacaosd.wowtelemetry.domain.logging.logClientError
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class CompanionServerControllerImpl : CompanionServerController {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private val sessions = Collections.newSetFromMap(ConcurrentHashMap<DefaultWebSocketServerSession, Boolean>())
    private var onVoiceCommandCallback: ((String) -> Unit)? = null

    private val _status = MutableStateFlow(CompanionServerStatus())
    override val status: StateFlow<CompanionServerStatus> = _status.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }

    override fun start(port: Int, onVoiceCommand: (String) -> Unit) {
        if (_status.value.isRunning) return
        onVoiceCommandCallback = onVoiceCommand
        try {
            server = embeddedServer(CIO, port = port) {
                install(WebSockets)
                routing {
                    webSocket("/companion") {
                        sessions.add(this)
                        updateClientCount()
                        try {
                            for (frame in incoming) {
                                if (frame is Frame.Text) {
                                    val text = frame.readText()
                                    runCatching {
                                        val msg = json.decodeFromString<CompanionMessage>(text)
                                        handleIncomingMessage(msg)
                                    }.onFailure { error ->
                                        logClientError("Could not process companion message", error)
                                    }
                                }
                            }
                        } finally {
                            sessions.remove(this)
                            updateClientCount()
                        }
                    }
                }
            }.start(wait = false)
            _status.value = CompanionServerStatus(isRunning = true, port = port, connectedClients = sessions.size)
        } catch (e: Exception) {
            logClientError("Could not start companion server", e)
            _status.value = CompanionServerStatus(isRunning = false, port = port, error = e.message)
        }
    }

    override fun stop() {
        server?.stop(1000, 2000)
        server = null
        sessions.clear()
        _status.value = CompanionServerStatus(isRunning = false)
    }

    override fun sendTextToCompanion(text: String, ttsText: String?) {
        val msg = CompanionMessage.TtsSpeak(text = text, ttsText = ttsText)
        sendMessageToCompanions(msg)
    }

    override fun sendStopToCompanion() {
        val msg = CompanionMessage.TtsStop()
        sendMessageToCompanions(msg)
    }

    private fun sendMessageToCompanions(message: CompanionMessage) {
        val jsonText = json.encodeToString(CompanionMessage.serializer(), message)
        scope.launch {
            sessions.forEach { session ->
                runCatching { session.send(jsonText) }
                    .onFailure { error -> logClientError("Could not send companion message", error) }
            }
        }
    }

    private fun handleIncomingMessage(msg: CompanionMessage) {
        when (msg) {
            is CompanionMessage.VoiceCommand -> {
                _status.value = _status.value.copy(lastReceivedCommand = msg.text)
                onVoiceCommandCallback?.invoke(msg.text)
            }

            else -> {}
        }
    }

    private fun updateClientCount() {
        _status.value = _status.value.copy(connectedClients = sessions.size)
    }
}
