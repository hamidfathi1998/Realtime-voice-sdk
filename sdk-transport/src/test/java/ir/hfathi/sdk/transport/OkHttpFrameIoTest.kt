package ir.hfathi.sdk.transport

import ir.hfathi.sdk.protocol.ErrorCode
import ir.hfathi.sdk.protocol.ErrorFrame
import ir.hfathi.sdk.protocol.FrameType
import ir.hfathi.sdk.protocol.ProtocolFrame
import okhttp3.Request
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OkHttpFrameIoTest {
    private val config = WebSocketConfig("ws://localhost/session", useSSL = false, maxReconnectAttempts = 0)
    private val frame = ProtocolFrame(FrameType.AUDIO_DATA, UInt.MAX_VALUE, Long.MAX_VALUE, byteArrayOf(0, 1, -1))

    private class Connection : TransportConnection {
        val sent = mutableListOf<ByteArray>()
        var accepted = true
        var failure: Exception? = null
        var closes = 0

        override fun send(bytes: ByteArray): Boolean {
            sent += bytes.copyOf()
            failure?.let { throw it }
            return accepted
        }

        override fun close() { closes++ }
    }

    private class Factory : ConnectionFactory {
        val events = mutableListOf<ConnectionEvents>()
        val connections = mutableListOf<Connection>()
        var beforeReturn: (ConnectionEvents) -> Unit = {}

        override fun open(config: WebSocketConfig, request: Request, events: ConnectionEvents): TransportConnection {
            this.events += events
            return Connection().also {
                connections += it
                beforeReturn(events)
            }
        }
    }

    private class Probe : TransportListener {
        val events = mutableListOf<String>()
        val frames = mutableListOf<ProtocolFrame>()
        val errors = mutableListOf<ErrorFrame>()
        var connected: () -> Unit = {}
        var received: () -> Unit = {}
        var failed: () -> Unit = {}
        var disconnected: () -> Unit = {}

        override fun onConnected() {
            events += "connected"
            connected()
        }

        override fun onFrameReceived(frame: ProtocolFrame) {
            frames += frame
            events += "frame:${frame.sequenceNumber}"
            received()
        }

        override fun onError(error: ErrorFrame) {
            errors += error
            events += "error:${error.errorCode}"
            failed()
        }

        override fun onDisconnected(reason: String) {
            events += "disconnected:$reason"
            disconnected()
        }
    }

    private inner class Fixture {
        val factory = Factory()
        val manager = OkHttpTransportManager(factory)
        val probe = Probe().also { manager.addMessageListener(it) }
        val events get() = factory.events.last()
        val connection get() = factory.connections.last()

        fun open() {
            assertTrue(manager.connect(config).isSuccess)
            events.onOpen()
        }
    }

    @Test
    fun `send rejects initial handshake and closed states without transmitting or error callbacks`() {
        val f = Fixture()
        assertIs<IllegalStateException>(f.manager.send(frame).exceptionOrNull())
        f.manager.connect(config)
        assertFalse(f.manager.isConnected())
        assertIs<IllegalStateException>(f.manager.send(frame).exceptionOrNull())
        assertTrue(f.connection.sent.isEmpty())
        f.events.onOpen()
        assertTrue(f.manager.send(frame).isSuccess)
        f.manager.disconnect()
        assertIs<IllegalStateException>(f.manager.send(frame).exceptionOrNull())
        assertEquals(1, f.connection.sent.size)
        assertTrue(f.probe.errors.isEmpty())
    }

    @Test
    fun `send encodes each frame type as one exact binary message in call order`() {
        val f = Fixture()
        f.open()
        val frames = FrameType.entries.mapIndexed { index, type ->
            frame.copy(frameType = type, sequenceNumber = index.toUInt())
        } + listOf(
            ProtocolFrame(FrameType.HEARTBEAT, 0u, Long.MIN_VALUE, byteArrayOf()),
            ProtocolFrame(FrameType.AUDIO_DATA, UInt.MAX_VALUE, 0, ByteArray(65_536) { it.toByte() })
        )
        frames.forEach { assertTrue(f.manager.send(it).isSuccess) }
        assertEquals(frames.size, f.connection.sent.size)
        frames.zip(f.connection.sent).forEach { (expected, bytes) -> assertContentEquals(expected.toBytes(), bytes) }
        assertEquals(listOf("connected"), f.probe.events)
        f.manager.disconnect()
    }

    @Test
    fun `binary messages decode exact protocol fields for every type including empty payloads`() {
        val f = Fixture()
        f.open()
        val frames = FrameType.entries.map { frame.copy(frameType = it) } +
            ProtocolFrame(FrameType.HEARTBEAT, 0u, Long.MIN_VALUE, byteArrayOf())
        frames.forEach { f.events.onBinaryMessage(it.toBytes()) }
        assertEquals(frames.size, f.probe.frames.size)
        frames.zip(f.probe.frames).forEach { (expected, actual) ->
            assertEquals(expected.frameType, actual.frameType)
            assertEquals(expected.sequenceNumber, actual.sequenceNumber)
            assertEquals(expected.timestamp, actual.timestamp)
            assertEquals(expected.checksum, actual.checksum)
            assertContentEquals(expected.payload, actual.payload)
        }
        assertEquals(listOf("connected") + frames.map { "frame:${it.sequenceNumber}" }, f.probe.events)
        f.manager.disconnect()
        assertEquals("disconnected:Client disconnected", f.probe.events.last())
    }

    @Test
    fun `malformed headers lengths checksums and combined frames report errors then allow a valid frame`() {
        val f = Fixture()
        f.open()
        val bytes = frame.toBytes()
        fun length(value: Int) = bytes.copyOf().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(13, value)
        }
        val malformed = listOf(
            byteArrayOf(), bytes.copyOf(20), bytes.copyOf().also { it[0] = 127 },
            length(-1), length(Int.MAX_VALUE), length(0), bytes.copyOf(bytes.size - 1),
            bytes + byteArrayOf(0), bytes + bytes, bytes.copyOf().also { it[it.lastIndex] = 5 },
            bytes.copyOf().also { it[17] = (it[17].toInt() xor 1).toByte() }
        )
        malformed.forEach { f.events.onBinaryMessage(it) }
        assertTrue(f.manager.isConnected())
        assertEquals(0, f.connection.closes)
        assertTrue(f.probe.frames.isEmpty())
        assertEquals(malformed.size, f.probe.errors.size)
        f.probe.errors.forEach {
            assertEquals(ErrorCode.INVALID_FRAME, it.errorCode)
            assertEquals("Invalid WebSocket protocol frame", it.message)
        }
        f.events.onBinaryMessage(bytes)
        assertContentEquals(frame.payload, f.probe.frames.single().payload)
        f.manager.disconnect()
    }

    @Test
    fun `text messages are nonterminal invalid-frame errors`() {
        val f = Fixture()
        f.open()
        f.events.onTextMessage()
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(listOf("connected", "error:INVALID_FRAME", "frame:${UInt.MAX_VALUE}"), f.probe.events)
        assertTrue(f.manager.isConnected())
        f.manager.disconnect()
    }

    @Test
    fun `binary and text callbacks before open and after remote or local close are ignored`() {
        listOf(false, true).forEach { remote ->
            val f = Fixture()
            f.manager.connect(config)
            f.events.onBinaryMessage(frame.toBytes())
            f.events.onTextMessage()
            assertTrue(f.probe.events.isEmpty())
            f.events.onOpen()
            if (remote) f.events.onClosed("remote") else f.manager.disconnect()
            val expected = f.probe.events.toList()
            f.events.onBinaryMessage(frame.toBytes())
            f.events.onBinaryMessage(byteArrayOf())
            f.events.onTextMessage()
            assertEquals(expected, f.probe.events)
            assertFalse(f.manager.isConnected())
            assertEquals(1, f.connection.closes)
        }
    }

    @Test
    fun `old attempt messages and failures cannot reach listeners on a newer connection`() {
        val f = Fixture()
        f.open()
        val old = f.events
        f.manager.disconnect()
        val next = Probe().also { f.manager.addMessageListener(it) }
        f.open()
        old.onBinaryMessage(frame.toBytes())
        old.onBinaryMessage(byteArrayOf())
        old.onTextMessage()
        old.onOpen()
        old.onFailure(IOException(), null)
        old.onClosed("late close")
        assertEquals(listOf("connected"), next.events)
        assertTrue(f.manager.isConnected())
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(1, next.frames.size)
        f.manager.disconnect()
    }

    @Test
    fun `queue rejection returns failure emits error before disconnect and clears listeners`() {
        val f = Fixture()
        f.open()
        f.connection.accepted = false
        assertIs<IOException>(f.manager.send(frame).exceptionOrNull())
        assertFalse(f.manager.isConnected())
        assertEquals(1, f.connection.closes)
        assertEquals(listOf("connected", "error:TRANSPORT_ERROR", "disconnected:Frame transmission failed"), f.probe.events)
        f.events.onBinaryMessage(frame.toBytes())
        f.events.onFailure(IOException(), null)
        f.open()
        assertEquals(3, f.probe.events.size)
        f.manager.disconnect()
    }

    @Test
    fun `thrown send errors preserve result cause sanitize callbacks and release resources`() {
        listOf(IOException("secret payload"), SocketTimeoutException("secret timeout")).forEach { failure ->
            val f = Fixture()
            f.open()
            f.connection.failure = failure
            assertSame(failure, f.manager.send(frame).exceptionOrNull())
            val expected = if (failure is SocketTimeoutException) ErrorCode.TIMEOUT else ErrorCode.TRANSPORT_ERROR
            assertEquals(expected, f.probe.errors.single().errorCode)
            assertFalse(f.probe.errors.single().message.contains("secret"))
            assertEquals("disconnected:Frame transmission failed", f.probe.events.last())
            assertFalse(f.manager.isConnected())
            assertEquals(1, f.connection.closes)
        }
    }

    @Test
    fun `no listeners and duplicate or missing registrations are harmless`() {
        val f = Fixture()
        f.manager.removeMessageListener(f.probe)
        f.manager.removeMessageListener(f.probe)
        f.open()
        assertTrue(f.manager.send(frame).isSuccess)
        f.events.onBinaryMessage(frame.toBytes())
        f.events.onTextMessage()
        assertTrue(f.probe.events.isEmpty())
        repeat(2) { f.manager.addMessageListener(f.probe) }
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(1, f.probe.frames.size)
        f.manager.removeMessageListener(f.probe)
        f.events.onBinaryMessage(frame.toBytes())
        f.manager.disconnect()
        assertEquals(1, f.probe.events.size)
    }

    @Test
    fun `frame listeners may remove themselves and later listeners and add next-event listeners`() {
        val f = Fixture()
        val later = Probe().also { f.manager.addMessageListener(it) }
        val added = Probe()
        f.probe.received = {
            f.manager.removeMessageListener(f.probe)
            f.manager.removeMessageListener(later)
            f.manager.addMessageListener(added)
        }
        f.open()
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(1, f.probe.frames.size)
        assertTrue(later.frames.isEmpty())
        assertTrue(added.frames.isEmpty())
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(1, f.probe.frames.size)
        assertEquals(1, added.frames.size)
        f.manager.disconnect()
        assertEquals(listOf("connected"), later.events)
    }

    @Test
    fun `malformed-error listeners tolerate removal addition and preserve registration order`() {
        val f = Fixture()
        val later = Probe().also { f.manager.addMessageListener(it) }
        val added = Probe()
        val order = mutableListOf<String>()
        f.probe.failed = {
            order += "first"
            f.manager.removeMessageListener(later)
            f.manager.addMessageListener(added)
        }
        added.failed = { order += "added" }
        f.open()
        f.events.onTextMessage()
        assertEquals(listOf("first"), order)
        assertTrue(later.errors.isEmpty())
        f.events.onBinaryMessage(byteArrayOf())
        assertEquals(listOf("first", "first", "added"), order)
        f.manager.disconnect()
    }

    @Test
    fun `host frame and error exceptions do not prevent subsequent listeners or messages`() {
        val f = Fixture()
        f.probe.received = { error("host frame callback") }
        f.probe.failed = { error("host error callback") }
        val other = Probe().also { f.manager.addMessageListener(it) }
        f.open()
        f.events.onBinaryMessage(frame.toBytes())
        f.events.onTextMessage()
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(listOf("connected", "frame:${UInt.MAX_VALUE}", "error:INVALID_FRAME", "frame:${UInt.MAX_VALUE}"), other.events)
        assertTrue(f.manager.isConnected())
        f.manager.disconnect()
    }

    @Test
    fun `reentrant disconnect stops remaining frame callbacks and all later input`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        f.probe.received = { f.manager.disconnect() }
        f.open()
        f.events.onBinaryMessage(frame.toBytes())
        f.events.onBinaryMessage(frame.toBytes())
        f.events.onTextMessage()
        assertEquals(listOf("connected", "disconnected:Client disconnected"), other.events)
        assertEquals(1, f.probe.frames.size)
        assertFalse(f.manager.isConnected())
    }

    @Test
    fun `reentrant disconnect stops remaining nonterminal error callbacks`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        f.probe.failed = { f.manager.disconnect() }
        f.open()
        f.events.onTextMessage()
        assertEquals(listOf("connected", "disconnected:Client disconnected"), other.events)
        assertEquals(1, f.probe.errors.size)
    }

    @Test
    fun `reentrant reconnect during a frame callback never dispatches old input to new listeners`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        val next = Probe()
        f.probe.received = {
            f.manager.disconnect()
            f.manager.addMessageListener(next)
            f.open()
        }
        f.open()
        val old = f.events
        old.onBinaryMessage(frame.toBytes())
        assertEquals(listOf("connected"), next.events)
        assertTrue(other.frames.isEmpty())
        old.onTextMessage()
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(1, next.frames.size)
        f.manager.disconnect()
    }

    @Test
    fun `synchronous open permits send from onConnected after the connection has been assigned`() {
        val f = Fixture()
        f.factory.beforeReturn = { it.onOpen() }
        f.probe.connected = { assertTrue(f.manager.send(frame).isSuccess) }
        assertTrue(f.manager.connect(config).isSuccess)
        assertTrue(f.manager.isConnected())
        assertContentEquals(frame.toBytes(), f.connection.sent.single())
        f.manager.disconnect()
    }

    @Test
    fun `synchronous pre-return send and input cannot bypass readiness checks`() {
        val f = Fixture()
        f.factory.beforeReturn = {
            it.onOpen()
            assertFalse(f.manager.isConnected())
            assertIs<IllegalStateException>(f.manager.send(frame).exceptionOrNull())
            it.onBinaryMessage(frame.toBytes())
            it.onTextMessage()
        }
        f.manager.connect(config)
        assertEquals(listOf("connected"), f.probe.events)
        f.events.onOpen()
        assertEquals(listOf("connected"), f.probe.events)
        f.events.onBinaryMessage(frame.toBytes())
        assertEquals(1, f.probe.frames.size)
        f.manager.disconnect()
    }

    @Test
    fun `reconnect from terminal error suppresses remaining old errors and disconnect callbacks`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        val next = Probe()
        f.probe.failed = {
            f.manager.addMessageListener(next)
            f.open()
        }
        f.open()
        f.events.onFailure(IOException(), null)
        assertEquals(listOf("connected", "error:TRANSPORT_ERROR"), f.probe.events)
        assertEquals(listOf("connected"), other.events)
        assertEquals(listOf("connected"), next.events)
        assertTrue(f.manager.isConnected())
        f.manager.disconnect()
    }

    @Test
    fun `reconnect from terminal disconnect suppresses remaining old disconnect callbacks`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        val next = Probe()
        f.probe.disconnected = {
            f.manager.addMessageListener(next)
            f.open()
        }
        f.open()
        f.events.onClosed("remote")
        assertEquals(listOf("connected", "disconnected:remote"), f.probe.events)
        assertEquals(listOf("connected"), other.events)
        assertEquals(listOf("connected"), next.events)
        f.manager.disconnect()
    }

    @Test
    fun `old terminal callbacks stay suppressed even when the newer attempt terminates synchronously`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        val next = Probe()
        f.probe.failed = {
            f.factory.beforeReturn = { it.onClosed("new early close") }
            f.manager.addMessageListener(next)
            assertTrue(f.manager.connect(config).isSuccess)
        }
        f.open()
        f.events.onFailure(IOException(), null)
        assertEquals(listOf("connected", "error:TRANSPORT_ERROR"), f.probe.events)
        assertEquals(listOf("connected"), other.events)
        assertEquals(listOf("disconnected:new early close"), next.events)
        assertFalse(f.manager.isConnected())
        assertEquals(listOf(1, 1), f.factory.connections.map { it.closes })
    }

    @Test
    fun `terminal snapshot permits listener mutations without leaking registrations into reconnect`() {
        val f = Fixture()
        val other = Probe().also { f.manager.addMessageListener(it) }
        val added = Probe()
        f.probe.failed = {
            f.manager.removeMessageListener(f.probe)
            f.manager.removeMessageListener(other)
            f.manager.addMessageListener(added)
        }
        f.open()
        f.events.onFailure(IOException(), null)
        assertEquals(listOf("connected", "error:TRANSPORT_ERROR", "disconnected:Connection failed"), other.events)
        f.open()
        assertEquals(listOf("connected"), added.events)
        assertEquals(3, other.events.size)
        f.manager.disconnect()
    }

    @Test
    fun `cross-thread disconnect serializes with dispatch and suppresses callbacks after it returns`() {
        val f = Fixture()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val disconnectStarted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        f.probe.received = {
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        try {
            f.open()
            val events = f.events
            val receive = executor.submit { events.onBinaryMessage(frame.toBytes()) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val disconnect = executor.submit {
                disconnectStarted.countDown()
                assertTrue(f.manager.disconnect().isSuccess)
            }
            assertTrue(disconnectStarted.await(5, TimeUnit.SECONDS))
            release.countDown()
            receive.get(5, TimeUnit.SECONDS)
            disconnect.get(5, TimeUnit.SECONDS)
            events.onBinaryMessage(frame.toBytes())
            events.onTextMessage()
            assertEquals(listOf("connected", "frame:${UInt.MAX_VALUE}", "disconnected:Client disconnected"), f.probe.events)
            assertFalse(f.manager.isConnected())
        } finally {
            release.countDown()
            executor.shutdownNow()
            f.manager.disconnect()
        }
    }
}
