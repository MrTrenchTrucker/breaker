package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.PreviousKeySlot

/**
 * The previous identity a session vault names. A readable seven-member record gives
 * [PreviousIdentity.Known] carrying its account id; a legacy or a corrupt record gives
 * [PreviousIdentity.Unknown]; an empty vault gives [PreviousIdentity.None]. A vault that cannot
 * be read throws, and the sign-in is refused - a database error is not absence. The
 * account-change guard compares this identity. It writes nothing and sends no request.
 *
 * It takes no lock. The app calls it for a drawing on the main thread, which must not wait for a
 * sign-in on the network; `ServerAuthService.previousIdentity()` reads the same under the service lock.
 */
fun readPreviousIdentity(vault: SessionVault): PreviousIdentity {
    val text = vault.load() ?: return PreviousIdentity.None
    return when (val outcome = SessionRecord.decodeOutcome(text)) {
        is DecodedRecord.Session -> PreviousIdentity.Known(outcome.stored.session.accountId)
        else -> PreviousIdentity.Unknown
    }
}

/**
 * The previous slot a sign-in stores for the account [newAccountId]. A named slot is kept as named.
 * [PreviousKeySlot.Keep] becomes [PreviousKeySlot.Drop] when the stored session is of another account
 * or cannot be read, because the held key is then not known to be of this account, and a re-key finish
 * would open rows of one account with a key of the other. No row is lost: while older rows
 * exist, the server holds the wrapped previous key and a login reply names it.
 */
internal fun slotForAccount(
    named: PreviousKeySlot,
    stored: PreviousIdentity,
    newAccountId: Long,
): PreviousKeySlot {
    if (named != PreviousKeySlot.Keep) return named
    return when (stored) {
        is PreviousIdentity.Known ->
            if (stored.accountId == newAccountId) PreviousKeySlot.Keep else PreviousKeySlot.Drop
        PreviousIdentity.Unknown -> PreviousKeySlot.Drop
        PreviousIdentity.None -> PreviousKeySlot.Keep
    }
}
