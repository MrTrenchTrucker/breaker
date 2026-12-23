package dev.breaker.dictation.sync

import kotlinx.coroutines.sync.Mutex

/**
 * Hears where a sync run begins and ends, so the app can hold on to a single session for all of its
 * requests. A run is all the work done under the drain lock: the pushes, the deletes, the pull, the
 * re-seal pass and the pending conversion. Both calls come on the thread of the run.
 */
interface SyncRunScope {
    /** The run has the drain lock and has done nothing else. */
    fun begin()

    /** The run is over and is about to give the lock back. It comes after every [begin], also one that threw. */
    fun end()
}

/**
 * The drain lock with the run bound to it: [scope] begins right after the lock is taken and ends right
 * before it is released, so no work under the lock is outside a run. A call that finds the lock taken
 * does not touch the scope.
 */
internal class DrainLock(private val scope: SyncRunScope?) {
    private val mutex = Mutex()

    /** Takes the lock and begins the run, or answers false. A begin that throws gives the lock back. */
    fun tryLock(): Boolean {
        if (!mutex.tryLock()) return false
        try {
            scope?.begin()
        } catch (t: Throwable) {
            unlock()
            throw t
        }
        return true
    }

    /** Ends the run and releases the lock, also when the end throws. */
    fun unlock() {
        try {
            scope?.end()
        } finally {
            mutex.unlock()
        }
    }
}
