package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.auth.client.LostResultsNotAccepted
import dev.breaker.dictation.auth.client.WaitingCopiesFailure
import dev.breaker.dictation.ui.ChangePasswordControl

/**
 * The one call a change-password submit makes: the current password and the new one, in that order. It answers the
 * new key version, or null when nothing was sent.
 */
internal fun interface PasswordChanger {
    fun change(current: CharArray, replacement: CharArray): Int?

    /**
     * The same call with the number of agent results the person has accepted to lose. A changer that counts no
     * losses answers it as [change].
     */
    fun changeAccepting(current: CharArray, replacement: CharArray, acceptedLosses: Int): Int? =
        change(current, replacement)
}

/**
 * What a change-password submit settled to. [Failed] carries the module's own sentence to show, or null for no line.
 * [WrongCurrent] and [NoSession] carry no sentence: the view writes the line for each of them.
 */
internal sealed interface ChangeOutcome {
    data object Done : ChangeOutcome
    data object Held : ChangeOutcome
    data object WrongCurrent : ChangeOutcome
    data object NoSession : ChangeOutcome
    data class Failed(val line: String?) : ChangeOutcome

    /** Nothing is sent: [count] agent results cannot be saved, and the person is asked first. */
    data class LostResults(val count: Int) : ChangeOutcome
}

/**
 * Maps one change call to its outcome. A key version is a done change. A null answer means no change goes out (no
 * stored session, one for another address, or one the server refuses while the waiting agent results are saved), so
 * it is [ChangeOutcome.NoSession]. A wrong current password (BAD_CREDENTIALS) is [ChangeOutcome.WrongCurrent]. A
 * refused change (PASSWORD_CHANGE_REFUSED) is held. Any other AuthFailure is a failure that carries its own sentence,
 * and so is a [WaitingCopiesFailure]: a fault that can pass kept the waiting agent results from being saved, so no
 * change is sent. A [LostResultsNotAccepted] is [ChangeOutcome.LostResults] with its count. Any other Exception is a
 * failure with no line. Nothing is rethrown.
 * This file writes no sentence of its own: the control shows each outcome.
 */
internal fun outcomeOf(block: () -> Int?): ChangeOutcome =
    try {
        if (block() == null) ChangeOutcome.NoSession else ChangeOutcome.Done
    } catch (failure: AuthFailure) {
        when (failure.reason) {
            AuthFailureReason.BAD_CREDENTIALS -> ChangeOutcome.WrongCurrent
            AuthFailureReason.PASSWORD_CHANGE_REFUSED -> ChangeOutcome.Held
            else -> ChangeOutcome.Failed(failure.message)
        }
    } catch (failure: WaitingCopiesFailure) {
        ChangeOutcome.Failed(failure.message)
    } catch (failure: LostResultsNotAccepted) {
        ChangeOutcome.LostResults(failure.count)
    } catch (failure: Exception) {
        ChangeOutcome.Failed(null)
    }

/**
 * Whether a password change is going. The app hands one of these to every handler it builds, so an activity that is
 * built again knows of a change its predecessor sent. Main thread only.
 */
internal class ChangeInFlight {
    /** True from the start of a run until its answer is on the main thread. */
    var going = false
}

/**
 * The change-password submit handler. It hands both arrays to the changer on [background], zeros both of them in
 * its own finally, and posts the answer to the control on [main]. After a done change it runs [finish] on the
 * background, once the done answer has been posted, so the success line never waits for the re-key finish, which
 * can take a while. A failure never escapes the background block. [lost] is read for a done change: how many
 * waiting agent results could not be saved and went with the change; above zero the control is told that number.
 *
 * When agent results cannot be saved the control is asked first. Own copies of the two passwords are kept only
 * while that question stands. They are zeroed when the person leaves it, on a new submit, when the control is
 * taken away or replaced, and after the run that follows "anyway". While a run is going, a further submit sends
 * nothing: its arrays are zeroed and the control says that another change is running. The answer of a run goes only
 * to the control that submitted it, so a screen opened later never shows the end of a change with another password.
 * A run that cannot be started leaves nothing behind: every array is zeroed, no run counts as going, and the failure
 * goes on to the caller. Call it on the main thread: it holds no lock.
 */
internal class ChangePasswordSubmitHandler(
    private val changer: PasswordChanger,
    private val finish: () -> Unit,
    private val main: MainPost,
    private val background: Background,
    private val inFlight: ChangeInFlight = ChangeInFlight(),
    private val lost: () -> Int = { 0 },
) {
    /** The two passwords as this handler's own copies. */
    private class Spare(val current: CharArray, val replacement: CharArray) {
        fun wipe() {
            current.fill('\u0000')
            replacement.fill('\u0000')
        }
    }

    /** The copies kept while the question stands, else null. */
    private var held: Spare? = null

    /** The control of the open view; null while none is open. An answer goes to it only when it submitted the run. */
    var control: ChangePasswordControl? = null
        set(value) {
            if (value !== field) leave()
            field = value
        }

    fun submit(current: CharArray, replacement: CharArray) {
        if (inFlight.going) {
            current.fill('\u0000')
            replacement.fill('\u0000')
            control?.anotherRunning()
            return
        }
        leave()
        run(current, replacement, acceptedLosses = 0)
    }

    private fun run(current: CharArray, replacement: CharArray, acceptedLosses: Int) {
        val asker = control
        val spare = Spare(current.copyOf(), replacement.copyOf())
        inFlight.going = true
        try {
            background.submit { send(current, replacement, acceptedLosses, asker, spare) }
        } catch (notStarted: Throwable) {
            inFlight.going = false
            current.fill('\u0000')
            replacement.fill('\u0000')
            spare.wipe()
            throw notStarted
        }
    }

    /** The background part of a run: the change call, the wipe, the answer, and the finish after a done change. */
    private fun send(
        current: CharArray,
        replacement: CharArray,
        acceptedLosses: Int,
        asker: ChangePasswordControl?,
        spare: Spare,
    ) {
        var asks = false
        val outcome = try {
            outcomeOf { changer.changeAccepting(current, replacement, acceptedLosses) }
                .also { asks = it is ChangeOutcome.LostResults }
        } finally {
            current.fill('\u0000')
            replacement.fill('\u0000')
            if (!asks) spare.wipe()
        }
        main.post {
            inFlight.going = false
            answer(outcome, asker, spare)
        }
        if (outcome == ChangeOutcome.Done) runFinish()
    }

    private fun answer(outcome: ChangeOutcome, asker: ChangePasswordControl?, spare: Spare) {
        val view = control
        if (view == null || view !== asker) {
            // The screen that submitted is gone: keep nothing and tell no other screen.
            spare.wipe()
            return
        }
        when (outcome) {
            ChangeOutcome.Done -> answerDone(view)
            ChangeOutcome.Held -> view.held()
            ChangeOutcome.WrongCurrent -> view.wrongCurrent()
            ChangeOutcome.NoSession -> view.signInAgain()
            is ChangeOutcome.Failed -> view.failed(outcome.line)
            is ChangeOutcome.LostResults -> ask(view, outcome.count, spare)
        }
    }

    private fun ask(view: ChangePasswordControl, count: Int, spare: Spare) {
        held = spare
        view.askLostResults(count, { anyway(spare, count) }, { drop(spare) })
    }

    /**
     * Runs the change again with [count] losses accepted; an answer to a question that is over does nothing. While a
     * run of another screen is going it sends nothing, zeroes the copies and says that another change is running.
     */
    private fun anyway(asked: Spare, count: Int) {
        if (held !== asked) return
        if (inFlight.going) {
            leave()
            control?.anotherRunning()
            return
        }
        held = null
        run(asked.current, asked.replacement, acceptedLosses = count)
    }

    /** "Leave it": nothing is sent and the copies are zeroed. */
    private fun drop(asked: Spare) {
        if (held !== asked) return
        leave()
    }

    private fun leave() {
        held?.wipe()
        held = null
    }

    private fun answerDone(view: ChangePasswordControl) {
        val count = lost()
        if (count > 0) view.done(count) else view.done()
    }

    private fun runFinish() {
        try {
            finish()
        } catch (ignored: RuntimeException) {
            // Silent on purpose: a finish that fails keeps the held key for the next sign-in.
        }
    }
}
