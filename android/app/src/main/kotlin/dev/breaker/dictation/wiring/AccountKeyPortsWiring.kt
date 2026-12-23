package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AccountKeyPorts
import dev.breaker.dictation.auth.client.PendingRecordConverter
import dev.breaker.dictation.auth.client.WaitingCopies
import dev.breaker.dictation.core.port.AccountKeyService
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.crypto.AccountKeyServiceImpl

/**
 * The account key ports for the phone login: the account key service is built here, over the root's
 * own credential vault and crypto service. These parts are handed on; nothing is kept. A given converter is handed
 * on too; it finishes a held previous key after a sign-in. A given waiting-copies step is handed on too; it saves
 * the waiting agent results before a password change.
 */
internal fun accountKeyPorts(
    credentials: CredentialVault,
    crypto: CryptoService,
    pendingRecords: PendingRecordConverter? = null,
    waitingCopies: WaitingCopies? = null,
): AccountKeyPorts = AccountKeyPorts(AccountKeyServiceImpl(), crypto, credentials, pendingRecords, waitingCopies)

/**
 * The account key service, built only in this file (the auth-client contract test pins that no other
 * app file names it). The sync record keys port (SealedSyncWiring.kt) takes its service from here.
 */
internal fun accountKeyService(): AccountKeyService = AccountKeyServiceImpl()
