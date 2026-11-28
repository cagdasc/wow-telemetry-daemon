package com.cacaosd.wowtelemetry.companion.network

import com.cacaosd.wowtelemetry.domain.companion.CompanionMessage
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

enum class CompanionConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
}

class CompanionWebSocketClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = HttpClient(CIO) {
        install(WebSockets)
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var connectJob: Job? = null
    private var activeSession: DefaultWebSocketSession? = null

    private val _connectionStatus = MutableStateFlow(CompanionConnectionStatus.DISCONNECTED)
    val connectionStatus: StateFlow<CompanionConnectionStatus> = _connectionStatus.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<CompanionMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<CompanionMessage> = _incomingMessages.asSharedFlow()

    private val _host = MutableStateFlow("10.0.2.2")
    val host: StateFlow<String> = _host.asStateFlow()

    private val _port = MutableStateFlow(8766)
    val port: StateFlow<Int> = _port.asStateFlow()

    fun connect(host: String = _host.value, port: Int = _port.value) {
        _host.value = host
        _port.value = port
        disconnect()

        connectJob = scope.launch {
            var backoffMs = 1000L
            val urlString = "ws://$host:$port/companion"

            while (isActive) {
                _connectionStatus.value =
                    if (backoffMs == 1000L) CompanionConnectionStatus.CONNECTING else CompanionConnectionStatus.RECONNECTING
                try {
                    client.webSocket(urlString = urlString) {
                        activeSession = this
                        _connectionStatus.value = CompanionConnectionStatus.CONNECTED
                        backoffMs = 1000L

                        for (frame in incoming) {
                            if (frame is Frame.Text) {
                                val text = frame.readText()
                                runCatching {
                                    val msg = json.decodeFromString<CompanionMessage>(text)
                                    _incomingMessages.emit(msg)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // connection dropped or failed
                } finally {
                    activeSession = null
                }

                if (!isActive) break
                _connectionStatus.value = CompanionConnectionStatus.RECONNECTING
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15000L)
            }
            _connectionStatus.value = CompanionConnectionStatus.DISCONNECTED
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        activeSession = null
        _connectionStatus.value = CompanionConnectionStatus.DISCONNECTED
    }

    fun sendVoiceCommand(text: String) {
        val session = activeSession ?: return
        val msg = CompanionMessage.VoiceCommand(text = text, timestamp = System.currentTimeMillis())
        val jsonText = json.encodeToString(CompanionMessage.serializer(), msg)
        scope.launch {
            runCatching { session.send(jsonText) }
        }
    }

    fun sendStatusUpdate(status: String, details: String? = null) {
        val session = activeSession ?: return
        val msg = CompanionMessage.StatusUpdate(status = status, details = details)
        val jsonText = json.encodeToString(CompanionMessage.serializer(), msg)
        scope.launch {
            runCatching { session.send(jsonText) }
        }
    }

    fun close() {
        disconnect()
        client.close()
    }
}
