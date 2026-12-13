package ir.hfathi.sdk.transport

import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit

internal fun interface ScheduledHandle {
    fun cancel()
}

internal interface TransportScheduler {
    /** Queue a positive delay; never invoke the task inline. Cancel/shutdown do not throw. */
    fun schedule(delayMs: Long, task: () -> Unit): ScheduledHandle
    fun shutdown()
}

internal class ExecutorTransportScheduler : TransportScheduler {
    private val executor = ScheduledThreadPoolExecutor(1, ThreadFactory { runnable ->
        Thread(runnable, "RVSDK-transport-scheduler").apply { isDaemon = true }
    }).apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(1, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }

    override fun schedule(delayMs: Long, task: () -> Unit): ScheduledHandle {
        val future: ScheduledFuture<*> = executor.schedule(task, delayMs, TimeUnit.MILLISECONDS)
        return ScheduledHandle { future.cancel(false) }
    }

    override fun shutdown() {
        executor.shutdownNow()
    }
}
