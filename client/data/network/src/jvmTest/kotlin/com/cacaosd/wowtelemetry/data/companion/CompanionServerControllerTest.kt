package com.cacaosd.wowtelemetry.data.companion

import com.cacaosd.wowtelemetry.domain.companion.CompanionMessage
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CompanionServerControllerTest {
    @Test
    fun deliversNarrationEventsAndReportsRejectedVoiceCommands() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val server = CompanionServerControllerImpl()
        val receivedCommand = CompletableDeferred<String>()
        val json = Json { ignoreUnknownKeys = true }
        val client = HttpClient(CIO) { install(WebSockets) }
        server.start(port) { text ->
            receivedCommand.complete(text)
            "No combat data is available."
        }
        try {
            withTimeout(10_000) {
                client.webSocket(host = "127.0.0.1", port = port, path = "/companion") {
                    server.status.first { it.connectedClients == 1 }
                    server.sendNarrationStarted("request-1")
                    server.sendTextToCompanion("Full answer", "Short answer")
                    server.sendNarrationFinished("request-1")

                    suspend fun receiveMessage(): CompanionMessage =
                        json.decodeFromString(
                            CompanionMessage.serializer(),
                            (incoming.receive() as Frame.Text).readText()
                        )

                    assertEquals(CompanionMessage.NarrationStarted("request-1"), receiveMessage())
                    val speech = assertIs<CompanionMessage.TtsSpeak>(receiveMessage())
                    assertEquals("Full answer", speech.text)
                    assertEquals("Short answer", speech.ttsText)
                    assertEquals(CompanionMessage.NarrationFinished("request-1"), receiveMessage())

                    val command = CompanionMessage.VoiceCommand("What happened?", timestamp = 123)
                    send(json.encodeToString(CompanionMessage.serializer(), command))
                    assertEquals("What happened?", receivedCommand.await())
                    assertEquals(CompanionMessage.StatusInfo("No combat data is available."), receiveMessage())
                }
            }
        } finally {
            client.close()
            server.stop()
        }
    }
}
