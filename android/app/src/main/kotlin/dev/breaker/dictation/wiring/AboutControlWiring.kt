package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.core.port.UpdateChecker
import dev.breaker.dictation.ui.AboutControl
import dev.breaker.dictation.updater.InstallResult

/**
 * The About screen's check and install rows, wired to the app's updater.
 *
 * The class holds the control's interface, never a view, so a plain JVM test drives it with a fake.
 * It holds the check facts ([checking], [failed], [upToDate] and [updateAvailable]), the release on offer
 * ([held]), which the last available check gave or [heldRelease] kept, and whether an install is running ([installing]). The control's seven
 * facts come from those. The install row is offered only when a release is held and nothing is running.
 * The refusal flag ([refused]) also reaches the control, through its setter, before each draw; the seven facts are unchanged.
 *
 * Nothing draws before [bind]: `bind()` is the only caller of `control.bind` and the only place the first
 * `show()` is reached, and [onCheck] and [onInstall] return at once while the screen is unbound. A check or
 * an install runs on [background] through the [checker] provider, so the updater is built off the main
 * thread, and its result comes back on [main]. The updater's answer to an install, and the end of its
 * session, arrive through [installAnswers] while the screen is open; [release] stops that listening when
 * the screen closes. A cancelled session frees the install row, so the row is offered again.
 *
 * After the first draw, [bind] asks [heldRelease] on [background] for the release the updater keeps, so any
 * user sees the install row with no check. A refused install asks again: a check may have kept a newer release
 * than the one on the screen, and the next tap then takes that one. The answer is dropped after a check starts
 * on this screen, while an install of this screen runs, or after [release]. Without [heldRelease] nothing is asked.
 *
 * The mark in [installAnswers] is held while an install call of any screen runs. A tap or a check does nothing
 * then. A screen that opens then shows installing and is [watching]: it takes that install's answer, finish or
 * throw. When the call ends without one, the row is free, and a finish that follows is shown.
 */
internal class AboutControlWiring(
    private val control: AboutControl,
    private val background: Background,
    private val main: MainPost,
    private val checker: () -> UpdateChecker,
    private val isAdmin: () -> Boolean,
    private val installAnswers: InstallAnswerRelay,
    private val heldRelease: (() -> ReleaseInfo?)? = null,
) {
    private companion object {
        /** The installer's status for a session that succeeded: the process is replaced, so nothing is drawn. */
        const val STATUS_SUCCESS: Int = 0

        /** The installer's status for a session the user cancelled at the system confirmation. */
        const val STATUS_ABORTED: Int = 3
    }

    /**
     * Runs on [background] after each check, once the answer has been handed to [main], so whatever it asks never holds
     * the app's own answer up. The screen sets it before [bind].
     */
    var afterCheck: () -> Unit = {}

    private var checking: Boolean = false
    private var failed: Boolean = false
    /** Whether the last install was refused by the updater; a refusal sets it, and it is cleared with [failed]. */
    private var refused: Boolean = false
    private var upToDate: Boolean = false
    private var updateAvailable: Boolean = false
    private var installing: Boolean = false
    /** Whether this screen waits for the outcome of an install that another screen started. */
    private var watching: Boolean = false
    private var held: ReleaseInfo? = null
    private var bound: Boolean = false
    /** Whether a check started on this screen after the last request for the kept release. */
    private var checkStarted: Boolean = false
    private var released: Boolean = false

    /** Holds the row callbacks, the install answers and the finished session, draws the first screen and asks for the kept release. Nothing draws before this call. */
    fun bind() {
        bound = true
        installAnswers.listen(::onInstallAnswer)
        installAnswers.listenFinished(::onInstallFinished)
        installAnswers.listenEnded(::onInstallEnded)
        watching = installAnswers.running.watch()
        installing = watching
        control.bind(::onCheck, ::onInstall)
        show()
        readHeldRelease()
    }

    /** Asks for the kept release on [background]. A read or a submit that throws, and an answer of nothing, leave the screen as it is. */
    private fun readHeldRelease() {
        val read: () -> ReleaseInfo? = heldRelease ?: return
        checkStarted = false
        try {
            background.submit {
                val kept: ReleaseInfo? = try {
                    read()
                } catch (e: Exception) {
                    null
                }
                if (kept != null) main.post { offerKept(kept) }
            }
        } catch (e: Exception) {
            // the screen stays without the row; an admin can ask with the Check row
        }
    }

    /** Runs on the main thread: offers [kept], unless the screen is closed, a check started on it or its own install runs. */
    private fun offerKept(kept: ReleaseInfo) {
        if (released || checkStarted || (installing && !watching)) return
        held = kept
        updateAvailable = true
        show()
    }

    /** Stops listening for the install answer and the finished session. The screen calls this when it closes; an answer, a finish or a kept release after that is dropped. */
    fun release() {
        released = true
        installAnswers.release()
    }

    /** Runs one forced check, unless the screen is unbound or a check or an install call runs. */
    fun onCheck() {
        if (!bound || checking || installAnswers.running.held) return
        checking = true
        checkStarted = true
        held = null
        installing = false
        watching = false
        updateAvailable = false
        failed = false
        refused = false
        upToDate = false
        show()
        try {
            background.submit {
                val result = try {
                    checker().check(true)
                } catch (e: Exception) {
                    null
                }
                main.post {
                    checking = false
                    when (result) {
                        is UpdateCheckResult.UpToDate -> upToDate = true
                        is UpdateCheckResult.Failed -> failed = true
                        is UpdateCheckResult.Available -> {
                            updateAvailable = true
                            held = result.release
                        }
                        null -> failed = true
                    }
                    show()
                }
                afterCheck()
            }
        } catch (e: Exception) {
            checking = false
            failed = true
            show()
        }
    }

    /** Starts the install of the held release on [background]. A no-op while unbound, with nothing held, while a check runs, or while an install runs on any screen. */
    fun onInstall() {
        val offer: ReleaseInfo = held ?: return
        if (!bound || checking || installing) return
        if (!installAnswers.running.take()) return
        watching = false
        installing = true
        show()
        try {
            background.submit { runInstall(offer) }
        } catch (e: Exception) {
            installAnswers.running.free()
            installFailed()
        }
    }

    /**
     * Runs on [background]: hands the release to the checker and frees the mark on every path. The end is
     * reported after the free, so a tap that follows it can take the mark. It goes to the screen that is open
     * then, and only when the checker threw or a screen watches the call.
     */
    private fun runInstall(offer: ReleaseInfo) {
        var threw = true
        try {
            checker().install(offer)
            threw = false
        } catch (e: Exception) {
            // the report below carries the failure to the open screen
        } finally {
            val watched: Boolean = installAnswers.running.free()
            if (threw || watched) installAnswers.reportEnded(threw)
        }
    }

    /**
     * Runs on the main thread when an install call ended. While another call runs, this screen waits for that
     * one's end instead. A throw is a failure. A watching screen frees its row, and keeps watching for a finish.
     */
    private fun onInstallEnded(threw: Boolean) {
        if (!installing || installAnswers.running.watch()) return
        if (threw) {
            installFailed()
        } else if (watching) {
            installing = false
            show()
        }
    }

    /** Runs on the main thread when the updater answers. A refusal ends the attempt with the refusal line; a start keeps the row installing. */
    private fun onInstallAnswer(result: InstallResult) {
        if (!installing) return
        if (result is InstallResult.Refused) installRefused()
    }

    /**
     * Runs on the main thread when the installer's session ends. Success is left to the process replacement;
     * a cancel frees the row and offers it again without a failure or a refusal line; any other status is a failure.
     */
    fun onInstallFinished(status: Int) {
        if (!installing && !watching) { return }
        if (status == STATUS_SUCCESS) return
        if (status == STATUS_ABORTED) {
            installing = false
            watching = false
            failed = false
            refused = false
            show()
        } else {
            installFailed()
        }
    }

    /** Ends a failed install: the row is free again and shows the failure; any refusal line is cleared. */
    private fun installFailed() {
        installing = false
        watching = false
        failed = true
        refused = false
        show()
    }

    /** Ends a refused install: the row is free again and shows the refusal line instead of the failure. Asks for the kept release again. */
    private fun installRefused() {
        installing = false
        watching = false
        refused = true
        failed = false
        show()
        readHeldRelease()
    }

    private fun show() {
        control.setInstallRefused(refused)
        control.show(
            admin = isAdmin(),
            updateAvailable = updateAvailable,
            installReady = held != null && !checking && !installing,
            checking = checking,
            installing = installing,
            failed = failed,
            upToDate = upToDate,
        )
    }
}
