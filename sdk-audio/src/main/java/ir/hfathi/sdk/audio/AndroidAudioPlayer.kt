package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.VoiceError
import java.util.ArrayDeque

/**
 * One bounded FIFO and one worker. Writes enqueue complete, owned PCM frames or
 * fail without accepting any samples. Native writes are nonblocking and serialized
 * with lifecycle calls. A broken adapter that blocks can block those calls too.
 */
class AndroidAudioPlayer internal constructor(
    private val config: PlaybackConfig,
    private val factory: AudioTrackFactory,
    private val bufferCapacityBytes: Int,
    private val newThread: (Runnable) -> Thread,
    private val shutdownTimeoutMs: Long,
    private val nanoTime: () -> Long = System::nanoTime
) : AudioPlayer, AutoCloseable {
    constructor(
        config: PlaybackConfig = PlaybackConfig(),
        factory: AudioTrackFactory = AudioTrackFactory(),
        bufferCapacityBytes: Int = AudioFrame.MAX_PAYLOAD_BYTES
    ) : this(config, factory, bufferCapacityBytes,
        { Thread(it, "RVSDK-audio-playback").apply { isDaemon = true } }, 1_000)

    init {
        require(bufferCapacityBytes in 1..PlaybackConfig.MAX_BUFFER_SIZE_BYTES) { "Invalid playback queue capacity" }
        require(bufferCapacityBytes % (AudioFrame.BYTES_PER_SAMPLE * config.channelCount) == 0) {
            "Playback queue capacity must contain complete channel frames"
        }
        require(shutdownTimeoutMs > 0) { "Shutdown timeout must be positive" }
    }

    private enum class State { IDLE, PLAYING, PAUSED, STOPPING }
    private class Playback(val track: AudioTrackAdapter) {
        lateinit var thread: Thread
        val queue = ArrayDeque<ShortArray>()
        var offset = 0
        var queuedSamples = 0
        var cancelled = false
        var failure: Throwable? = null
    }

    private val lock = Object()
    private var state = State.IDLE
    private var playback: Playback? = null
    private var error: Throwable? = null
    val lastError: Throwable? get() = synchronized(lock) { error }
    private val statistics = PlaybackStatistics(config.sampleRate, config.channelCount)
    private var telemetryError: Throwable? = null
    val lastTelemetryError: Throwable? get() = synchronized(lock) { telemetryError }
    private val volume = PlaybackVolumeState()

    override fun getVolume(): Float = synchronized(lock) { volume.volume }
    override fun isMuted(): Boolean = synchronized(lock) { volume.muted }
    override fun setVolume(volume: Float): Result<Unit> = synchronized(lock) {
        if (state == State.STOPPING) return invalid("Playback is stopping")
        runCatching { this.volume.setVolume(volume, playback?.track) }
    }
    override fun setMuted(muted: Boolean): Result<Unit> = synchronized(lock) {
        if (state == State.STOPPING) return invalid("Playback is stopping")
        runCatching { volume.setMuted(muted, playback?.track) }
    }

    override fun getMetrics(): PlaybackMetrics = synchronized(lock) {
        playback?.let { refreshTelemetry(it) }
        statistics.snapshot()
    }

    private fun refreshTelemetry(run: Playback) {
        val provider = run.track as? PlaybackTelemetryProvider
        if (provider == null) {
            statistics.unavailable()
            return
        }
        try {
            statistics.observe(provider.playbackTelemetry(), run.queuedSamples)
            telemetryError = null
        } catch (failure: Exception) {
            telemetryError = failure
            statistics.unavailable()
        }
    }

    override fun start(): Result<Unit> = synchronized(lock) {
        if (state != State.IDLE) return invalid("start requires a stopped player")
        error = null
        telemetryError = null
        statistics.reset()
        val track = factory.create(config).getOrElse { error = it; return Result.failure(it) }
        val run = Playback(track)
        try {
            run.thread = newThread(Runnable { playbackLoop(run) })
            volume.apply(track)
            track.play()
            playback = run
            state = State.PLAYING
            run.thread.start()
        } catch (failure: Exception) {
            fail(run, failure)
            cleanup(run)
            playback = null
            state = State.IDLE
            return Result.failure(run.failure!!)
        }
        Result.success(Unit)
    }

    override fun pause(): Result<Unit> = transition(State.PLAYING, State.PAUSED) { it.pause() }
    override fun resume(): Result<Unit> = transition(State.PAUSED, State.PLAYING) { it.play() }

    private fun transition(required: State, next: State, action: (AudioTrackAdapter) -> Unit): Result<Unit> {
        val failed = synchronized(lock) {
            if (state != required) return invalid("Invalid playback transition")
            val run = playback!!
            try {
                action(run.track)
                state = next
                statistics.resetTiming()
                lock.notifyAll()
                return Result.success(Unit)
            } catch (failure: Exception) {
                fail(run, failure)
                cancel(run)
                run
            }
        }
        return await(failed)
    }

    override fun write(frame: AudioFrame): Result<Unit> = synchronized(lock) {
        if (state != State.PLAYING) return invalid("write requires a playing player")
        if (frame.sampleRate != config.sampleRate || frame.channels != config.channelCount) {
            return Result.failure(IllegalArgumentException("PCM format does not match playback config"))
        }
        val run = playback!!
        val samples = frame.toSamples()
        if (samples.size > bufferCapacityBytes / AudioFrame.BYTES_PER_SAMPLE - run.queuedSamples) {
            return invalid("Playback buffer is full; retry later or use smaller frames")
        }
        run.queue.addLast(samples)
        run.queuedSamples += samples.size
        lock.notifyAll()
        Result.success(Unit)
    }

    override fun stop(): Result<Unit> {
        val run = synchronized(lock) {
            val current = playback ?: return Result.success(Unit)
            cancel(current)
            current
        }
        return await(run)
    }

    private fun cancel(run: Playback) {
        state = State.STOPPING
        run.cancelled = true
        run.queue.clear()
        run.queuedSamples = 0
        run.thread.interrupt()
        lock.notifyAll()
    }

    private fun await(run: Playback): Result<Unit> {
        if (Thread.currentThread() !== run.thread) {
            try {
                run.thread.join(shutdownTimeoutMs)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return Result.failure(VoiceError.AudioHardware("Interrupted waiting for playback shutdown", interrupted))
            }
            if (run.thread.isAlive) return Result.failure(VoiceError.AudioHardware("Playback shutdown timed out"))
        }
        return synchronized(lock) {
            val failure = run.failure
            if (failure == null) Result.success(Unit) else Result.failure(failure)
        }
    }

    private fun playbackLoop(run: Playback) {
        try {
            while (true) {
                synchronized(lock) {
                    while (!run.cancelled && (state == State.PAUSED || run.queue.isEmpty())) lock.wait()
                    if (run.cancelled) return
                    val samples = run.queue.first
                    val count = run.track.write(samples, run.offset, samples.size - run.offset)
                    if (!run.cancelled) {
                        check(count in 0..(samples.size - run.offset)) { "Invalid AudioTrack write result: $count" }
                        if (count == 0) lock.wait(10)
                        else {
                            statistics.written(count, nanoTime())
                            run.queuedSamples -= count
                            run.offset += count
                            if (run.offset == samples.size) {
                                run.queue.removeFirst()
                                run.offset = 0
                            }
                        }
                    }
                }
            }
        } catch (failure: Exception) {
            synchronized(lock) { if (!run.cancelled) fail(run, failure) }
        } finally {
            synchronized(lock) {
                run.queue.clear()
                run.queuedSamples = 0
                cleanup(run)
                state = State.IDLE
                playback = null
            }
        }
    }

    private fun cleanup(run: Playback) {
        refreshTelemetry(run)
        try { run.track.stop() } catch (failure: Exception) { fail(run, failure) }
        try { run.track.flush() } catch (failure: Exception) { fail(run, failure) }
        try { run.track.release() } catch (failure: Exception) { fail(run, failure) }
        error = run.failure
    }

    private fun fail(run: Playback, cause: Exception) {
        val existing = run.failure
        if (existing == null) run.failure = VoiceError.AudioHardware("Audio playback failed", cause)
        else existing.addSuppressed(cause)
    }

    private fun invalid(message: String): Result<Unit> = Result.failure(IllegalStateException(message))
    override fun isPlaying(): Boolean = synchronized(lock) { state == State.PLAYING }
    override fun close() = stop().getOrThrow()
}
