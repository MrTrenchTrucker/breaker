package dev.breaker.dictation

/**
 * The monotonic clock of the elapsed-time checks of the app: it counts milliseconds from a fixed origin and
 * never moves backwards. Use it to measure a span of time such as a deadline. It is never a wall clock, so it
 * does not give the date or the time of day.
 */
internal fun elapsedMillisNow(): Long = System.nanoTime() / 1_000_000L
