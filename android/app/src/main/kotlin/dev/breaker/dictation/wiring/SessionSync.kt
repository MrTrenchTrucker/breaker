package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.SystemClockAdapter
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.auth.client.readPreviousIdentity
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.sync.QueuedSyncService
import dev.breaker.dictation.sync.SyncUploader
import dev.breaker.dictation.sync.conflictTakes
import dev.breaker.dictation.sync.requeueKeyConflicts
import dev.breaker.dictation.sync.waitingTakes
import java.io.File

/** What the session side asks of the sync queue: a small part of [QueuedSyncService], so a JVM test can stand in for it. */
internal interface PhoneQueue {
    /** Puts the takes refused at a lower key version back in the queue and answers how many. */
    fun requeueKeyConflicts(): Int

    /** The takes that are not on the server and can be sent. */
    fun waitingTakes(): Int

    /** The takes parked because the account keys changed. */
    fun conflictTakes(): Int

    /** Empties the queue. */
    fun clearAll()

    /** Empties the queue for another person. The app's queue forgets the pull cursor too. */
    fun clearForAnother() = clearAll()
}

/** [PhoneQueue] over the app's one queue service, which [service] builds at the first call. */
internal class ServicePhoneQueue(private val service: () -> QueuedSyncService) : PhoneQueue {
    override fun requeueKeyConflicts(): Int = service().requeueKeyConflicts()
    override fun waitingTakes(): Int = service().waitingTakes()
    override fun conflictTakes(): Int = service().conflictTakes()
    override fun clearAll() {
        service().clearAll()
    }

    override fun clearForAnother() { clearAll(); service().clearPullCursor() }
}

/**
 * The parts between the sync queue, the session and Home, held once by the application class.
 *
 * A sync call answered 401 ends the signed-in look of the phone: Home names the takes that wait, Settings offers the
 * sign-in, and the takes stay in the queue. A sign-in puts the takes refused for a key conflict back and starts a
 * drain. A sign-out keeps the queue of a named owner. Home is drawn again whenever one of these changes what it says,
 * Settings when the session ends.
 *
 * With [syncOn] false the counts are 0 and [queue] is not asked, so a build without sync does not open the queue for
 * a drawing.
 */
internal class SessionSync(
    private val root: BreakerCompositionRoot,
    private val filesDir: File,
    markers: ClearMarkers,
    private val queue: PhoneQueue,
    private val syncOn: Boolean,
    private val main: MainPost,
) {
    private val home = HomeRedraw()

    /** The Settings screen, held the same way. */
    private val settings = HomeRedraw()

    /** The sign-in block under the Settings screen, held the same way. */
    private val signIn = HomeRedraw()
    private val ender = SessionEnder(root.addressedSession, { root.sessionLive }, main, { drawSessionEnd() })

    /** Whose queue it is, asked when a run begins and before the step after a sign-in puts anything back. */
    private val holder = queueHolder(filesDir) {
        root.dictation.runner.accountChanged()  // first: a queue that cannot be cleared must not leave the recording
        queue.clearForAnother()
    }

    /** The one session of a sync run: the run scope of the queue service and the supplier of its uploader and fetches. */
    val syncRun: SyncRunSession = SyncRunSession(root.addressedSession, markers::signInClearMarkerIsSet, holder::belongsTo)

    /** What every sync call tells about a 401. */
    val onRefused: (AddressedSession) -> Unit = ender::refused

    /** The holder of the parked-row reports. */
    val attention: SyncAttention = SyncAttention(SystemClockAdapter)

    /** The queue step of a sign-out, over the owner file the account-change guard reads. */
    val signOutStep: SignOutQueue = signOutQueue(
        filesDir = filesDir,
        identity = root.previousIdentity,
        nameQueue = { root.addressedSession()?.let { holder.nameWhenAbsent(it.session) } },
        clearPerson = { (root.accountChangeGuard() as LocalAccountChangeGuard).clearAtSignOut() },
        clearQueue = queue::clearAll,
    )

    /** The uploader of the queue service: the session of the run for each call. The limits are explained in [SyncHttpUploader]. */
    fun uploader(transport: HttpTransport): SyncUploader =
        SyncHttpUploader(transport, CallLimits(10_000, 30_000, 1_048_576L), syncRun::session, onRefused)

    /**
     * Sets what follows a sign-in on the root: the queue of another person is cleared, the takes refused at a lower
     * key version go back in the queue, then [worker] starts a drain, then Home is drawn again. A queue that cannot be
     * written does not stop the drain, and the drain asks again whose queue it is.
     */
    fun sendAfterSignIn(worker: () -> SyncWorker) {
        root.rekey.afterSignIn = {
            try {
                val signedIn = root.addressedSession()
                if (signedIn == null || holder.belongsTo(signedIn.session)) queue.requeueKeyConflicts()
            } catch (ignored: Exception) {
                // The rows stay parked, Home names them, and the next sign-in puts them back.
            }
            worker().onStart()
            redrawHome()
        }
    }

    /**
     * Ends the stored session and the account keys on this phone only; the server is not called. The start-up finish
     * of an interrupted sign-in calls it, off the main thread, because keys and session can belong to two persons.
     * Throws when one of the two files stays. The live flag goes to false on the main thread, unless a sign-in ended
     * in between, and Home and Settings are drawn again.
     */
    fun endOnThisPhone() {
        val live = root.sessionLive
        val turn = live.liveTurn()
        try {
            // A clear only deletes the files, so the key of the session file is not asked for.
            sessionVaultWiring(filesDir, ::defaultSessionKey, root.credentialVault).clear()
        } finally {
            main.post {
                if (live.liveTurn() == turn) live.setLive(false)
                drawSessionEnd()
            }
        }
    }

    /**
     * Ends a stored session that has no account keys beside it; the start-up finish calls it, off the main thread. A
     * sign-in or a sign-out that a kill cut short leaves such a session. The phone looks signed in with it, a drain
     * stops at the first take before any request, and so no answer of the server ends it. The takes stay in the queue
     * under the account of the session, and the next sign-in of that person sends them.
     *
     * Only a missing keys file counts as no keys: a file that cannot be read can open at the next start. A record that
     * names no account stays, because its takes cannot be filed under anybody. The file is looked for again after the
     * record is read, because that read waits for a sign-in under way. Throws when the account cannot be filed or a file stays.
     */
    fun endWithoutKeys() {
        val keys = credentialsFile(filesDir)
        if (keys.exists() || root.previousIdentity() !is PreviousIdentity.Known || keys.exists()) return
        signOutStep.fileOwner()
        endOnThisPhone()
    }

    /** Draws what the end of a session changes: the lines of Home and the sign-in of Settings. Main-thread only. */
    private fun drawSessionEnd() {
        home.redraw()
        settings.redraw()
        signIn.redraw()
    }

    /**
     * How many takes the sign-out note and the waiting line of Home name. 0 on a phone nobody signed in on: no
     * session is live and no owner is on file, so no sign-in is owed to anybody. Main-thread only, like the live flag.
     */
    fun waitingTakes(): Int =
        if (root.sessionLive.liveNow() || signOutStep.ownerOnFile()) counted(queue::waitingTakes) else 0

    /**
     * Whether a sign-out has something to clear on this phone: a stored session or stored account keys. The files are
     * looked at and not opened: a record that does not open must be cleared too, and a drawing must not wait for a
     * sign-in that is on the network. Keys without a session count, because a sign-in can end between the two writes.
     */
    fun accountStored(): Boolean = authSessionFile(filesDir).exists() || credentialsFile(filesDir).exists()

    /**
     * How many takes a sign-out deletes because nobody can tell whose they are: something is stored, no owner is on
     * file and the stored record names no account, so [signOutStep] files no owner, empties the queue and marks the
     * history for the next sign-in. The number can be 0, and the history goes all the same. Null when a sign-out keeps
     * both: nothing is stored, an owner is on file, or the record names its account and the sign-out files that owner. A
     * record that cannot be read names nobody. The live flag is not asked: a record can become unreadable while it is on.
     *
     * The record is read from the vault of the root and not through its auth service, whose lock a sign-in holds while
     * it is on the network.
     */
    fun unownedTakes(): Int? {
        if (!accountStored() || signOutStep.ownerOnFile()) return null
        val named = try {
            readPreviousIdentity(root.sessionVault) is PreviousIdentity.Known
        } catch (ignored: Exception) {
            false
        }
        return if (named) null else counted(queue::waitingTakes)
    }

    /** How many takes the refused line of Home names. */
    fun refusedTakes(): Int = counted(queue::conflictTakes)

    /** Remembers [target] weakly as the Home on show. [redraw] gets it as its argument and must not capture an activity. */
    fun <T : Any> showHome(target: T, redraw: (T) -> Unit) = home.attach(target, redraw)

    /** Remembers [target] weakly as the Settings screen, with the same rule for [redraw]. */
    fun <T : Any> showSettings(target: T, redraw: (T) -> Unit) = settings.attach(target, redraw)

    /** Remembers [target] weakly as the sign-in block under the Settings screen, with the same rule for [redraw]. */
    fun <T : Any> showSignIn(target: T, redraw: (T) -> Unit) = signIn.attach(target, redraw)

    /** Draws Home again on the main thread. Any thread may call it. */
    fun redrawHome() = main.post { home.redraw() }

    /** A count for a drawing: a queue that cannot be read counts as empty, because a drawing must not throw. */
    private fun counted(count: () -> Int): Int {
        if (!syncOn) return 0
        return try {
            count()
        } catch (ignored: Exception) {
            0
        }
    }
}
