package de.mohrin.babyphone.rtc

import android.content.Context
import android.util.Log
import org.webrtc.Logging
import org.webrtc.PeerConnectionFactory
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The single dedicated thread on which ALL WebRTC objects of one service are created, used
 * and disposed. WebRTC callbacks (observers, stats) arrive on WebRTC-internal threads and must
 * be re-posted here before touching any state.
 *
 * Exception: the SurfaceViewRenderer view lives on the main thread (Android view rules); it
 * only receives frames through a thread-safe proxy sink.
 */
class RtcExecutor(name: String) {
    @Volatile private var thread: Thread? = null
    private val executor = ScheduledThreadPoolExecutor(1) { r ->
        Thread(r, name).also { thread = it }
    }.apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    /** Guards [shuttingDown] so that no task can be accepted after the final shutdown task. */
    private val lock = Any()
    private var shuttingDown = false

    val isShutdown: Boolean get() = synchronized(lock) { shuttingDown } || executor.isShutdown

    fun isOnThread(): Boolean = Thread.currentThread() === thread

    /**
     * Queues [block]. Returns false if the executor is shut down and the block will never run;
     * callers that hand over resources (sockets) must then release them themselves.
     */
    fun post(block: () -> Unit): Boolean = synchronized(lock) {
        if (shuttingDown) {
            Log.w(TAG, "post after shutdown ignored")
            return false
        }
        try {
            executor.execute(wrap(block))
            true
        } catch (_: RejectedExecutionException) {
            Log.w(TAG, "post after shutdown ignored")
            false
        }
    }

    fun schedule(delayMs: Long, block: () -> Unit): ScheduledFuture<*>? = try {
        executor.schedule(wrap(block), delayMs, TimeUnit.MILLISECONDS)
    } catch (_: RejectedExecutionException) {
        null
    }

    fun scheduleRepeating(periodMs: Long, block: () -> Unit): ScheduledFuture<*>? = try {
        executor.scheduleWithFixedDelay(wrap(block), periodMs, periodMs, TimeUnit.MILLISECONDS)
    } catch (_: RejectedExecutionException) {
        null
    }

    /**
     * Runs all tasks already accepted by [post] (e.g. the final release task), then ends the
     * thread; pending delayed and periodic tasks are dropped. Does not block.
     *
     * Note: ScheduledThreadPoolExecutor.execute() queues a zero-delay *scheduled* task, and with
     * executeExistingDelayedTasksAfterShutdownPolicy = false a plain executor.shutdown() also
     * cancels those if they have not started yet (observed on Android 16: the release task
     * posted in onDestroy never ran, so nothing was released). Hence shutdown is itself queued
     * as the last task; tasks run in submission order, so everything posted before it runs first.
     */
    fun shutdown() {
        synchronized(lock) {
            if (shuttingDown) return
            shuttingDown = true
            try {
                executor.execute { executor.shutdown() }
            } catch (_: RejectedExecutionException) {
                executor.shutdown()
            }
        }
    }

    private fun wrap(block: () -> Unit) = Runnable {
        try {
            block()
        } catch (t: Throwable) {
            // Never let one failing task kill the only WebRTC thread.
            Log.e(TAG, "task failed", t)
        }
    }

    companion object {
        private const val TAG = "RtcExecutor"
    }
}

/** Process-wide one-time WebRTC initialization. Call from an RtcExecutor thread (loads the .so). */
object WebRtcInit {
    @Volatile private var done = false

    @Synchronized
    fun ensure(context: Context) {
        if (done) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions(),
        )
        Logging.enableLogToDebugOutput(Logging.Severity.LS_WARNING)
        done = true
    }
}
