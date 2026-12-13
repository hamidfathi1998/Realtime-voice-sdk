package ir.hfathi.sdk.protocol


import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SequenceManagerTest {

    @Test
    fun `first sequence number is 1`() {
        assertEquals(1u, SequenceManager().nextSequenceNumber())
    }

    @Test
    fun `sequence numbers increase by one`() {
        val manager = SequenceManager()
        assertEquals(listOf(1u, 2u, 3u, 4u, 5u), List(5) { manager.nextSequenceNumber() })
    }

    @Test
    fun `separate managers have independent counters`() {
        val a = SequenceManager()
        val b = SequenceManager()
        a.nextSequenceNumber()
        a.nextSequenceNumber()
        assertEquals(1u, b.nextSequenceNumber())
    }

    @Test
    fun `validate accepts in-order sequence numbers`() {
        val manager = SequenceManager()
        assertTrue(manager.validate(1u).isSuccess)
        assertTrue(manager.validate(2u).isSuccess)
        assertTrue(manager.validate(3u).isSuccess)
    }

    @Test
    fun `validate rejects duplicate sequence number`() {
        val manager = SequenceManager()
        manager.validate(5u)
        assertTrue(manager.validate(5u).isFailure)
    }

    @Test
    fun `validate rejects older sequence number`() {
        val manager = SequenceManager()
        manager.validate(5u)
        assertTrue(manager.validate(3u).isFailure)
    }

    @Test
    fun `any unsigned value is accepted as the first packet`() {
        listOf(0u, 1u, 0x80000000u, UInt.MAX_VALUE).forEach { first ->
            assertTrue(SequenceManager().validate(first).isSuccess)
        }
    }

    @Test
    fun `forward gaps are accepted and skipped packets become stale`() {
        val manager = SequenceManager()

        assertTrue(manager.validate(5u).isSuccess)
        assertTrue(manager.validate(8u).isSuccess)
        assertIs<IllegalArgumentException>(manager.validate(7u).exceptionOrNull())
        assertTrue(manager.validate(9u).isSuccess)
    }

    @Test
    fun `wrap from max unsigned value through zero is accepted`() {
        val manager = SequenceManager()

        assertTrue(manager.validate(UInt.MAX_VALUE - 1u).isSuccess)
        assertTrue(manager.validate(UInt.MAX_VALUE).isSuccess)
        assertTrue(manager.validate(0u).isSuccess)
        assertTrue(manager.validate(1u).isSuccess)
        assertTrue(manager.validate(UInt.MAX_VALUE).isFailure)
        assertTrue(manager.validate(2u).isSuccess)
    }

    @Test
    fun `forward gap across wrap is accepted`() {
        val manager = SequenceManager()

        assertTrue(manager.validate(UInt.MAX_VALUE - 1u).isSuccess)
        assertTrue(manager.validate(1u).isSuccess)
        assertTrue(manager.validate(0u).isFailure)
    }

    @Test
    fun `maximum unambiguous forward distance is accepted`() {
        val manager = SequenceManager()

        assertTrue(manager.validate(0u).isSuccess)
        assertTrue(manager.validate(0x7FFFFFFFu).isSuccess)
    }

    @Test
    fun `half range and larger jumps are rejected without advancing state`() {
        listOf(0x80000000u, 0x80000001u, UInt.MAX_VALUE).forEach { jump ->
            val manager = SequenceManager()

            assertTrue(manager.validate(0u).isSuccess)
            assertTrue(manager.validate(jump).isFailure)
            assertTrue(manager.validate(1u).isSuccess)
        }
        val reverse = SequenceManager()
        assertTrue(reverse.validate(0x80000000u).isSuccess)
        assertTrue(reverse.validate(0u).isFailure)
        assertTrue(reverse.validate(0x80000001u).isSuccess)
    }

    @Test
    fun `duplicate and stale failures leave the last accepted value unchanged`() {
        val manager = SequenceManager()

        assertTrue(manager.validate(10u).isSuccess)
        assertTrue(manager.validate(10u).isFailure)
        assertTrue(manager.validate(9u).isFailure)
        assertTrue(manager.validate(10u).isFailure)
        assertTrue(manager.validate(11u).isSuccess)
    }

    @Test
    fun `zero is tracked as a real sequence rather than an unset marker`() {
        val manager = SequenceManager()

        assertTrue(manager.validate(0u).isSuccess)
        assertTrue(manager.validate(0u).isFailure)
        assertTrue(manager.validate(1u).isSuccess)
    }

    @Test
    fun `send receive and instance counters are independent`() {
        val first = SequenceManager()
        val second = SequenceManager()

        assertTrue(first.validate(100u).isSuccess)
        assertEquals(1u, first.nextSequenceNumber())
        assertEquals(2u, first.nextSequenceNumber())
        assertTrue(second.validate(1u).isSuccess)
        assertEquals(1u, second.nextSequenceNumber())
        assertTrue(first.validate(101u).isSuccess)
        assertEquals(3u, first.nextSequenceNumber())
        assertTrue(second.validate(2u).isSuccess)
    }

    @Test
    fun `concurrent senders receive unique sequential numbers`() {
        val manager = SequenceManager()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val futures = List(1_000) {
                executor.submit<UInt> { manager.nextSequenceNumber() }
            }
            val actual = futures.map { it.get(10, TimeUnit.SECONDS) }.sorted()

            assertEquals(List(1_000) { (it + 1).toUInt() }, actual)
        } finally {
            executor.shutdownNow()
        }
    }
}
