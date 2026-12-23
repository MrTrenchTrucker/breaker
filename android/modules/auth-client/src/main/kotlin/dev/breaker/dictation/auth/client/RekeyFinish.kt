package dev.breaker.dictation.auth.client

/** What a finish of a held previous key did. Carries no key, version or byte. */
enum class RekeyFinish {
    /** No previous key is held, or no key handling is configured: nothing to finish. */
    NOT_HELD,
    /** The converter reported done, and the held slot was dropped. */
    DROPPED,
    /** Not done, no converter configured, or the stored keys changed during it: the slot is kept. */
    WAITING,
    /** The converter threw, or the store refused the write: the slot is kept. */
    FAILED,
}
