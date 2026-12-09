package ir.hfathi.realtime_voice_sdk.session

import ir.hfathi.sdk.core.models.ClientEvent

data class SampleTranscript(val text: String, val isFinal: Boolean, val isUser: Boolean)

/** In-memory display state only. Never retains audio buffers or writes conversation text to logs. */
data class SampleEvents(
    val received: Long = 0,
    val audioChunks: Long = 0,
    val audioBytes: Long = 0,
    val interruptions: Long = 0,
    val disconnects: Long = 0,
    val userSpeaking: Boolean = false,
    val transcripts: List<SampleTranscript> = emptyList()
) {
    fun receive(event: ClientEvent): SampleEvents {
        val next = copy(received = received + 1)
        return when (event) {
            ClientEvent.UserStartedSpeaking -> next.copy(userSpeaking = true)
            ClientEvent.UserStoppedSpeaking -> next.copy(userSpeaking = false)
            ClientEvent.Interrupted -> next.copy(interruptions = interruptions + 1)
            ClientEvent.Disconnected -> next.copy(disconnects = disconnects + 1, userSpeaking = false)
            is ClientEvent.ServerAudioChunk -> next.copy(audioChunks = audioChunks + 1,
                audioBytes = audioBytes + event.frame.samplesPerChannel * event.frame.channels * 2L)
            is ClientEvent.TranscriptReceived -> {
                val entry = SampleTranscript(event.text.take(MAX_TEXT), event.isFinal, event.isUser)
                val index = transcripts.indexOfLast { it.isUser == event.isUser && !it.isFinal }
                val updated = transcripts.toMutableList()
                if (index >= 0) updated[index] = entry else updated.add(entry)
                next.copy(transcripts = updated.takeLast(MAX_TRANSCRIPTS))
            }
        }
    }

    companion object {
        const val MAX_TRANSCRIPTS = 50
        const val MAX_TEXT = 2_048
    }

    override fun toString(): String = "SampleEvents(received=$received, audioChunks=$audioChunks, audioBytes=$audioBytes)"
}
