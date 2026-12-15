package dev.breaker.dictation.auth.client

/**
 * The account-change guard. It runs at sign-in completion, before the new keys are stored, and
 * decides whether the account being signed in is the one this phone already belongs to. The
 * identity the phone knows is a [PreviousIdentity]; the owner it last served is a plain file the
 * app keeps in the same directory as the clear markers. When the two disagree, or either cannot be
 * read, the previous account's data is cleared before the new keys land; when they agree, the owner
 * is simply recorded. The app implements this port and the auth client only calls it, so U3's
 * [PreviousIdentity] is used as the parameter type and no identity type is moved.
 *
 * [beforeStore] is the compare and, on a clear, the whole clear. It sets the sign-in marker first,
 * then clears the queue, the cursor and the history, and writes the new owner last, so a crash at
 * any point before the marker clears leaves the marker set and the start-up finish completes the
 * rest. A failure inside [beforeStore] refuses the sign-in. [commit] ends a finished sign-in and
 * clears the marker so the gate opens; [abandon] ends a failed one and clears the marker only when
 * [beforeStore] was entered in this attempt. On the rows that clear nothing both are harmless
 * no-ops. No account id is logged and none is carried in a failure message.
 */
interface AccountChangeGuard {
    /** True once [beforeStore] was entered in the current attempt; [commit] and [abandon] reset it. */
    val beforeStoreEntered: Boolean

    /**
     * Runs before the new keys are stored for the account [newAccountId], whose identity this
     * phone already holds is [previous]. Clears the previous account's data when the evidence
     * disagrees, and records [newAccountId] as the owner either way. Throws to refuse the sign-in.
     */
    fun beforeStore(newAccountId: Long, previous: PreviousIdentity)

    /** Ends a finished sign-in: clears the sign-in marker. A no-op when no marker was set. */
    fun commit()

    /** Ends a failed sign-in: when [beforeStore] was entered, clears the sign-in marker and restores the owner file to the previous identity. */
    fun abandon()
}