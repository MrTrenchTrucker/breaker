package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.SampleStore
import dev.breaker.dictation.training.client.StoreResult
import dev.breaker.dictation.ui.TrainingControl
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The delete calls of the training page, split out of [TrainingFlow] to keep it under the line cap. Each call does
 * its store or server work on [work] and answers on [main]; [TrainingFlow] holds the page state and changes it there.
 * Every call answers once, also when its work throws or a worker refuses it (see [OneAnswer]).
 */
internal class TrainingFlowDeletes(
    private val wiring: TrainingWiring,
    private val work: Background,
    private val main: MainPost,
) {
    /**
     * Discards one recording of [kind]: the one [remembered] names when it is still stored, else the last of the sorted
     * ids. [done] runs on [main] and says whether one was removed.
     */
    fun lastTake(kind: PhraseKind, remembered: String?, done: (Boolean) -> Unit) {
        val end: OneAnswer<Boolean> = OneAnswer(main, false, done)
        end.on(work) {
            val guided = wiring.session()?.guided
            val stored: List<String> = guided?.storedIds(kind) ?: emptyList()
            val id: String? = if (remembered != null && remembered in stored) remembered else stored.lastOrNull()
            val deleted: Boolean = id != null && guided?.discard(kind, id) is StoreResult.Ok<*>
            end.tell(deleted)
        }
    }

    /** Deletes the phone data, the server data and the installed model in one call. [done] runs on [main] with the failure line to show. */
    fun everything(done: (Int) -> Unit) = remove(TrainingControl.STEP_DELETING, done) { answer ->
        wiring.deleteEverything { deleted -> answer(everythingFailureOf(deleted)) }
    }

    /**
     * Takes the installed model out so the standard one is used again. [done] runs on [main] with the failure line to
     * show. The saved job is forgotten too, before the answer: the next open would install a finished job again, so a job
     * that cannot be forgotten is told as the phone's failure.
     */
    fun backToDefault(done: (Int) -> Unit) = remove(TrainingControl.STEP_TO_STANDARD, done) { answer ->
        wiring.backToDefault { removal ->
            answer(
                when {
                    removal != UserModelRemoval.REMOVED -> TrainingControl.FAIL_NOT_TURNED_ON
                    jobForgotten() -> TrainingControl.FAIL_NONE
                    else -> TrainingControl.FAIL_THIS_PHONE
                },
            )
        }
    }

    /** Forgets the saved job; true when none is left. */
    private fun jobForgotten(): Boolean = try {
        val store: SampleStore? = wiring.session()?.store
        store == null || store.loadJob() == null || store.clearJob() is StoreResult.Ok<*>
    } catch (e: Exception) {
        false
    }

    /** Joins a delete that other screens started; [onEnd] runs on [main] with its failure line. The step it shows, or null when none runs. */
    fun join(onEnd: (Int) -> Unit): Int? = wiring.deleteRun.join(onEnd)

    /**
     * Marks the run that shows [step], then starts it on [work] with the answer it must give. The run ends exactly once:
     * the page that started it first, then the screens that joined it. A start that throws or is refused is answered with
     * the phone's failure line: without an answer the step would stay on the page for the life of the process.
     */
    private fun remove(step: Int, done: (Int) -> Unit, start: ((Int) -> Unit) -> Unit) {
        val end: OneAnswer<Int> = OneAnswer(main, TrainingControl.FAIL_THIS_PHONE) { failed ->
            done(failed)
            wiring.deleteRun.end(failed)
        }
        wiring.deleteRun.begin(step)
        end.on(work) { start { failed -> end.tell(failed) } }
    }
}

/**
 * The one answer of one call. The first [tell] counts and runs [done] on [main]; a later one does nothing. The workers of the
 * app drop a block that throws, and a worker may refuse a block, so work that must be answered runs through [on] or [guard]: a
 * throw or a refusal is answered with [broken]. An Error is not caught: it ends the app.
 */
internal class OneAnswer<T>(private val main: MainPost, private val broken: T, private val done: (T) -> Unit) {
    private val told: AtomicBoolean = AtomicBoolean(false)

    /** Gives [answer]. Called from any worker. */
    fun tell(answer: T) {
        if (told.compareAndSet(false, true)) main.post { done(answer) }
    }

    /** Runs [block] here; when it throws, the answer is [failed]. */
    fun guard(failed: T = broken, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            tell(failed)
        }
    }

    /** Runs [block] on [worker]; when it throws or [worker] refuses it, the answer is [broken]. */
    fun on(worker: Background, block: () -> Unit) = guard { worker.submit { guard { block() } } }
}

/** Whether [step] is one of the two steps that take something away: deleting, or going back to the standard phrases. */
internal fun isRemovalStep(step: Int): Boolean = step == TrainingControl.STEP_DELETING || step == TrainingControl.STEP_TO_STANDARD

/**
 * Whether a delete of the training page runs over one files folder. The screens are built again with their activity
 * while the delete goes on, so this is held once per folder for the whole process: the new screens join the delete
 * instead of offering another one. It holds no page state, and it is read and changed on the main thread only.
 */
internal class TrainingDeleteRun private constructor() {
    /** The step the running delete shows; null when none runs. */
    private var running: Int? = null
    private var joined: ((Int) -> Unit)? = null

    /** A delete starts that shows [step]. */
    fun begin(step: Int) { running = step; joined = null }

    /** The delete ended with the line [failure]; the screens that joined it are told. */
    fun end(failure: Int) {
        val told: ((Int) -> Unit)? = joined
        running = null
        joined = null
        told?.invoke(failure)
    }

    /** Asks to be told the end of the delete that runs and answers its step, or null when none runs. The screens that joined last are told. */
    fun join(onEnd: (Int) -> Unit): Int? {
        if (running != null) joined = onEnd
        return running
    }

    companion object {
        private val runs: MutableMap<String, TrainingDeleteRun> = HashMap()

        /** The one run of [folder]. */
        fun of(folder: File): TrainingDeleteRun = runs.getOrPut(folder.absolutePath) { TrainingDeleteRun() }
    }
}
