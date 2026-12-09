package ir.hfathi.rvsdk.server

import ir.hfathi.rvsdk.server.policy.*
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.*

class PolicyTest {
    private fun message(type: Int, seq: UInt = 1u, bytes: ByteArray = byteArrayOf(0, 1)) = Message(type, seq, -1, bytes)

    @Test fun `both peers consume literal golden vectors`() {
        File(System.getProperty("rvsdk.fixtures"), "golden.txt").readLines().filterNot { it.startsWith("#") }.forEach { row ->
            val p = row.split('|')
            fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val bytes = hex(p[5])
            if (p[1] == "-1") assertFailsWith<IllegalArgumentException> { Wire.decode(bytes) }
            else {
                val decoded = Wire.decode(bytes)
                assertEquals(p[1].toInt(), decoded.type)
                assertEquals(p[2].toUInt(), decoded.sequence)
                assertEquals(p[3].toLong(), decoded.timestamp)
                assertContentEquals(hex(p[4]), decoded.payload)
                assertContentEquals(bytes, Wire.encode(decoded))
            }
        }
    }

    @Test fun `wire rejects all envelope boundaries and preserves maximum payload`() {
        val valid = Wire.encode(message(1))
        listOf(ByteArray(0), ByteArray(20), ByteArray(Wire.MAX_MESSAGE + 1), valid.copyOf(valid.size - 1), valid + 0).forEach {
            assertFailsWith<IllegalArgumentException> { Wire.decode(it) }
        }
        for (type in listOf(0, 6, 255)) {
            assertFailsWith<IllegalArgumentException> { Wire.decode(valid.copyOf().also { it[0] = type.toByte() }) }
            assertFailsWith<IllegalArgumentException> { Wire.encode(message(type)) }
        }
        for (length in listOf(-1, Int.MAX_VALUE, 0)) {
            val invalid = valid.copyOf()
            ByteBuffer.wrap(invalid).order(ByteOrder.LITTLE_ENDIAN).putInt(13, length)
            assertFailsWith<IllegalArgumentException> { Wire.decode(invalid) }
        }
        assertFailsWith<IllegalArgumentException> { Wire.decode(valid.copyOf().also { it[it.lastIndex] = 7 }) }
        assertFailsWith<IllegalArgumentException> { Wire.encode(message(1, bytes = ByteArray(Wire.MAX_PAYLOAD + 1))) }
        val maximum = message(1, UInt.MAX_VALUE, ByteArray(Wire.MAX_PAYLOAD) { it.toByte() })
        val decoded = Wire.decode(Wire.encode(maximum))
        assertEquals(UInt.MAX_VALUE, decoded.sequence)
        assertEquals(-1L, decoded.timestamp)
        assertContentEquals(maximum.payload, decoded.payload)
    }

    @Test fun `sequence stream accepts gaps and wrap but does not advance on rejected input`() {
        val peer = PeerSequence()
        assertTrue(peer.accept(UInt.MAX_VALUE - 1u))
        assertFalse(peer.accept(UInt.MAX_VALUE - 1u))
        assertFalse(peer.accept(UInt.MAX_VALUE - 2u))
        assertFalse(peer.accept(0x7ffffffeu))
        assertTrue(peer.accept(1u))
        assertFalse(peer.accept(UInt.MAX_VALUE))
        assertTrue(peer.accept(8u))
        assertTrue(peer.accept(9u))
    }

    @Test fun `configuration and PCM bounds fail before running a producer`() {
        assertEquals(96_000, AudioOptions().captureBytes)
        AudioOptions(Mode.REFERENCE, 20, 5_000, 100_000)
        AudioOptions(captureMs = 5_000)
        listOf(-1, 0, 19, 5001).forEach { assertFailsWith<IllegalArgumentException> { AudioOptions(captureMs = it) } }
        listOf(-1, 5001).forEach { assertFailsWith<IllegalArgumentException> { AudioOptions(delayMs = it) } }
        listOf(-1, 100001).forEach { assertFailsWith<IllegalArgumentException> { AudioOptions(disconnectAfterFrames = it) } }
        listOf(ByteArray(0), ByteArray(1), ByteArray(160002)).forEach {
            assertFailsWith<IllegalArgumentException> { PcmPacer(it, 0, 0) }
            assertFailsWith<IllegalArgumentException> { AudioPolicy(AudioOptions(), it) }
        }
        listOf(-1, 5001).forEach { assertFailsWith<IllegalArgumentException> { PcmPacer(ByteArray(2), 0, it) } }
        PcmPacer(ByteArray(160000), 0, 5000).close()
        AudioPolicy(AudioOptions(), ByteArray(160000)).close()
    }

    @Test fun `pacer preserves PCM ownership and never bursts to catch up after a late send`() {
        val source = ByteArray(1282) { it.toByte() }
        val expected = source.copyOf()
        val pacer = PcmPacer(source, -100, 1)
        source.fill(0)
        assertNull(pacer.take(-100))
        assertEquals(1_000_000L, pacer.delayNanos(-100))
        val first = pacer.take(999900)!!
        assertEquals(640, first.size)
        assertEquals(20_000_000L, pacer.delayNanos(999900))
        assertNull(pacer.take(999901))
        val second = pacer.take(100_000_000)!!
        assertEquals(20_000_000L, pacer.delayNanos(100_000_000))
        val last = pacer.take(120_000_000)!!
        assertEquals(2, last.size)
        assertEquals(62_500L, pacer.delayNanos(120_000_000))
        assertNull(pacer.take(120_062_500))
        assertContentEquals(expected, first + second + last)
        pacer.close()
        val wrap = PcmPacer(byteArrayOf(0, 1), Long.MAX_VALUE - 10, 0)
        assertEquals(2, wrap.take(Long.MAX_VALUE - 10)!!.size)
        assertEquals(62_500, wrap.delayNanos(Long.MAX_VALUE - 10))
        assertEquals(0, wrap.delayNanos(Long.MIN_VALUE + 100_000))
        wrap.close()
    }

    @Test fun `echo captures one bounded segment and ignores microphone input during playback and afterward`() {
        val policy = AudioPolicy(AudioOptions(captureMs = 40), ByteArray(2))
        assertNull(policy.tick(0))
        assertNull(policy.delayNanos(0))
        val first = ByteArray(640) { 1 }
        val second = ByteArray(1000) { 2 }
        assertNull(policy.receive(message(1, 1u, first), 0))
        assertNull(policy.delayNanos(0))
        assertNull(policy.receive(message(1, 2u, second), 0))
        first.fill(7)
        second.fill(7)
        assertEquals(0, policy.delayNanos(0))
        assertEquals(1u, policy.tick(0)!!.sequence)
        assertNull(policy.tick(1))
        policy.receive(message(1, 3u, ByteArray(640) { 9 }), 1)
        val tail = policy.tick(20_000_000)!!
        assertContentEquals(ByteArray(640) { 2 }, tail.payload)
        assertEquals(2u, tail.sequence)
        val ended = policy.tick(40_000_000)!!
        assertContentEquals(byteArrayOf(1, 5), ended.payload)
        assertEquals(3u, ended.sequence)
        assertNull(policy.tick(40_000_001))
        assertNull(policy.delayNanos(40_000_001))
        policy.receive(message(1, 4u), 50_000_000)
        assertNull(policy.tick(100_000_000))
        assertFalse(policy.shouldDisconnect)
        policy.close()
    }

    @Test fun `reference waits for valid capture and shares the outgoing sequence with heartbeat and end`() {
        val reference = byteArrayOf(1, 2)
        val policy = AudioPolicy(AudioOptions(Mode.REFERENCE, delayMs = 1), reference, UInt.MAX_VALUE)
        reference.fill(0)
        assertNull(policy.receive(message(4, bytes = ByteArray(0)), 0))
        assertNull(policy.tick(0))
        val heartbeat = policy.receive(message(3, 2u, byteArrayOf(4, 5)), 0)!!
        assertEquals(3, heartbeat.type)
        assertEquals(UInt.MAX_VALUE, heartbeat.sequence)
        assertContentEquals(byteArrayOf(4, 5), heartbeat.payload)
        policy.receive(message(1, 3u), 0)
        assertNull(policy.tick(0))
        assertNull(policy.receive(message(1, 3u), 0))
        val audio = policy.tick(1_000_000)!!
        assertEquals(0u, audio.sequence)
        assertContentEquals(byteArrayOf(1, 2), audio.payload)
        assertContentEquals(byteArrayOf(1, 5), policy.tick(1_062_500)!!.payload)
        policy.close()
    }

    @Test fun `interrupt cancels capture delayed playback and active playback without restarting it`() {
        for (active in 0..2) {
            val policy = AudioPolicy(AudioOptions(captureMs = 20, delayMs = 1), ByteArray(2))
            policy.receive(message(1, 1u, if (active == 0) ByteArray(2) else ByteArray(640)), 0)
            if (active == 2) assertNotNull(policy.tick(1_000_000))
            val stopped = policy.receive(message(2, 2u, byteArrayOf(1, 4)), 1_000_001)!!
            assertContentEquals(byteArrayOf(1, 5), stopped.payload)
            assertNull(policy.tick(1_000_000_000))
            assertNull(policy.delayNanos(1_000_000_000))
            assertNull(policy.receive(message(2, 2u, byteArrayOf(1, 4)), 1_000_000_000))
            assertNotNull(policy.receive(message(2, 3u, byteArrayOf(1, 4)), 1_000_000_001))
            policy.receive(message(1, 4u, ByteArray(640)), 2_000_000_000)
            assertNull(policy.tick(2_000_000_000))
            policy.close()
            policy.close()
            assertFailsWith<IllegalStateException> { policy.receive(message(1, 5u), 0) }
        }
        AudioPolicy(AudioOptions(), ByteArray(2)).close()
    }

    @Test fun `invalid controls and PCM cannot consume a sequence or fabricate progress`() {
        val policy = AudioPolicy(AudioOptions(), ByteArray(2))
        for (payload in listOf(ByteArray(0), ByteArray(1), ByteArray(Wire.MAX_PAYLOAD + 2))) {
            assertFailsWith<IllegalArgumentException> { policy.receive(message(1, bytes = payload), 0) }
        }
        for (payload in listOf(ByteArray(0), byteArrayOf(1), byteArrayOf(2, 4), byteArrayOf(1, 3), byteArrayOf(1, 4, 0))) {
            assertFailsWith<IllegalArgumentException> { policy.receive(message(2, bytes = payload), 0) }
        }
        for (type in listOf(0, 5, 6)) assertFailsWith<IllegalArgumentException> { policy.receive(message(type), 0) }
        assertNotNull(policy.receive(message(3), 0))
        assertNull(policy.delayNanos(0))
        policy.close()
    }

    @Test fun `controlled disconnect counts only accepted envelopes`() {
        val policy = AudioPolicy(AudioOptions(disconnectAfterFrames = 2), ByteArray(2))
        assertFalse(policy.shouldDisconnect)
        policy.receive(message(4), 0)
        assertFalse(policy.shouldDisconnect)
        policy.receive(message(4), 0)
        assertFalse(policy.shouldDisconnect)
        policy.receive(message(4, 2u), 0)
        assertTrue(policy.shouldDisconnect)
        policy.close()
    }

    @Test fun `heartbeat probes bypass the application sequence and never consume disconnect budget`() {
        val policy = AudioPolicy(AudioOptions(disconnectAfterFrames = 2), ByteArray(2))
        policy.receive(message(4, 100u), 0)
        for (sequence in listOf(0u, 0u, UInt.MAX_VALUE)) {
            val id = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
            val response = policy.receive(message(3, sequence, id), 0)!!
            assertContentEquals(id, response.payload)
            id.fill(0)
            assertEquals(7, response.payload.last().toInt())
            assertFalse(policy.shouldDisconnect)
        }
        policy.receive(message(4, 101u), 0)
        assertTrue(policy.shouldDisconnect)
        policy.close()
    }
}
