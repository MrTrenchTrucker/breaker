package dev.breaker.dictation.auth.client

/**
 * Saves the agent results that wait on the server, sealed to the account's box key, before a
 * password change deletes them. The app supplies it. It is called inside the service's lock, on
 * the calling thread, directly before the change request is sent.
 */
fun interface WaitingCopies {
    /**
     * Null means stop: a fault that can pass kept a result from being saved. A number means that
     * every agent result that can be saved is a history row, and that many can never be saved and
     * are deleted by the change.
     */
    fun convertAll(): Int?
}

/**
 * The password change stops because the waiting agent results could not all be saved. No change
 * request is sent. The message is constant and carries no input and no cause.
 */
class WaitingCopiesFailure :
    RuntimeException("Some agent results could not be saved first, so your password was not changed. Try again later.")

/**
 * The password change stops because more agent results can never be saved than the person has
 * accepted to lose. No change request is sent. It carries the count and nothing else; the message
 * is constant.
 */
class LostResultsNotAccepted(val count: Int) :
    RuntimeException("Some agent results cannot be saved, so your password was not changed.")

/**
 * Runs the step when there is one and returns how many results go with the change, which is none
 * without a step. A null answer or an Exception from the step is a [WaitingCopiesFailure]. A count
 * above [acceptedLosses] is a [LostResultsNotAccepted].
 */
internal fun WaitingCopies?.lostOrStop(acceptedLosses: Int): Int {
    val step = this ?: return 0
    val lost = try {
        step.convertAll()
    } catch (stepFailure: Exception) {
        null
    }
    if (lost == null) throw WaitingCopiesFailure()
    if (lost > acceptedLosses) throw LostResultsNotAccepted(lost)
    return lost
}
