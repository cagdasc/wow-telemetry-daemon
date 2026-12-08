package com.cacaosd.wowtelemetry.companion.network

import com.cacaosd.wowtelemetry.data.websocket.ManagedWebSocketClient
import com.cacaosd.wowtelemetry.data.websocket.WebSocketConfig
import com.cacaosd.wowtelemetry.data.websocket.WebSocketConnectionStatus
import com.cacaosd.wowtelemetry.domain.companion.CompanionMessage
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

enum class CompanionConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
}

private fun WebSocketConnectionStatus.toCompanionStatus(): CompanionConnectionStatus = when (this) {
    WebSocketConnectionStatus.DISCONNECTED -> CompanionConnectionStatus.DISCONNECTED
    WebSocketConnectionStatus.CONNECTING -> CompanionConnectionStatus.CONNECTING
    WebSocketConnectionStatus.CONNECTED -> CompanionConnectionStatus.CONNECTED
    WebSocketConnectionStatus.RECONNECTING -> CompanionConnectionStatus.RECONNECTING
}

class CompanionWebSocketClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = HttpClient(CIO) {
        install(WebSockets)
    }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val errors: SharedFlow<String> = _errors.asSharedFlow()
    private val managedClient = ManagedWebSocketClient(
        httpClient = client,
        scope = scope,
        logError = { _errors.tryEmit(it) }
    )

    private val _connectionStatus = MutableStateFlow(CompanionConnectionStatus.DISCONNECTED)
    val connectionStatus: StateFlow<CompanionConnectionStatus> = _connectionStatus.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<CompanionMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<CompanionMessage> = _incomingMessages.asSharedFlow()

    private val _host = MutableStateFlow("192.168.0.29")
    val host: StateFlow<String> = _host.asStateFlow()

    private val _port = MutableStateFlow(8766)
    val port: StateFlow<Int> = _port.asStateFlow()

    init {
        managedClient.connectionStatus.onEach { status ->
            _connectionStatus.value = status.toCompanionStatus()
        }.launchIn(scope)

        managedClient.incomingFrames.onEach { frame ->
            if (frame is Frame.Text) {
                val text = frame.readText()
                try {
                    val msg = json.decodeFromString<CompanionMessage>(text)
                    _incomingMessages.emit(msg)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    _errors.emit("Could not read companion message: ${error.message}")
                }
            }
        }.launchIn(scope)
    }

    fun connect(host: String = _host.value, port: Int = _port.value) {
        _host.value = host
        _port.value = port
        val urlString = "ws://$host:$port/companion"
        managedClient.connect(url = urlString, config = WebSocketConfig())
    }

    fun disconnect() {
        managedClient.disconnect()
    }

    fun sendVoiceCommand(text: String, onError: (String) -> Unit) {
        val msg = CompanionMessage.VoiceCommand(text = text, timestamp = System.currentTimeMillis())
        sendMessage(msg, "Message", onError)
    }

    fun selectEncounters(ids: List<Long>?, onError: (String) -> Unit) {
        sendMessage(CompanionMessage.SelectEncounters(ids), "Encounter selection", onError)
    }

    fun clearView(onError: (String) -> Unit) {
        sendMessage(CompanionMessage.ClearView, "Clear view", onError)
    }

    private fun sendMessage(msg: CompanionMessage, description: String, onError: (String) -> Unit) {
        val jsonText = json.encodeToString(CompanionMessage.serializer(), msg)
        scope.launch {
            try {
                if (!managedClient.sendIfConnected(jsonText)) {
                    onError("$description was not sent: companion is disconnected.")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onError("$description was not sent: ${error.message ?: "connection error"}")
            }
        }
    }

    fun sendStatusUpdate(status: String, details: String? = null) {
        val msg = CompanionMessage.StatusUpdate(status = status, details = details)
        val jsonText = json.encodeToString(CompanionMessage.serializer(), msg)
        scope.launch {
            runCatching { managedClient.send(jsonText) }
        }
    }

    fun close() {
        managedClient.close()
        client.close()
    }
}
