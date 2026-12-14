package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.CommitOutcome
import dev.breaker.dictation.core.usecase.SendResult

/** How a take that was told to finish came out. */
internal sealed class TakeEnd {
    object Back : TakeEnd()
    /** A blank text: nothing is sent or saved, and the armed tile shows the nothing heard notice. */
    object NothingHeard : TakeEnd()
    /** The text was committed or copied. [localFallback] marks the phone-model fallback text; [detail] carries the refusal sentence the commit returned, shown as a notice after the state. */
    class Sent(val outcome: CommitOutcome, val localFallback: Boolean = false, val detail: String? = null) : TakeEnd()
    class Failure(val sentence: String) : TakeEnd()
}

/** The background side of a finish: finishes the take and, when there is text, sends it once. */
internal class TakeFinisher(private val take: TakePort) {

    /**
     * Runs on the background: finishes the take and, when there is text, sends it once. With [retry] it sends
     * the kept audio of the last failed take again, through the same path.
     */
    fun finishTake(retry: Boolean = false): TakeEnd {
        val finished: FinishResult = try {
            if (retry) take.retryKept() else take.finish()
        } catch (e: Exception) {
            return dropTake(RunnerSentences.COULD_NOT_FINISH)
        }
        return when (finished) {
            is FinishResult.Failed ->
                if (finished.sentence == EMPTY_TAKE_SENTENCE) TakeEnd.Back else TakeEnd.Failure(keptLine(finished.sentence))
            is FinishResult.ReadyToSend -> sendText(finished)
        }
    }

    /** Sends the text once; clipboard-only text counts as sent, so a real committer needs its own sentence. */
    private fun sendText(ready: FinishResult.ReadyToSend): TakeEnd {
        if (ready.transcription.text.isBlank()) {
            // Nothing was said: there is nothing to commit and nothing worth keeping in history.
            guarded { take.cancel() }
            return TakeEnd.NothingHeard
        }
        val sent: SendResult? = try {
            take.send()
        } catch (e: Exception) {
            return dropTake(RunnerSentences.COULD_NOT_FINISH)
        }
        return when {
            sent == null -> TakeEnd.Failure(RunnerSentences.COULD_NOT_FINISH)
            sent.outcome.isSuccess -> TakeEnd.Sent(sent.outcome.outcome, ready.transcription.serverPathFailed, sent.outcome.detail?.takeIf { it.isNotBlank() })
            else -> TakeEnd.Failure(sent.outcome.detail?.takeIf { it.isNotBlank() } ?: RunnerSentences.COULD_NOT_FINISH)
        }
    }

    /** The line a failed take shows: the retry line when its audio is kept, the too-long line when it was not, else [sentence]. */
    private fun keptLine(sentence: String): String =
        when (try { take.keptState() } catch (e: Exception) { KeptState.NONE }) {
            KeptState.KEPT -> KeptSentences.KEPT
            KeptState.TOO_LONG -> KeptSentences.TOO_LONG
            KeptState.NONE -> sentence
        }

    /** A take that threw is dropped, so the next begin starts clean. */
    private fun dropTake(sentence: String): TakeEnd {
        guarded { take.cancel() }
        return TakeEnd.Failure(sentence)
    }

    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // A take that fails to cancel must not reach the caller.
        }
    }
}
