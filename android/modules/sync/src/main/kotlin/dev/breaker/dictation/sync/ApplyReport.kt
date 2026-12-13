package dev.breaker.dictation.sync

/**
 * The result of applying one pull result to the PullSink port. [refusedByTombstone] counts every live
 * row the store refused: a tombstone held for its id, or a row older than the phone's window.
 */
internal class ApplyReport(
    val stored: Int,
    val refusedByTombstone: Int,
    val skippedQueued: Int,
    val deleted: Int,
    val unreadable: Int,
    val refusedPlain: Int,
    val removedByPrune: Int,
    val pruned: Boolean,
    val refusedDelete: Int = 0,
) {
    override fun toString(): String =
        "ApplyReport(" +
            "stored=$stored, " +
            "refusedByTombstone=$refusedByTombstone, " +
            "skippedQueued=$skippedQueued, " +
            "deleted=$deleted, " +
            "unreadable=$unreadable, " +
            "refusedPlain=$refusedPlain, " +
            "removedByPrune=$removedByPrune, " +
            "pruned=$pruned)"
}
