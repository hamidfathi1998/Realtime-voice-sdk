package ir.hfathi.sdk.protocol

import org.junit.jupiter.api.Test
import java.io.File
import kotlin.test.*

class ReferenceProtocolConformanceTest {
    @Test fun `Android and the Kotlin reference server consume the same golden vectors`() {
        File(System.getProperty("rvsdk.fixtures"), "golden.txt").readLines().filterNot { it.startsWith("#") }.forEach { row ->
            val fields = row.split('|')
            fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val bytes = hex(fields[5])
            val result = ProtocolFrame.fromBytes(bytes)
            if (fields[1] == "-1") assertTrue(result.isFailure)
            else {
                val frame = result.getOrThrow()
                assertEquals(fields[1].toInt(), frame.frameType.id.toInt())
                assertEquals(fields[2].toUInt(), frame.sequenceNumber)
                assertEquals(fields[3].toLong(), frame.timestamp)
                assertContentEquals(hex(fields[4]), frame.payload)
                assertContentEquals(bytes, frame.toBytes())
            }
        }
    }
}
