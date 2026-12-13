package ir.hfathi.sdk.audio

import ir.hfathi.sdk.core.models.VoiceError

/**
 * A restartable PCM16 recorder. The host owns RECORD_AUDIO consent. At most one
 * capture thread/handle exists. Pause stops and releases that handle; resume opens
 * a fresh one. No queued audio or native resources survive a successful stop.
 *
 * Blocking reads must return promptly when the adapter is stopped/interrupted.
 * A broken adapter cannot be forcibly killed: a bounded shutdown fails rather than
 * releasing a handle still being read or starting a second capture thread.
 * Frames are delivered synchronously on the capture thread. Listeners must be
 * short/nonblocking. Stop and listener removal wait for an in-progress callback;
 * neither allows a new callback after returning. No unbounded dispatch queue.
 */
class AndroidAudioRecorder internal constructor(
    private val config: RecordingConfig,
    private val factory: AudioRecordFactory,
    private val newThread: (Runnable) -> Thread,
    private val shutdownTimeoutMs: Long,
    private val nanoTime: () -> Long = System::nanoTime
) : AudioRecorder, AutoCloseable {
    constructor(
        config: RecordingConfig = RecordingConfig(),
        factory: AudioRecordFactory = AudioRecordFactory()
    ) : this(config, factory, { task ->
        Thread(task, "RVSDK-audio-capture").apply { isDaemon = true }
    }, 1_000)

    init {
        require(shutdownTimeoutMs > 0) { "Shutdown timeout must be positive" }
    }

    private enum class State { IDLE, RECORDING, PAUSED, STOPPING }
    private class Capture(val record: AudioRecordAdapter) {
        lateinit var thread: Thread
        var cancelled = false
        var running = false
        var nextState = State.IDLE
        var failure: Throwable? = null
        var timestampNs = 0L
        var channelFrames = 0L
        var pending = 0
    }

    private val lock = Object()
    private var state = State.IDLE
    private var capture: Capture? = null
    private var error: Throwable? = null
    private var listener: AudioFrameListener? = null
    private val statistics = RecordingStatistics(config.sampleRate)

    /** Latest allocation/capture/cleanup failure; cleared on the next start/resume. */
    val lastError: Throwable? get() = synchronized(lock) { error }

    override fun start(): Result<Unit> = synchronized(lock) {
        if (state != State.IDLE) return invalid("start requires a stopped recorder")
        statistics.reset()
        begin()
    }

    override fun resume(): Result<Unit> = synchronized(lock) {
        if (state != State.PAUSED) return invalid("resume requires a paused recorder")
        begin()
    }

    // Called under lock. Publish the worker only after native capture has started.
    private fun begin(): Result<Unit> {
        error = null
        val record = factory.create(config).getOrElse {
            error = it
            return Result.failure(it)
        }
        val run = Capture(record)
        try {
            run.thread = newThread(Runnable { captureLoop(run) })
            run.running = true // Even a partially failed native start needs cleanup.
            record.startRecording()
            run.timestampNs = nanoTime()
            capture = run
            state = State.RECORDING
            run.thread.start()
        } catch (failure: Exception) {
            fail(run, failure)
            stopNative(run)
            release(run)
            capture = null
            state = State.IDLE
            error = run.failure
            return Result.failure(run.failure!!)
        }
        return Result.success(Unit)
    }

    override fun pause(): Result<Unit> {
        val run = synchronized(lock) {
            if (state != State.RECORDING) return invalid("pause requires a recording recorder")
            cancel(capture!!, State.PAUSED)
        }
        return await(run)
    }

    override fun stop(): Result<Unit> {
        val run = synchronized(lock) {
            val current = capture
            if (current == null) {
                state = State.IDLE
                listener = null
                return Result.success(Unit)
            }
            cancel(current, State.IDLE)
        }
        return await(run)
    }

    private fun cancel(run: Capture, next: State): Capture {
        state = State.STOPPING
        run.nextState = next
        run.cancelled = true
        if (next == State.IDLE) listener = null
        stopNative(run)
        run.thread.interrupt()
        lock.notifyAll()
        return run
    }

    private fun await(run: Capture): Result<Unit> {
        // Reentrant shutdown on the capture thread must never join itself.
        if (Thread.currentThread() !== run.thread) {
            try {
                run.thread.join(shutdownTimeoutMs)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                return Result.failure(VoiceError.AudioHardware("Interrupted waiting for capture shutdown", interrupted))
            }
            if (run.thread.isAlive) {
                return Result.failure(VoiceError.AudioHardware("Capture shutdown timed out; handle retained until read exits"))
            }
        }
        return synchronized(lock) {
            val failure = run.failure
            if (failure == null) Result.success(Unit) else Result.failure(failure)
        }
    }

    private fun captureLoop(run: Capture) {
        try {
            // Native buffer capacity and delivery chunk limits are independent.
            val samples = ShortArray(minOf(config.bufferSize, AudioFrame.MAX_PAYLOAD_BYTES) / AudioFrame.BYTES_PER_SAMPLE)
            while (synchronized(lock) { !run.cancelled }) {
                val count = run.record.read(samples, run.pending, samples.size - run.pending)
                synchronized(lock) {
                    if (!run.cancelled) {
                        check(count in 0..(samples.size - run.pending)) {
                            "AudioRecord read failed or returned an invalid sample count: $count"
                        }
                        // A nonconforming zero-returning adapter must not spin a CPU.
                        if (count == 0) lock.wait(10)
                        else deliver(run, samples, count)
                    }
                }
            }
        } catch (failure: Exception) {
            synchronized(lock) {
                // Stop/pause may unblock a read with an exception or a negative code.
                if (!run.cancelled) fail(run, failure)
            }
        } finally {
            synchronized(lock) {
                if (run.pending > 0) statistics.drop() // Never combine a partial channel frame across pause/restart.
                stopNative(run)
                release(run)
                error = run.failure
                state = if (run.failure == null) run.nextState else State.IDLE
                if (state == State.IDLE) listener = null
                capture = null
            }
        }
    }

    // Called under lock, so listener replacement/removal and stop form a callback barrier.
    private fun deliver(run: Capture, samples: ShortArray, count: Int) {
        statistics.read(samples, run.pending, count)
        val available = run.pending + count
        val complete = available - available % config.channelCount
        run.pending = available - complete
        if (complete > 0) {
            val frame = AudioFrame.fromSamples(samples.copyOf(complete),
                run.timestampNs + run.channelFrames / config.sampleRate * 1_000_000_000L +
                    run.channelFrames % config.sampleRate * 1_000_000_000L / config.sampleRate,
                config.sampleRate, config.channelCount)
            val channelFrames = complete / config.channelCount
            run.channelFrames += channelFrames
            statistics.complete(channelFrames)
            // Save the unpaired stereo sample before invoking a reentrant callback.
            if (run.pending > 0) samples[0] = samples[complete]
            val target = listener
            if (target == null) statistics.drop()
            else try {
                target.onAudioFrame(frame)
            } catch (_: Exception) {
                statistics.drop() // Consumer failure is not a microphone failure.
            }
        }
    }

    private fun stopNative(run: Capture) {
        if (run.running) {
            run.running = false
            try {
                run.record.stop()
            } catch (failure: Exception) {
                fail(run, failure)
            }
        }
    }

    private fun release(run: Capture) {
        try {
            run.record.release()
        } catch (failure: Exception) {
            fail(run, failure)
        }
    }

    private fun fail(run: Capture, cause: Exception) {
        val existing = run.failure
        if (existing == null) run.failure = VoiceError.AudioHardware("Audio capture failed", cause)
        else existing.addSuppressed(cause)
    }

    private fun invalid(message: String): Result<Unit> = Result.failure(IllegalStateException(message))

    override fun isRecording(): Boolean = synchronized(lock) { state == State.RECORDING }

    override fun setAudioListener(listener: AudioFrameListener?) {
        synchronized(lock) { this.listener = listener }
    }

    override fun getMetrics(): RecordingMetrics = synchronized(lock) { statistics.snapshot() }

    override fun close() = stop().getOrThrow()
}
