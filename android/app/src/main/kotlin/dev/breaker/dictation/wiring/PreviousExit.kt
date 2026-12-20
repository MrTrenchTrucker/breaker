package dev.breaker.dictation.wiring

/**
 * What the guard learns about the previous process from the system. [Unsupported] is a platform with no exit history
 * (below API 30): every early death counts there, as before. [Unrecorded] is a history with no record of the previous
 * launch, or a lookup that failed: the death counts nothing, and the reason is traced. [Recorded] carries the exit
 * reason of the record matched to the previous launch.
 */
internal sealed interface PreviousExit {
    object Unsupported : PreviousExit

    data class Unrecorded(val why: String) : PreviousExit

    data class Recorded(val reason: Int) : PreviousExit
}
