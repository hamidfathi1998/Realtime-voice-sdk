package ir.hfathi.rvsdk.server

import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import io.ktor.websocket.*
import ir.hfathi.rvsdk.server.policy.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.*

class ServerIntegrationTest {
    private val speech get() = File(System.getProperty("rvsdk.speech")).readBytes()

    @Test fun `in-memory fragmented PCM is echoed and completed with safe health counters`() = testApplication {
        val metrics = Metrics()
        application { referenceModule(AudioOptions(captureMs = 20), speech, metrics) }
        val ws = createClient { install(ClientWebSockets) }
        val pcm = ByteArray(640) { it.toByte() }
        ws.webSocket("/voice") {
            val bytes = Wire.encode(Message(1, 1u, 0, pcm))
            send(Frame.Binary(false, bytes.copyOfRange(0, 10)))
            send(Frame.Binary(true, bytes.copyOfRange(10, bytes.size)))
            val audio = Wire.decode((withTimeout(3000) { incoming.receive() } as Frame.Binary).data)
            assertContentEquals(pcm, audio.payload)
            val ended = Wire.decode((withTimeout(3000) { incoming.receive() } as Frame.Binary).data)
            assertContentEquals(byteArrayOf(1, 5), ended.payload)
            close()
        }
        withTimeout(3000) { while (metrics.active.get() != 0) delay(5) }
        val health = client.get("/health").bodyAsText()
        assertTrue(health.contains("\"active\":0"))
        assertTrue(health.contains("\"receivedFrames\":1"))
        assertTrue(health.contains("\"sentFrames\":2"))
        assertFalse(health.contains(pcm.contentToString()))
    }

    @Test fun `reference speech is paced and interrupt stops the producer`() = testApplication {
        val metrics = Metrics()
        application { referenceModule(AudioOptions(Mode.REFERENCE), speech, metrics) }
        val ws = createClient { install(ClientWebSockets) }
        ws.webSocket("/voice") {
            send(Frame.Binary(true, Wire.encode(Message(1, 1u, 0, ByteArray(640)))))
            val first = Wire.decode((withTimeout(3000) { incoming.receive() } as Frame.Binary).data)
            assertEquals(1, first.type)
            send(Frame.Binary(true, Wire.encode(Message(2, 2u, 0, byteArrayOf(1, 4)))))
            var message: Message
            do { message = Wire.decode((withTimeout(3000) { incoming.receive() } as Frame.Binary).data) }
            while (message.type == 1)
            assertContentEquals(byteArrayOf(1, 5), message.payload)
            close()
        }
        withTimeout(3000) { while (metrics.active.get() != 0) delay(5) }
        assertTrue(metrics.sentFrames.get() < (speech.size + 639) / 640 + 1)
    }

    @Test fun `invalid binary and text are closed without exposing content`() = testApplication {
        val metrics = Metrics()
        application { referenceModule(AudioOptions(), speech, metrics) }
        val ws = createClient { install(ClientWebSockets) }
        for (frame in listOf(Frame.Text("private token or transcript"), Frame.Binary(true, ByteArray(21)))) {
            ws.webSocket("/voice") {
                send(frame)
                withTimeout(3000) { incoming.receiveCatching() }
                assertEquals(CloseReason.Codes.CANNOT_ACCEPT.code, withTimeout(3000) { closeReason.await() }!!.code)
            }
        }
        withTimeout(3000) { while (metrics.active.get() != 0) delay(5) }
        assertEquals(2, metrics.errors.get())
        assertFalse(client.get("/health").bodyAsText().contains("private"))
    }

    @Test fun `configured disconnect and connection limit release all owned slots`() = testApplication {
        val metrics = Metrics()
        application { referenceModule(AudioOptions(disconnectAfterFrames = 1), speech, metrics) }
        val ws = createClient { install(ClientWebSockets) }
        val sessions = (1..5).map { ws.webSocketSession("/voice") }
        assertEquals(CloseReason.Codes.TRY_AGAIN_LATER.code, withTimeout(3000) { sessions.last().closeReason.await() }!!.code)
        sessions.first().send(Frame.Binary(true, Wire.encode(Message(4, 1u, 0, ByteArray(0)))))
        assertEquals(CloseReason.Codes.GOING_AWAY.code, withTimeout(3000) { sessions.first().closeReason.await() }!!.code)
        sessions.forEach { it.close() }
        withTimeout(3000) { while (metrics.active.get() != 0) delay(5) }
        ws.webSocket("/voice") { close() }
    }

    @Test fun `closing during capture and delayed playback cancels pending audio`() = testApplication {
        val metrics = Metrics()
        application { referenceModule(AudioOptions(captureMs = 20, delayMs = 1000), speech, metrics) }
        val ws = createClient { install(ClientWebSockets) }
        for (size in listOf(2, 640)) {
            ws.webSocket("/voice") {
                send(Frame.Binary(true, Wire.encode(Message(1, 1u, 0, ByteArray(size)))))
                close()
            }
        }
        withTimeout(3000) { while (metrics.active.get() != 0) delay(5) }
        assertEquals(0, metrics.sentFrames.get())
    }
}
