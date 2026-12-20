package dev.breaker.dictation.host

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import dev.breaker.dictation.wiring.Background
import dev.breaker.dictation.wiring.DelayedPost
import dev.breaker.dictation.wiring.MainPost
import dev.breaker.dictation.wiring.PostHandle
import dev.breaker.dictation.wiring.ScheduledSyncScheduler
import dev.breaker.dictation.wiring.SyncScheduler
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The only file in the app that names a handler, a looper, an executor or a thread. Everything
 * else in the app is thread-free and asks for these two small ports instead, so one text rule can
 * hold the whole app to that.
 *
 * [MainLooperPost] runs a block on the main looper. A block is always queued, even when the caller
 * is already on the main thread, so a post never runs inline inside the caller. It also queues a
 * block to run after a delay, on the same handler, and takes that block back when it is cancelled.
 */
internal class MainLooperPost : MainPost, DelayedPost {

    private val handler = Handler(Looper.getMainLooper())

    override fun post(block: () -> Unit) {
        handler.post { block() }
    }

    override fun postDelayed(delayMs: Long, block: () -> Unit): PostHandle {
        val task = Runnable { block() }
        handler.postDelayed(task, delayMs)
        return object : PostHandle {
            override fun cancel() {
                handler.removeCallbacks(task)
            }
        }
    }

    /** Registers [listener] with [manager] so that its callbacks run on the main looper. */
    fun registerOnMain(manager: DisplayManager, listener: DisplayManager.DisplayListener) {
        manager.registerDisplayListener(listener, handler)
    }
}

/**
 * [SerialBackground] runs blocks one at a time, in the order they were submitted, on one daemon
 * thread called [threadName]. The thread is created by the first submit and lives as long as the
 * process. A block that throws is dropped and the next block still runs.
 */
internal class SerialBackground(
    threadName: String,
    /** Test seam: called on the worker right after the block is published and before it runs. Production never sets it; it exists for the test suite. */
    private val afterPublish: () -> Unit = {},
) : Background {

    private val executor = Executors.newSingleThreadExecutor { work ->
        Thread(work, threadName).apply { isDaemon = true }
    }

    /** One submitted block, private to this worker: its FutureTask and whether its callable has been entered. */
    private class Holder(val task: FutureTask<Unit>, val started: AtomicBoolean)

    /** The block the worker holds now, or null. [interruptRunning] cancels exactly this block, and only once it has started. */
    private val running = AtomicReference<Holder?>(null)

    override fun submit(block: () -> Unit) {
        val failure = AtomicReference<Throwable?>(null)
        val started = AtomicBoolean(false)
        val task = FutureTask<Unit> {
            started.set(true)
            try {
                block()
            } catch (e: Exception) {
                // The caller's own guard reports a failure; the worker must stay alive for the next block.
            } catch (e: Throwable) {
                // Not an Exception: it is handed back to the worker so it escapes as it did before, never swallowed.
                failure.set(e)
            }
        }
        val holder = Holder(task, started)
        executor.execute {
            running.set(holder)
            try {
                afterPublish()
                task.run()
            } finally {
                started.set(false)
                running.compareAndSet(holder, null)
            }
            failure.get()?.let { throw it }
        }
    }

    /** Cancels the block that has started, interrupting its thread. A block that has not started yet is not cancelled and runs normally; a block queued behind it is not touched. */
    override fun interruptRunning() {
        val holder = running.get() ?: return
        if (holder.started.get()) holder.task.cancel(true)
    }
}

/**
 * [OneShotBackground] starts one new daemon thread called [threadName] for every submitted block and
 * returns at once; it never runs the block on the caller. A block that throws is dropped. A thread
 * that cannot be started is not hidden: [submit] throws, so the caller can undo what it set up.
 */
internal class OneShotBackground(private val threadName: String = "breaker-signin-exchange") : Background {

    override fun submit(block: () -> Unit) {
        val work = Runnable {
            try {
                block()
            } catch (e: Exception) {
                // The caller's own guard reports a failure; nothing else waits on this thread.
            }
        }
        val worker = Thread(work, threadName)
        worker.isDaemon = true
        worker.start()
    }
}

/** The scheduled executor for the sync worker's delayed drains: one delayed run at a time. */
internal val syncSchedulerExecutor: java.util.concurrent.ScheduledExecutorService =
    java.util.concurrent.ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "breaker-sync-scheduler").apply { isDaemon = true }
    }

/** The sync scheduler: the scheduled executor over a sync drain thread the caller supplies. */
internal fun syncScheduler(background: Background): SyncScheduler =
    ScheduledSyncScheduler(executor = syncSchedulerExecutor, background = background)

/**
 * Runs [block] on its own daemon thread called [name] and waits at most [timeoutMillis] for it.
 *
 * The thread is never the JVM common pool: a hung block must not starve later work, which a shared
 * pool with parallelism = cores - 1 would do. On timeout the block is abandoned — it keeps running
 * on its own daemon thread and the caller moves on. Every outcome is swallowed; the caller learns
 * only that the block finished or that the bound elapsed. This is the one place a bounded push is
 * run, so the thread type stays in this file.
 */
internal fun runBoundedOnOwnThread(name: String, timeoutMillis: Long, block: () -> Unit) {
    val worker = Thread(Runnable { block() }, name).apply { isDaemon = true; start() }
    try {
        worker.join(timeoutMillis)
    } catch (_: InterruptedException) {
        // The caller was interrupted: the block keeps running on its own daemon thread.
    }
}

/**
 * Installs [onUncaught] as the process-wide handler for an exception that no thread catches. It gets the name of
 * the thread that died, the exception, and a call that hands the exception to the handler installed before it.
 * The handler makes that call once its own work is done, so the process ends as it would have without it.
 */
internal fun installUncaughtHandler(onUncaught: (threadName: String, error: Throwable, chainPrevious: () -> Unit) -> Unit) {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        onUncaught(thread.name, error) { previous?.uncaughtException(thread, error) }
    }
}
