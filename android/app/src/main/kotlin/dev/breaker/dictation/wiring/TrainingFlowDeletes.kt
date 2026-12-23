package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.StoreResult
import dev.breaker.dictation.ui.TrainingControl

/**
 * The delete calls of the training page, split out of [TrainingFlow] to keep it under the line cap. Each call does
 * its store or server work on [work] and answers on [main]; [TrainingFlow] holds the page state and changes it there.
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
        work.submit {
            val guided = wiring.session()?.guided
            val stored: List<String> = guided?.storedIds(kind) ?: emptyList()
            val id: String? = if (remembered != null && remembered in stored) remembered else stored.lastOrNull()
            val deleted: Boolean = id != null && guided?.discard(kind, id) is StoreResult.Ok<*>
            main.post { done(deleted) }
        }
    }

    /** Deletes the phone data, the server data and the installed model in one call. [done] runs on [main]. */
    fun everything(done: (EverythingDeleted) -> Unit) {
        work.submit { wiring.deleteEverything { deleted -> main.post { done(deleted) } } }
    }

    /** Takes the installed model out so the standard one is used again. [done] runs on [main] with the failure line to show. */
    fun backToDefault(done: (Int) -> Unit) {
        work.submit {
            wiring.backToDefault { removal ->
                val failed: Int = if (removal == UserModelRemoval.REMOVED) TrainingControl.FAIL_NONE else TrainingControl.FAIL_NOT_TURNED_ON
                main.post { done(failed) }
            }
        }
    }
}
