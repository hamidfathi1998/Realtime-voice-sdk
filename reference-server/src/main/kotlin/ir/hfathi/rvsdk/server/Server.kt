package ir.hfathi.rvsdk.server

import io.ktor.http.ContentType
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.ChannelOverflow
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import ir.hfathi.rvsdk.server.policy.AudioOptions
import ir.hfathi.rvsdk.server.policy.AudioPolicy
import ir.hfathi.rvsdk.server.policy.Message
import ir.hfathi.rvsdk.server.policy.Mode
import ir.hfathi.rvsdk.server.policy.Wire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Framework counters contain sizes/status only, never PCM, headers, tokens or transcripts. */
class Metrics {
    val active = AtomicInteger()
    val receivedFrames = AtomicLong()
    val receivedBytes = AtomicLong()
    val sentFrames = AtomicLong()
    val sentBytes = AtomicLong()
    val errors = AtomicLong()
    fun json(mode: Mode): String = """{"status":"ready","mode":"$mode","format":"pcm16le/16000/mono","active":${active.get()},"receivedFrames":${receivedFrames.get()},"receivedBytes":${receivedBytes.get()},"sentFrames":${sentFrames.get()},"sentBytes":${sentBytes.get()},"errors":${errors.get()}}"""
}

fun Application.referenceModule(options: AudioOptions, reference: ByteArray, metrics: Metrics = Metrics()) {
    val slots = Semaphore(4)
    install(WebSockets) {
        maxFrameSize = Wire.MAX_MESSAGE.toLong()
        pingPeriodMillis = 20_000
        timeoutMillis = 30_000
        channels {
            incoming = bounded(capacity = 8, onOverflow = ChannelOverflow.CLOSE)
            outgoing = bounded(capacity = 1, onOverflow = ChannelOverflow.SUSPEND)
        }
    }
    routing {
        get("/health") { call.respondText(metrics.json(options.mode), ContentType.Application.Json) }
        webSocket("/voice") {
            if (!slots.tryAcquire()) {
                close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Local session limit"))
                return@webSocket
            }
            metrics.active.incrementAndGet()
            val policy = AudioPolicy(options, reference)
            suspend fun emit(message: Message) {
                val bytes = Wire.encode(message)
                outgoing.send(Frame.Binary(true, bytes))
                metrics.sentFrames.incrementAndGet()
                metrics.sentBytes.addAndGet(bytes.size.toLong())
            }
            try {
                while (true) {
                    val now = System.nanoTime()
                    val produced = policy.tick(now)
                    if (produced != null) {
                        emit(produced)
                        continue
                    }
                    val nanos = policy.delayNanos(now)
                    // Cancelling a receive at the playback deadline can discard a frame and
                    // trigger Ktor's close-on-undelivered policy. Select exactly one operation.
                    @OptIn(ExperimentalCoroutinesApi::class)
                    val next = if (nanos == null) incoming.receiveCatching() else select<ChannelResult<Frame>?> {
                        incoming.onReceiveCatching { it }
                        onTimeout((nanos + 999_999L) / 1_000_000L) { null }
                    }
                    if (next == null) continue
                    val frame = next.getOrNull() ?: break
                    require(frame is Frame.Binary) { "Binary messages required" }
                    metrics.receivedFrames.incrementAndGet()
                    metrics.receivedBytes.addAndGet(frame.data.size.toLong())
                    val response = policy.receive(Wire.decode(frame.data), System.nanoTime())
                    if (response != null) emit(response)
                    if (policy.shouldDisconnect) {
                        close(CloseReason(CloseReason.Codes.GOING_AWAY, "Configured test disconnect"))
                        break
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                metrics.errors.incrementAndGet()
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Invalid SDK input or connection failure"))
            } finally {
                policy.close()
                metrics.active.decrementAndGet()
                slots.release()
            }
        }
    }
}

fun tlsServer(
    options: AudioOptions,
    reference: ByteArray,
    keyStore: KeyStore,
    password: CharArray,
    port: Int,
    host: String = "127.0.0.1",
    metrics: Metrics = Metrics()
) = embeddedServer(Netty, configure = {
    sslConnector(keyStore, "rvsdk", { password }, { password }) {
        this.port = port
        this.host = host
    }
}) { referenceModule(options, reference, metrics) }

fun main() {
    val env = System.getenv()
    val options = AudioOptions(
        Mode.valueOf(env.getOrDefault("RVSDK_MODE", "ECHO").uppercase()),
        env.getOrDefault("RVSDK_CAPTURE_MS", "3000").toInt(),
        env.getOrDefault("RVSDK_DELAY_MS", "0").toInt(),
        env.getOrDefault("RVSDK_DISCONNECT_AFTER_FRAMES", "0").toInt()
    )
    val port = env.getOrDefault("RVSDK_PORT", "8443").toInt()
    require(port in 1..65535)
    val password = env.getOrDefault("RVSDK_TLS_PASSWORD", "changeit").toCharArray()
    val keyStore = KeyStore.getInstance("PKCS12")
    Path.of(env.getOrDefault("RVSDK_KEYSTORE", ".local/server.p12")).toFile().inputStream().use {
        keyStore.load(it, password)
    }
    val reference = Thread.currentThread().contextClassLoader.getResourceAsStream("hello.pcm")!!.use {
        it.readNBytes(160_001)
    }
    val server = tlsServer(options, reference, keyStore, password, port, env.getOrDefault("RVSDK_HOST", "127.0.0.1"))
    Runtime.getRuntime().addShutdownHook(Thread { server.stop(500, 2_000) })
    println("RVSDK local audio test; mode=${options.mode}; TLS port=$port; no ASR or AI adapter")
    server.start(wait = true)
}
