package ir.hfathi.realtime_voice_sdk.session

import ir.hfathi.sdk.core.models.AudioFrame
import ir.hfathi.sdk.core.models.ClientEvent
import ir.hfathi.sdk.core.models.SessionState
import ir.hfathi.sdk.core.models.VoiceError
import org.junit.Assert.*
import org.junit.Test

class SampleEventsTest {
    @Test fun `partial transcripts are replaced in speaker order and finals remain distinct`() {
        var events = SampleEvents()
        fun transcript(text: String, final: Boolean, user: Boolean) {
            events = events.receive(ClientEvent.TranscriptReceived(text, final, user))
        }
        transcript("hel", false, true)
        transcript("ans", false, false)
        transcript("hello", false, true)
        transcript("hello", true, true)
        transcript("answer", true, false)
        transcript("hello", true, true) // Equal text can be a genuinely repeated utterance.
        assertEquals(listOf(SampleTranscript("hello", true, true),
            SampleTranscript("answer", true, false), SampleTranscript("hello", true, true)), events.transcripts)
        assertEquals(6L, events.received)
        assertFalse(events.toString().contains("hello"))
    }

    @Test fun `display memory is bounded and previous snapshots are immutable`() {
        var events = SampleEvents()
        repeat(70) { events = events.receive(ClientEvent.TranscriptReceived("$it", true, true)) }
        val before = events
        events = events.receive(ClientEvent.TranscriptReceived("x".repeat(3_000), false, false))
        assertEquals(SampleEvents.MAX_TRANSCRIPTS, events.transcripts.size)
        assertEquals("21", events.transcripts.first().text)
        assertEquals(SampleEvents.MAX_TEXT, events.transcripts.last().text.length)
        assertEquals("69", before.transcripts.last().text)
        events = events.receive(ClientEvent.TranscriptReceived("", true, false))
        assertEquals("", events.transcripts.last().text)
        assertTrue(events.transcripts.last().isFinal)
        assertEquals(SampleEvents.MAX_TRANSCRIPTS, events.transcripts.size)
    }

    @Test fun `all SDK events update safe counters without retaining audio or inventing text`() {
        val audio = ClientEvent.ServerAudioChunk(AudioFrame(ByteArray(640), 0, 16_000))
        var events = SampleEvents().receive(ClientEvent.UserStartedSpeaking)
        assertTrue(events.userSpeaking)
        events = events.receive(audio).receive(audio).receive(ClientEvent.UserStoppedSpeaking)
            .receive(ClientEvent.Interrupted).receive(ClientEvent.UserStartedSpeaking)
            .receive(ClientEvent.Disconnected)
        assertEquals(7L, events.received)
        assertEquals(2L, events.audioChunks)
        assertEquals(1_280L, events.audioBytes)
        assertEquals(1L, events.interruptions)
        assertEquals(1L, events.disconnects)
        assertFalse(events.userSpeaking)
        assertTrue(events.transcripts.isEmpty())
    }

    @Test fun `runtime advice uses error taxonomy and never interpolates private causes`() {
        assertEquals(SampleAdvice.NONE, SampleState().advice)
        val secret = "Synthetic.private-token-and-server-reason"
        val cases = listOf(
            VoiceError.Network(secret) to SampleAdvice.NETWORK,
            VoiceError.Authentication(secret) to SampleAdvice.AUTHENTICATION,
            VoiceError.AudioHardware(secret) to SampleAdvice.AUDIO,
            VoiceError.Protocol(secret) to SampleAdvice.PROTOCOL,
            VoiceError.Unknown(secret) to SampleAdvice.UNKNOWN
        )
        for ((error, expected) in cases) {
            val state = SampleState(session = SessionState.Failed(error))
            assertEquals(expected, state.advice)
            assertFalse(state.toString().contains(secret))
        }
    }
}
