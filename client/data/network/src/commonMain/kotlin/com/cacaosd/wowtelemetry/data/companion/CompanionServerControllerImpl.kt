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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class CompanionServerControllerImpl : CompanionServerController {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private val sessions = Collections.newSetFromMap(ConcurrentHashMap<DefaultWebSocketServerSession, Boolean>())
    private var onVoiceCommandCallback: (suspend (String) -> String?)? = null
    private var onEncounterSelection: (suspend (List<Long>?) -> String?)? = null
    private var onClearView: (suspend () -> Unit)? = null
    private val currentState = MutableStateFlow<CompanionMessage.StateSnapshot?>(null)

    private val _status = MutableStateFlow(CompanionServerStatus())
    override val status: StateFlow<CompanionServerStatus> = _status.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true }
    private val outgoing = Channel<Pair<CompanionMessage, List<DefaultWebSocketServerSession>>>(Channel.UNLIMITED)

    init {
        scope.launch {
            for ((message, recipients) in outgoing) {
                val jsonText = json.encodeToString(CompanionMessage.serializer(), message)
                recipients.forEach { session ->
                    try {
                        session.send(jsonText)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        _status.update { it.copy(error = "Could not send companion message: ${error.message}") }
                    }
                }
            }
        }
    }

    override fun start(port: Int, host: String, onVoiceCommand: suspend (String) -> String?) {
        if (_status.value.isRunning) return
        onVoiceCommandCallback = onVoiceCommand
        try {
            server = embeddedServer(CIO, host = host, port = port) {
                install(WebSockets)
                routing {
                    webSocket("/companion") {
                        sessions.add(this)
                        updateClientCount()
                        val stateSender = launch {
                            currentState.collect { state ->
                                if (state != null) {
                                    send(json.encodeToString(CompanionMessage.serializer(), state))
                                }
                            }
                        }
                        try {
                            for (frame in incoming) {
                                if (frame is Frame.Text) {
                                    val text = frame.readText()
                                    try {
                                        val msg = json.decodeFromString<CompanionMessage>(text)
                                        handleIncomingMessage(msg, this)
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        logClientError("Could not process companion message", error)
                                        _status.update { it.copy(error = "Could not handle companion message: ${error.message}") }
                                        check(
                                            this@CompanionServerControllerImpl.outgoing.trySend(
                                                CompanionMessage.StatusInfo("Could not process the companion request.") to listOf(
                                                    this
                                                )
                                            ).isSuccess
                                        ) { "Companion message queue is closed." }
                                    }
                                }
                            }
                        } finally {
                            stateSender.cancel()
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

    override fun setEncounterSelectionHandler(handler: suspend (List<Long>?) -> String?) {
        onEncounterSelection = handler
    }

    override fun setClearViewHandler(handler: suspend () -> Unit) {
        onClearView = handler
    }

    override fun updateState(state: CompanionMessage.StateSnapshot) {
        currentState.value = state
    }

    override fun sendTextToCompanion(text: String, ttsText: String?) {
        val msg = CompanionMessage.TtsSpeak(text = text, ttsText = ttsText)
        sendMessageToCompanions(msg)
    }

    override fun sendStopToCompanion() {
        val msg = CompanionMessage.TtsStop()
        sendMessageToCompanions(msg)
    }

    override fun sendNarrationStarted(requestId: String) {
        sendMessageToCompanions(CompanionMessage.NarrationStarted(requestId))
    }

    override fun sendNarrationFinished(requestId: String, error: String?) {
        sendMessageToCompanions(CompanionMessage.NarrationFinished(requestId, error))
    }

    private fun sendMessageToCompanions(message: CompanionMessage) {
        runCatching {
            outgoing.trySend(message to sessions.toList())
        }.onFailure { error -> logClientError("Could not send companion message", error) }
    }

    private suspend fun handleIncomingMessage(msg: CompanionMessage, session: DefaultWebSocketServerSession) {
        when (msg) {
            is CompanionMessage.VoiceCommand -> {
                _status.update { it.copy(lastReceivedCommand = msg.text) }
                val error = onVoiceCommandCallback?.invoke(msg.text)
                if (error != null) {
                    check(outgoing.trySend(CompanionMessage.StatusInfo(error) to listOf(session)).isSuccess) {
                        "Companion message queue is closed."
                    }
                }
            }

            is CompanionMessage.SelectEncounters -> {
                val error = onEncounterSelection?.invoke(msg.ids)
                    ?: if (onEncounterSelection == null) "Encounter selection is unavailable." else null
                if (error != null) {
                    check(outgoing.trySend(CompanionMessage.StatusInfo(error) to listOf(session)).isSuccess) {
                        "Companion message queue is closed."
                    }
                }
            }

            CompanionMessage.ClearView -> {
                val handler = onClearView
                if (handler == null) {
                    check(outgoing.trySend(CompanionMessage.StatusInfo("Clear view is unavailable.") to listOf(session)).isSuccess) {
                        "Companion message queue is closed."
                    }
                } else {
                    handler()
                }
            }

            else -> {}
        }
    }

    private fun updateClientCount() {
        _status.update { it.copy(connectedClients = sessions.size) }
    }
}
