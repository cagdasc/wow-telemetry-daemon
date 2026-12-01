package com.cacaosd.wowtelemetry.data.websocket

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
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
import kotlin.time.Duration.Companion.milliseconds

enum class WebSocketConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
}

class ManagedWebSocketClient(
    private val httpClient: HttpClient,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val logError: (String) -> Unit = {}
) {
    private var connectJob: Job? = null

    @Volatile
    private var activeSession: DefaultClientWebSocketSession? = null

    private val _connectionStatus = MutableStateFlow(WebSocketConnectionStatus.DISCONNECTED)
    val connectionStatus: StateFlow<WebSocketConnectionStatus> = _connectionStatus.asStateFlow()

    private val _incomingFrames = MutableSharedFlow<Frame>(extraBufferCapacity = 64)
    val incomingFrames: SharedFlow<Frame> = _incomingFrames.asSharedFlow()

    private val _selectedUrl = MutableStateFlow<String?>(null)
    val selectedUrl: StateFlow<String?> = _selectedUrl.asStateFlow()

    fun connect(url: String, config: WebSocketConfig = WebSocketConfig()) {
        disconnect()
        _selectedUrl.value = url

        connectJob = scope.launch {
            var backoffMs = config.initialBackoffMs

            while (isActive) {
                _connectionStatus.value = if (backoffMs == config.initialBackoffMs) {
                    WebSocketConnectionStatus.CONNECTING
                } else {
                    WebSocketConnectionStatus.RECONNECTING
                }

                try {
                    httpClient.webSocket(urlString = url) {
                        activeSession = this
                        _connectionStatus.value = WebSocketConnectionStatus.CONNECTED
                        backoffMs = config.initialBackoffMs

                        for (frame in incoming) {
                            _incomingFrames.emit(frame)
                        }

                        val close = closeReason.await()
                        val description = close?.let { "${it.code}: ${it.message}" } ?: "no close frame"
                        logError("WebSocket connection to $url closed: $description")
                    }
                } catch (error: Exception) {
                    logError("WebSocket connection to $url failed: ${error.message}")
                } finally {
                    activeSession = null
                }

                if (!config.autoReconnect || !isActive) break
                _connectionStatus.value = WebSocketConnectionStatus.RECONNECTING
                delay(backoffMs.milliseconds)
                backoffMs = (backoffMs * config.backoffMultiplier).toLong().coerceAtMost(config.maxBackoffMs)
            }
            _connectionStatus.value = WebSocketConnectionStatus.DISCONNECTED
        }
    }

    suspend fun executeCommand(url: String, commandText: String, onFrame: suspend (Frame) -> Boolean): Boolean {
        var completed = false
        httpClient.webSocket(urlString = url) {
            send(Frame.Text(commandText))
            for (frame in incoming) {
                if (onFrame(frame)) {
                    completed = true
                    break
                }
            }
        }
        return completed
    }

    suspend fun send(frame: Frame) {
        activeSession?.send(frame)
    }

    suspend fun send(text: String) {
        activeSession?.send(Frame.Text(text))
    }

    suspend fun sendIfConnected(text: String): Boolean {
        val session = activeSession ?: return false
        session.send(Frame.Text(text))
        return true
    }

    suspend fun send(bytes: ByteArray) {
        activeSession?.send(Frame.Binary(true, bytes))
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        activeSession = null
        _selectedUrl.value = null
        _connectionStatus.value = WebSocketConnectionStatus.DISCONNECTED
    }

    fun close() {
        disconnect()
    }
}
