package dev.breaker.dictation.auth.client

/**
 * The previous identity a session vault names. A readable seven-member record gives
 * [PreviousIdentity.Known] carrying its account id; a legacy or a corrupt record gives
 * [PreviousIdentity.Unknown]; an empty vault gives [PreviousIdentity.None]. A vault that cannot
 * be read throws, and the sign-in is refused - a database error is not absence. The
 * account-change guard compares this identity. It writes nothing and sends no request.
 */
internal fun readPreviousIdentity(vault: SessionVault): PreviousIdentity {
    val text = vault.load() ?: return PreviousIdentity.None
    return when (val outcome = SessionRecord.decodeOutcome(text)) {
        is DecodedRecord.Session -> PreviousIdentity.Known(outcome.stored.session.accountId)
        else -> PreviousIdentity.Unknown
    }
}