package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.CommitOutcome
import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.port.HistoryStore
import dev.breaker.dictation.overlay.TileState

/**
 * Drives the floating tile from the taps on it and from the switch: it decides what each tap does
 * and which state the tile shows.
 *
 * Every public member is called on the main thread only, and so are the blocks it hands to [main].
 * The take itself (begin, finish, send, cancel) runs on [background], one block at a time, because
 * finishing blocks while the audio is transcribed. The coordinator starts no thread of its own.
 *
 * A tile state always comes from [tileStateFor]. The coordinator keeps the facts the runner does not
 * keep: that the text of a take is on its way, that the last take failed, what the last send
 * committed, and that a begin is waiting for its answer. A port that throws never reaches the
 * caller: a take that throws shows a fixed sentence and no exception text, and a tile or
 * notification that throws is skipped.
 *
 * Switching off, then on again, makes every answer still on its way stale; a stale answer is dropped.
 */
class TileCoordinator(
    private val tile: TilePort,
    private val main: MainPost,
    private val background: Background,
    private val take: TakePort,
    private val modelReady: ModelReady,
    private val modelNotice: ModelNotice,
    private val opener: Opener,
    private val clipboard: TakenClipboard = object : TakenClipboard { override fun copy(text: String) {} },
    private val takenNotice: (String?) -> Unit = {},
    private val history: HistoryStore? = null,
    private val delayed: DelayedPost = NoDelayedPost,
) {
    private var armed: Boolean = false
    private var sendPushed: Boolean = false; private var cancelledDuringBegin: Boolean = false
    private var lastFailed: Boolean = false
    private var lastCommit: CommitOutcome? = null
    private var lastLocalFallback: Boolean = false
    private var beginPending: Boolean = false
    private val micTakeHold = MicTakeHold { sendPushed = true; yield.onTakeMicTaken() }
    private val sentHold = SentHold(delayed)
    private var pushed: TileState = TileState.IDLE
    private var generation: Int = 0
    /** The keyboard tile's session gate and anchor, driven by [onKeyboardReading]. Kept separate to stay within the line cap; it names no Android type. */
    internal val keyboardTile = KeyboardTileSession()
    private val reevaluation: KeyboardReevaluation = KeyboardReevaluation(delayed) { ime, focus, dueMs -> act(keyboardTile.onKeyboardReading(ime, focus, dueMs)) }
    /** The taken-entry controller (the MIC_BUSY face and its settle). */
    internal val yield = TakeYieldController(
        background, main, take, TakeSettle(history, clipboard), takenNotice,
        { push(it) }, { sendPushed = false }, { generation }  // the one place push happens
    ).also { it.onWatcherCleared = { onWatcherCleared() } }
    fun onWatcherCleared() { if (armed) push() }
    /** The device failure entry: the cut is transcribed, saved and copied, with one sentence and no busy face. */
    internal val deviceFailure: DeviceFailureYield = DeviceFailureYield(
        background, main, take, TakeSettle(history, clipboard), { generation }
    ) { fail(it) }
    /** The background side of a finish: the take's finish and its one send. */
    private val finisher: TakeFinisher = TakeFinisher(take)
    /** True while the last show answered SHOWN; a refused or failed show and a switch-off clear it. A begin passes while it holds or while the user-closed flag holds. */
    private var tileShown: Boolean = false
        set(value) { field = value; offerWatch.look() }
    private val offerWatch: OfferWatch = OfferWatch { offersKeptTake() }
    private val heldHide: KeyboardHideHold = KeyboardHideHold()
    private val portCalls: TilePortCalls = TilePortCalls(take, modelReady, background)
    /** The one seam every keyboard-driven SHOW passes through; default true. A shake setting flips this property. When off, the coordinator does not put the tile back on screen. */
    internal var keyboardAutoPop: Boolean = true
    /** Remembers the user closed the tile; cleared on launcher visible (through arm) or switch off/on. */
    internal val tileShowGuard: TileShowGuard = TileShowGuard(tile, modelNotice)
    /** The switch changed: show the tile when it is on, and take it away when it is off. */
    fun onArmedChanged(armed: Boolean) {
        if (armed) arm() else disarm()
    }
    /** The microphone on an armed tile was tapped: start a take, if the record gate allows one (ADR-054). */
    fun onBegin() {
        if (failureBarrier()) return
        if (!armed || (!tileShown && !tileShowGuard.isClosed) || beginPending || yield.yieldRunning() ||
            (pushed != TileState.ARMED && pushed != TileState.SENT && pushed != TileState.SENT_LOCAL && pushed != TileState.MIC_BUSY)) return
        sentHold.cancel(); val wasSent: Boolean = pushed == TileState.SENT || pushed == TileState.SENT_LOCAL
        lastCommit = null; lastLocalFallback = false
        if (tileShowGuard.onBegin { shown -> tileShown = (shown == TileShow.SHOWN); if (shown == TileShow.SHOWN) push() } || !tileShown) return
        val refused: String? = portCalls.refusal()
        if (refused != null) {
            if (wasSent) push()
            if (refused == ModelSentences.NO_MODEL) guarded { modelNotice.showMissing() }
            guarded { tile.showNotice(refused) }  // the notification may be off for the app, so the tile says it too
            return
        }
        beginPending = true; cancelledDuringBegin = false
        reevaluation.flush()
        val epoch: Int = generation
        val queued: Boolean = portCalls.submit {
            val result: BeginResult = try {
                take.begin()
            } catch (e: Exception) {
                BeginResult.Failed(RunnerSentences.COULD_NOT_RECORD)
            }
            main.post { if (epoch == generation) beginSettled(result) }
        }
        if (!queued) {
            beginPending = false
            fail(RunnerSentences.COULD_NOT_RECORD)
        }
    }

    /** A shake shows the tile when it is off screen or closed, and never begins a take. Main thread only. */
    fun onShake() = tileShowGuard.onShake(tileMayShow(), tileShown) { shown ->
        tileShown = (shown == TileShow.SHOWN); if (shown == TileShow.SHOWN) push() }

    /** The user cancelled the take: drop it and show the armed tile. */
    fun onCancel() {
        if (failureBarrier()) return
        if (!armed || yield.yieldRunning()) return
        micTakeHold.clear()
        lastFailed = false
        sendPushed = false; cancelledDuringBegin = beginPending; if (!beginPending) generation += 1; sentHold.cancel()
        lastCommit = null; lastLocalFallback = false
        guarded { tile.clearNotice() }
        // The runner is still recording until the cancel below has run, so the session is given here.
        push(DictationState.IDLE)
        portCalls.interruptThenSubmit { guarded { take.cancel() } }
    }
    /** The user ended the take: finish, transcribe and send it. A repeat before the tile shows sending is ignored. */
    fun onSend(retry: Boolean = false) {
        if (failureBarrier()) return
        if (!armed || sendPushed) return
        sendPushed = true
        push()
        val epoch: Int = generation
        val queued: Boolean = portCalls.submit {
            val end: TakeEnd = finisher.finishTake(retry)
            main.post { if (epoch == generation) settle(end) }
        }
        if (!queued) fail(RunnerSentences.COULD_NOT_FINISH)
    }

    /** The tile was tapped while it is off or failed: clear the failure and open the launcher. */
    fun onTap() {
        if (armed && (pushed == TileState.MIC_BUSY || pushed == TileState.SENT || pushed == TileState.SENT_LOCAL)) {
            onBegin()
            return
        }
        if (lastFailed && armed && retryTapUsed(portCalls.keptNow(), { portCalls.refusal() }, { s -> guarded { tile.showNotice(s) } }) { lastFailed = false; guarded { tile.clearNotice() }; onSend(true) }) return
        lastFailed = false
        guarded { tile.clearNotice() }
        if (armed) push()
        val route: String? = if (portCalls.refusal() == ModelSentences.NO_MODEL) ROUTE_MODEL_VALUE else null
        guarded { opener.openLauncher(route) }
    }
    fun onCloseRequested() {
        keyboardTile.onCloseRequested()
        heldHide.clearOnClose()
        tileShowGuard.onCloseRequested()
        tileShown = false // a user close clears the record that the tile is shown
    }

    /** One probe reading on the main thread decides what to show or hide. Never begins a take; never touches an armed switch; ime gone resets session flags. */
    fun onKeyboardReading(ime: Boolean, focus: Boolean, timeMs: Long) {
        heldHide.onReading(ime)
        if (!keyboardTile.inWindow(timeMs)) reevaluation.flush()
        if (keyboardTile.inWindow(timeMs)) reevaluation.hold(ime, focus, timeMs, keyboardTile.anchorMs() + DEBOUNCE_MS)
        else act(keyboardTile.onKeyboardReading(ime, focus, timeMs))
    }

    private fun act(decision: KeyboardDecision) {
        when (decision) {
            is KeyboardDecision.Show -> if (keyboardAutoPop) {
                val wasShowing = tileShown
                tileShowGuard.onShake(tileMayShow(), tileShown) { shown -> tileShown = (shown == TileShow.SHOWN); if (shown == TileShow.SHOWN) push() }
                heldHide.clearOnShow()
                keyboardTile.reportShown(wasShowing, tileShown)
            }
            is KeyboardDecision.Hide -> if (heldHide.hideNow(inFlight())) { guarded { tile.hide() }; tileShown = false } else keyboardTile.keepRaised()
            KeyboardDecision.NoOp -> {}
        }
    }

    /** The microphone was taken by another app: cut the take and show the busy face. */
    fun onTakeMicTaken() {
        if (failureBarrier()) return
        if (!armed || sendPushed) return
        if (beginPending) { micTakeHold.onMicTakenWhilePending(); return }
        sendPushed = true
        yield.onTakeMicTaken()
    }

    /** A take ended by itself (the microphone stopped): the tile goes back to armed. */
    fun onTakeEnded() {
        if (failureBarrier()) return
        if (!armed || sendPushed) return
        push()
        yield.onTakeEndedCleared()
    }
    /** The microphone ended a take with a device failure: transcribe, save and copy it, then show one sentence; False when the tile does not take the cut. Main thread only. */
    fun onTakeFailed(): Boolean {
        if (failureBarrier()) return false
        if (!armed || sendPushed || beginPending || portCalls.sessionNow() != DictationState.RECORDING) return false
        sendPushed = true
        push()
        if (!deviceFailure.start()) {
            sendPushed = false
            push()
            return false
        }
        return true
    }
    /** While a device failure is transcribed, the entries that start, end or change a take do nothing, but disarm and fail are not barred. */
    private fun failureBarrier(): Boolean = deviceFailure.running()
    /** A take is in flight: a begin, a send, a yield or a device failure is open, or the tile shows the recording face. */
    private fun inFlight(): Boolean = beginPending || sendPushed || yield.yieldRunning() || deviceFailure.running() || pushed == TileState.RECORDING
    /** The one check for showing the tile: the switch is on and no take is in flight. A shake and a keyboard show both use it. */
    private fun tileMayShow(): Boolean = armed && !inFlight()
    private fun arm() {
        tileShowGuard.clear()
        // A tile that was off has no take: the one cancel queued when it went off may not have run yet.
        val session: DictationState = if (armed) portCalls.sessionNow() else DictationState.IDLE
        armed = true
        lastCommit = null; lastLocalFallback = false
        val shown: TileShow = try {
            tile.show()
        } catch (e: Exception) {
            TileShow.FAILED
        }
        tileShown = (shown == TileShow.SHOWN); if (tileShown) heldHide.holdWhen(keyboardTile.follows() && !(lastFailed && portCalls.keptNow())) // with no keyboard up the push below takes it down
        when (shown) {
            TileShow.SHOWN -> {
                push(session)
                guarded { modelNotice.clear() }
            }
            TileShow.NO_PERMISSION, TileShow.FAILED -> guarded { modelNotice.showTileUnavailable() }
        }
    }

    private fun disarm() {
        tileShowGuard.clear()
        generation += 1
        armed = false
        sendPushed = false
        lastFailed = false
        beginPending = false; cancelledDuringBegin = false; sentHold.cancel()
        tileShown = false
        heldHide.clearOnSwitchOff(); keyboardTile.releaseRaised()
        reevaluation.cancel()
        lastCommit = null; lastLocalFallback = false
        push()
        micTakeHold.clear()
        yield.disarmCleared()
        deviceFailure.clear()
        portCalls.interruptThenSubmit { guarded { take.cancel() } }
        guarded { tile.hide() }
    }
    private fun beginSettled(result: BeginResult) {
        beginPending = false; if (cancelledDuringBegin) { cancelledDuringBegin = false; return }
        when (result) {
            is BeginResult.Recording -> { yield.onBeginAccepted(); push(); micTakeHold.replayIfHeld() }
            is BeginResult.Taken -> { micTakeHold.clear(); yield.beginRefusedAsTaken() }
            is BeginResult.Refused -> { fail(result.sentence); micTakeHold.replayIfHeld() }
            is BeginResult.Failed -> { micTakeHold.clear(); yield.onBeginFailed(); fail(result.sentence) }
        }
    }
    private fun settle(end: TakeEnd) {
        sendPushed = false
        when (end) {
            is TakeEnd.Back -> push()
            is TakeEnd.NothingHeard -> { push(); guarded { tile.showNotice(RunnerSentences.NOTHING_HEARD) } }
            is TakeEnd.Sent -> { lastCommit = end.outcome; lastLocalFallback = end.localFallback; push(); if (end.localFallback) sentHold.start(SENT_LOCAL_HOLD_MS, generation, { generation }) { lastCommit = null; lastLocalFallback = false; push() }; guarded { val d = end.detail; if (d != null) tile.showNotice(d) else tile.clearNotice() } }
            is TakeEnd.Failure -> fail(end.sentence)
        }
    }
    /** A take that failed on Home is kept: a tile on the screen shows it as a failed take of its own, so a tap sends it. With Keyboard only it comes up for this. Answers whether it does. */
    internal fun offerKeptTake(onChange: () -> Unit): Boolean {
        if (keyboardTile.follows() && !tileShowGuard.isClosed && portCalls.keptNow()) onShake(); if (!canOffer() || !portCalls.keptNow()) return false
        fail(KeptSentences.KEPT); offerWatch.start(onChange)
        return offersKeptTake()
    }
    /** The tile is on the screen, idle, and shows a failed take, so a tap on it sends what is kept. */
    internal fun offersKeptTake(): Boolean = lastFailed && canOffer()
    /** Asks the session itself: nothing pushes the tile when a Home take ends, so its face can show a take that is over. */
    private fun canOffer(): Boolean = armed && tileShown && !beginPending && !sendPushed && !yield.yieldRunning() && !deviceFailure.running() && portCalls.sessionNow() == DictationState.IDLE && !yield.micBusy.get()
    /** Home asked for a take, which wiped the kept one: the failed face offers nothing, so it goes. */
    internal fun withdrawKeptOffer() { if (armed && lastFailed && !inFlight() && !portCalls.keptNow()) { lastFailed = false; guarded { tile.clearNotice() }; push(DictationState.IDLE) } }
    private fun fail(sentence: String) {
        sendPushed = false
        lastFailed = true; sentHold.cancel()
        lastCommit = null; lastLocalFallback = false
        push()
        // A notice is cleared by a state change, so it is shown after the state.
        guarded { tile.showNotice(sentence) }
    }
    private fun push(session: DictationState = portCalls.sessionNow()) {
        val state: TileState = tileStateFor(
            armed, session, sendPushed, lastFailed, lastCommit, yield.micBusy.get(), lastLocalFallback)
        pushed = state
        guarded { tile.setState(state) }
        if (heldHide.applyWhenIdle(inFlight())) { guarded { tile.hide() }; tileShown = false; keyboardTile.releaseRaised() }
        offerWatch.look()
    }
}
