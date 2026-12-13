package dev.breaker.dictation.core.model

/**
 * What a login reply said about the previous data key, and what the phone did about it.
 *
 * The state is returned, not inferred: a caller must be able to tell COMPLETE (the reply named no
 * previous wrap) from UNREADABLE (the reply named one that would not open) by behaviour rather than
 * by prose. FORMAT 2 cannot record "we saw a previous wrap that would not open" - the previous slot
 * is 4 + 32 bytes with no flag, and the fact cannot be re-derived at read time because a fresh read
 * sees only an absent slot - so UNREADABLE is per-login and is re-learned from the server, which
 * re-sends the same wrap on every login until its row is repaired (ADR-006).
 *
 * No member of this enum means a previous wrap was silently retired: while UNREADABLE holds, nothing
 * is stored from the blob, nothing is served from a previous slot that could not be opened, and
 * nothing already stored is destroyed.
 */
enum class PreviousKeyState {
    /** The reply named no previous wrap: there is nothing below the current version, so the stored previous slot is dropped and the key retired. */
    COMPLETE,

    /** The reply named a previous wrap that opened, and the phone stored that previous key. */
    STORED,

    /** The reply named a previous wrap that would not open. Nothing was stored from it and nothing stored was destroyed. */
    UNREADABLE,
}