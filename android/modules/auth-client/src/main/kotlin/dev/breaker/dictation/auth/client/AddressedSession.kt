package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AuthSession

/**
 * The pair of the server address read now and the session stored for that same address. A caller
 * that needs the address and the bearer together takes both from one of these, so it never joins a
 * session to an address read at another moment. It is a plain class: it has no copy, equals or
 * component functions that could print or compare the bearer, and [toString] prints fixed text.
 */
class AddressedSession(val base: String, val session: AuthSession) {
    override fun toString(): String = "AddressedSession"
}

/**
 * What the phone knows about the identity behind the stored session record. [Known] carries the
 * account id read from a seven-member record; [Unknown] means a record was stored but its
 * identity cannot be read -- a legacy or a corrupt record, so a previous account existed and we
 * cannot say which; [None] means no record was stored at all. A plain hierarchy: [toString]
 * prints fixed text and never the account id.
 */
sealed class PreviousIdentity {
    /** A stored seven-member record whose account id could be read. */
    class Known(val accountId: Long) : PreviousIdentity() {
        override fun toString(): String = "Known"
    }

    /** A record was stored but its identity cannot be read: a legacy or a corrupt record. */
    object Unknown : PreviousIdentity() {
        override fun toString(): String = "Unknown"
    }

    /** No record was stored. */
    object None : PreviousIdentity() {
        override fun toString(): String = "None"
    }
}
