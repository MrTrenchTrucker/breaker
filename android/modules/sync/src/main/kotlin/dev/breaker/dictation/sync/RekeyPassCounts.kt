package dev.breaker.dictation.sync

/**
 * What one re-seal pass answered, as numbers only: never an id, a text or a key.
 *
 * [converted] counts the records re-sealed and confirmed by the server in this call. [left] counts
 * the records the server still holds below the current key version after this call: records waiting
 * in the local queue, records the key port could not convert, and records not yet tried all count as
 * left.
 */
public data class RekeyPassCounts(val converted: Int, val left: Int)
