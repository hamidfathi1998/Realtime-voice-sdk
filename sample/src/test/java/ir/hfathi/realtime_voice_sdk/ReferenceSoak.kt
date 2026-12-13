package ir.hfathi.realtime_voice_sdk

import com.sun.management.UnixOperatingSystemMXBean
import ir.hfathi.realtime_voice_sdk.ReferenceServerCheck.MemoryPlayer
import ir.hfathi.realtime_voice_sdk.ReferenceServerCheck.MemoryRecorder
import ir.hfathi.sdk.client.DefaultRealtimeVoiceClient
import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import ir.hfathi.sdk.transport.OkHttpTransportManager
import ir.hfathi.sdk.transport.TransportListener
import ir.hfathi.sdk.transport.WebSocketConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit.NANOSECONDS
import java.util.concurrent.atomic.AtomicInteger

/** Alternating ECHO and REFERENCE segments with two reusable clients and fixed-size PCM buffers. */
object ReferenceSoak {
    private class Endpoint(url: String, val expected: ByteArray) : TransportListener {
        val transport = OkHttpTransportManager()
        val pending = AtomicInteger()
        val peak = AtomicInteger()
        private val recorder = MemoryRecorder()
        private val player = MemoryPlayer { check(pending.decrementAndGet() >= 0) }
        private val client = DefaultRealtimeVoiceClient(transport, recorder, player, WebSocketConfig(url))

        // Registered before the client, so even a synchronous write has a matching arrival.
        override fun onFrameReceived(frame: ProtocolFrame) {
            if (frame.frameType == FrameType.AUDIO_DATA) peak.accumulateAndGet(pending.incrementAndGet(), ::maxOf)
        }
        override fun onConnected() = Unit
        override fun onDisconnected(reason: String) = Unit
        override fun onError(error: ErrorFrame) = Unit

        suspend fun segment(frames: List<ByteArray>) {
            try {
                transport.addMessageListener(this) // disconnect clears all listeners
                client.startSession()
                for (frame in frames) {
                    client.sendAudio(AudioFrame(frame, sampleRate = 16_000))
                    delay(20)
                }
                withTimeout(10_000) {
                    val state = client.state.first {
                        it is SessionState.Failed || (it == SessionState.Listening && player.size() == expected.size)
                    }
                    check(state == SessionState.Listening) { "Session failed during playback" }
                }
                check(player.bytes().contentEquals(expected)) { "Unexpected returned PCM" }
            } catch (failure: Exception) {
                val error = (client.state.value as? SessionState.Failed)?.error
                println("soak failure: ${error?.message} acceptedBytes=${player.size()} expected=${expected.size}")
                throw failure
            } finally {
                client.stopSession()
            }
            check(client.state.value == SessionState.Idle)
            check(pending.get() == 0) { "Unconsumed PCM after stop" }
            check(!transport.isConnected() && !recorder.isRecording() && !player.isPlaying())
        }
    }

    @JvmStatic fun main(args: Array<String>) = runBlocking {
        System.setProperty("javax.net.ssl.trustStore", args[3])
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit")
        val seconds = args[4].toLong()
        val echo = ByteArray(64_000) { (it * 17).toByte() }
        val frames = List(100) { echo.copyOfRange(it * 640, (it + 1) * 640) }
        val endpoints = listOf(Endpoint(args[0], echo), Endpoint(args[1], File(args[2]).readBytes()))
        val os = ManagementFactory.getOperatingSystemMXBean() as? UnixOperatingSystemMXBean
        val memory = ManagementFactory.getMemoryMXBean()
        val start = System.nanoTime()
        fun elapsed() = NANOSECONDS.toSeconds(System.nanoTime() - start)
        var segments = 0
        var returned = 0L
        fun sample(phase: String) {
            val threads = Thread.getAllStackTraces().keys
            val schedulers = threads.count { it.name == "RVSDK-transport-scheduler" }
            val http = threads.count { it.name.startsWith("OkHttp") }
            val workers = threads.count { it.name.startsWith("DefaultDispatcher-worker-") }
            println("soak $phase seconds=${elapsed()} segments=$segments bytes=$returned " +
                "heapKiB=${memory.heapMemoryUsage.used / 1024} threads=${threads.size} " +
                "schedulers=$schedulers okHttp=$http workers=$workers fds=${os?.openFileDescriptorCount} " +
                "pending=${endpoints.sumOf { it.pending.get() }} peak=${endpoints.maxOf { it.peak.getAndSet(0) }}")
        }
        println("soak runtime=${System.getProperty("java.runtime.version")} duration=$seconds")
        sample("start")
        var next = 60L
        try {
            do {
                val endpoint = endpoints[segments % endpoints.size]
                endpoint.segment(frames)
                returned += endpoint.expected.size
                segments++
                if (segments == 2) sample("warm")
                if (elapsed() >= next) {
                    sample("running")
                    next += 60
                }
            } while (segments < 2 || elapsed() < seconds)
        } finally {
            endpoints.forEach { it.transport.close() }
        }
        sample("disposed")
        delay(5000)
        sample("cooldown")
        check(Thread.getAllStackTraces().keys.none { it.name == "RVSDK-transport-scheduler" })
        if (seconds >= 60) {
            delay(60_000) // Allow idle OkHttp and coroutine workers to retire.
            sample("idle")
        }
    }
}
