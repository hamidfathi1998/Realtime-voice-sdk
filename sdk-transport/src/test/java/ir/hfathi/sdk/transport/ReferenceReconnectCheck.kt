package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Explicit live WSS check; launched separately from deterministic unit tests. */
object ReferenceReconnectCheck {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 2) { "Expected local WSS endpoint and truststore path" }
        require(args[0].startsWith("wss://localhost:")) { "Use the local verified-TLS server" }
        System.setProperty("javax.net.ssl.trustStore", args[1])
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit")
        val opened = LinkedBlockingQueue<Unit>()
        val audio = LinkedBlockingQueue<ProtocolFrame>()
        val heartbeat = LinkedBlockingQueue<ProtocolFrame>()
        val terminal = LinkedBlockingQueue<String>()
        val manager = OkHttpTransportManager()
        manager.addMessageListener(object : TransportListener {
            override fun onConnected() { opened.add(Unit) }
            override fun onFrameReceived(frame: ProtocolFrame) {
                when (frame.frameType) {
                    FrameType.AUDIO_DATA -> audio.add(frame)
                    FrameType.HEARTBEAT -> heartbeat.add(frame)
                    else -> Unit
                }
            }
            override fun onError(error: ErrorFrame) { terminal.add("error:${error.errorCode}") }
            override fun onDisconnected(reason: String) { terminal.add("disconnected") }
        })
        val pcm = ByteArray(640) { it.toByte() }
        fun connected() { check(opened.poll(10, TimeUnit.SECONDS) != null) { "WSS open/recovery failed" } }
        fun exchange() {
            // A data sequence ahead of the automatic probe sequence exercises their independence.
            manager.send(ProtocolFrame(FrameType.AUDIO_DATA, 100u, 0L, pcm)).getOrThrow()
            check(audio.poll(10, TimeUnit.SECONDS)?.payload?.contentEquals(pcm) == true) { "PCM exchange failed" }
            check(heartbeat.poll(10, TimeUnit.SECONDS)?.payload?.size == 8) { "SDK heartbeat echo missing" }
            check(heartbeat.poll(10, TimeUnit.SECONDS)?.payload?.size == 8) { "Second heartbeat echo missing" }
            check(manager.isConnected())
        }
        try {
            manager.connect(WebSocketConfig(args[0], maxReconnectAttempts = 2,
                initialBackoffMs = 20, maxBackoffMs = 40, heartbeatIntervalMs = 500,
                heartbeatTimeoutMs = 500, reconnectJitterRatio = 0.2)).getOrThrow()
            connected(); exchange()
            // The server's second application envelope closes this socket intentionally.
            manager.send(ProtocolFrame(FrameType.CONTROL, 101u, 0L, byteArrayOf(1, 4))).getOrThrow()
            connected(); exchange()
            check(opened.isEmpty()) { "Duplicate open notification" }
            check(terminal.isEmpty()) { "Unexpected failure during real-engine recovery" }
            manager.disconnect().getOrThrow()
            check(terminal.poll() == "disconnected")
            check(!manager.isConnected())
            println("Verified real Netty WSS: 2 opens, 2 exact PCM exchanges, 4 matching SDK heartbeat echoes, remote close/reconnect, no duplicate opens/errors; TLS and hostname verification enabled")
        } finally {
            manager.close()
        }
    }
}
