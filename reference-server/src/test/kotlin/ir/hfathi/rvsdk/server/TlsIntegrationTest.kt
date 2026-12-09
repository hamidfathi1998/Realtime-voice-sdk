package ir.hfathi.rvsdk.server

import ir.hfathi.rvsdk.server.policy.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString
import org.junit.jupiter.api.Test
import java.io.File
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import kotlin.test.*

class TlsIntegrationTest {
    @Test fun `real Netty TLS engine interoperates with the SDK OkHttp stack and bounds fragmented messages`() = runBlocking {
        val certificate = HeldCertificate.Builder().commonName("RVSDK test").addSubjectAlternativeName("localhost").build()
        val password = "test-only".toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null, password)
            setKeyEntry("rvsdk", certificate.keyPair.private, password, arrayOf(certificate.certificate))
        }
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val metrics = Metrics()
        val server = tlsServer(AudioOptions(captureMs = 20), File(System.getProperty("rvsdk.speech")).readBytes(), store, password, 0, metrics = metrics)
        server.start()
        val port = server.engine.resolvedConnectors().single().port
        val client = OkHttpClient.Builder().sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).build()
        try {
            client.newCall(Request.Builder().url("https://localhost:$port/health").build()).execute().use {
                assertEquals(200, it.code)
                assertTrue(it.body!!.string().contains("pcm16le/16000/mono"))
            }
            assertFailsWith<SSLPeerUnverifiedException> {
                client.newCall(Request.Builder().url("https://127.0.0.1:$port/health").build()).execute().close()
            }
            val opened = CountDownLatch(1)
            val closed = CountDownLatch(1)
            val frames = LinkedBlockingQueue<ByteArray>()
            val failures = LinkedBlockingQueue<Throwable>()
            val socket = client.newWebSocket(Request.Builder().url("wss://localhost:$port/voice").build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { opened.countDown() }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) { frames.add(bytes.toByteArray()) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.countDown() }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { failures.add(t); opened.countDown(); closed.countDown() }
            })
            assertTrue(opened.await(5, TimeUnit.SECONDS))
            assertTrue(failures.isEmpty())
            val pcm = ByteArray(640) { it.toByte() }
            assertTrue(socket.send(ByteString.of(*Wire.encode(Message(1, 1u, 0, pcm)))))
            assertContentEquals(pcm, Wire.decode(assertNotNull(frames.poll(5, TimeUnit.SECONDS))).payload)
            assertContentEquals(byteArrayOf(1, 5), Wire.decode(assertNotNull(frames.poll(5, TimeUnit.SECONDS))).payload)
            socket.close(1000, "Test complete")
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            assertTrue(failures.isEmpty())

            // Raw RFC 6455 continuation frames exercise the real engine's aggregate limit.
            (trust.sslSocketFactory().createSocket("localhost", port) as SSLSocket).use { raw ->
                raw.soTimeout = 5000
                raw.sslParameters = raw.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                raw.startHandshake()
                val input = raw.inputStream
                val output = raw.outputStream
                output.write(("GET /voice HTTP/1.1\r\nHost: localhost:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
                output.flush()
                val header = StringBuilder()
                while (!header.endsWith("\r\n\r\n")) { val b = input.read(); check(b >= 0); header.append(b.toChar()); check(header.length < 8192) }
                assertTrue(header.startsWith("HTTP/1.1 101"))
                fun fragment(opcode: Int, fin: Boolean, data: ByteArray) {
                    output.write((if (fin) 128 else 0) or opcode)
                    if (data.size < 126) output.write(128 or data.size)
                    else { output.write(128 or 126); output.write(data.size ushr 8); output.write(data.size and 255) }
                    output.write(byteArrayOf(1, 2, 3, 4))
                    output.write(ByteArray(data.size) { (data[it].toInt() xor ((it % 4) + 1)).toByte() })
                    output.flush()
                }
                fragment(2, false, ByteArray(40_000))
                fragment(0, true, ByteArray(30_000))
                assertEquals(8, input.read() and 15)
                val size = input.read() and 127
                val payload = input.readNBytes(size)
                assertEquals(1009, ((payload[0].toInt() and 255) shl 8) or (payload[1].toInt() and 255))
            }
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            server.stop(500, 2000)
        }
        assertEquals(0, metrics.active.get())
    }
}
