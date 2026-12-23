package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AccountChangeGuard
import dev.breaker.dictation.auth.client.AccountKeyPorts
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.auth.client.SessionVault
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.core.port.KeyDerivation
import dev.breaker.dictation.crypto.CryptoServiceImpl
import dev.breaker.dictation.crypto.KdfImpl
import dev.breaker.dictation.http.CallLimits
import dev.breaker.dictation.http.JdkHttpTransport
import java.io.File
import javax.crypto.SecretKey

/**
 * The auth service wiring: the one app file that names the transport, the crypto service, the key
 * derivation and the vault file names. Each default is a plain function, so the composition root
 * can hand it over as a factory and build nothing until the auth service is first used. Plain
 * JVM-testable.
 */

/**
 * The login transport: the platform client, with the three login limits of [AuthHttpAdapter].
 * Plain http is allowed for the saved address, which [configuredServer] returns; the transport reads it
 * on every request and never keeps it. An https address is allowed for any host.
 */
internal fun defaultAuthHttp(configuredServer: () -> String): AuthHttp =
    AuthHttpAdapter(
        JdkHttpTransport(configuredServer),
        CallLimits(AUTH_CONNECT_TIMEOUT_MS, AUTH_READ_TIMEOUT_MS, AUTH_MAX_REPLY_BYTES),
    )

// The hand-off exchange takes its own limits: the reply holds a token and a sealed key package, so
// 4 KiB is ample, and the wait is up to 10 s to connect and 15 s to read. The logout that undoes a
// failed hand-off keeps small limits of its own, because nothing waits on it.
internal const val EXCHANGE_CONNECT_TIMEOUT_MS = 10_000
internal const val EXCHANGE_READ_TIMEOUT_MS = 15_000
internal const val EXCHANGE_MAX_REPLY_BYTES = 4096L
internal const val LOGOUT_CONNECT_TIMEOUT_MS = 5_000
internal const val LOGOUT_READ_TIMEOUT_MS = 10_000
internal const val LOGOUT_MAX_REPLY_BYTES = 1_024L

/**
 * The hand-off exchange transport: the platform client with the exchange limits. The saved address
 * is read from [configuredServer] on every request, as for the login transport.
 */
internal fun defaultExchangeHttp(configuredServer: () -> String): AuthHttp =
    AuthHttpAdapter(
        JdkHttpTransport(configuredServer),
        CallLimits(EXCHANGE_CONNECT_TIMEOUT_MS, EXCHANGE_READ_TIMEOUT_MS, EXCHANGE_MAX_REPLY_BYTES),
    )

/** The logout transport of the hand-off finish: a separate instance with the small logout limits. */
internal fun defaultLogoutHttp(configuredServer: () -> String): AuthHttp =
    AuthHttpAdapter(
        JdkHttpTransport(configuredServer),
        CallLimits(LOGOUT_CONNECT_TIMEOUT_MS, LOGOUT_READ_TIMEOUT_MS, LOGOUT_MAX_REPLY_BYTES),
    )

/** The real crypto service. */
internal fun defaultCryptoService(): CryptoService = CryptoServiceImpl()

/** The real key derivation. */
internal fun defaultKeyDerivation(): KeyDerivation = KdfImpl()

/** The key the session file is sealed to, from the platform keystore; it may throw. */
internal fun defaultSessionKey(): SecretKey = KeystoreSessionKey.get()

/** The file that holds the sealed session, inside the app files folder. */
internal fun authSessionFile(filesDir: File): File = File(filesDir, "session.vault")

/** The file that holds the sealed account keys, inside the app files folder. */
internal fun credentialsFile(filesDir: File): File = File(filesDir, "credentials.vault")

/**
 * Builds the auth service over the given address provider, session vault, transport, key
 * derivation and account key ports. The address provider is read by the service on every call.
 * The account-change guard is handed on when given; the service runs it before the keys are stored.
 * The device name provider is read by the service at each sign-in; a null answer sends no device name.
 */
internal fun buildAuthService(
    baseUrl: () -> String,
    vault: SessionVault,
    http: AuthHttp,
    keyDerivation: KeyDerivation,
    keyPorts: AccountKeyPorts?,
    accountChangeGuard: AccountChangeGuard? = null,
    deviceName: () -> String? = { null },
): ServerAuthService = ServerAuthService(
    baseUrl,
    http,
    keyDerivation,
    vault,
    keyPorts,
    guard = accountChangeGuard,
    deviceName = deviceName,
)

/** The sealed account keys file, built on first use: the credential vault over the keystore key. */
internal fun credentialVaultWiring(filesDir: File, keySupplier: () -> SecretKey): CredentialVault =
    CredentialFileVault(credentialsFile(filesDir), AesSessionSeal(CREDENTIAL_VAULT_PURPOSE, keySupplier))

/** The one session vault: the sealed session file, and a clear that also wipes the account keys. */
internal fun sessionVaultWiring(filesDir: File, keySupplier: () -> SecretKey, credentialVault: CredentialVault): SessionVault =
    KeysClearingSessionVault(
        FileSessionVault(authSessionFile(filesDir), AesSessionSeal(keySupplier)),
        credentialVault,
    )

/**
 * Wraps the guard provider so the auth services hold a guard that reads the provider at first
 * use, inside the store attempt: an unwired provider refuses the sign-in through the existing
 * key-store failure, it never crashes the app and never skips the clear.
 */
internal fun deferredAccountChangeGuard(readGuard: () -> AccountChangeGuard): AccountChangeGuard =
    object : AccountChangeGuard {
        private var delegateResolved = false
        private val delegate by lazy { readGuard().also { delegateResolved = true } }

        override val beforeStoreEntered: Boolean
            get() = delegateResolved && delegate.beforeStoreEntered

        override fun beforeStore(newAccountId: Long, previous: PreviousIdentity) {
            delegate.beforeStore(newAccountId, previous)
        }

        override fun commit() {
            delegate.commit()
        }

        override fun abandon() {
            delegate.abandon()
        }
    }

/** The fail-closed guard provider: while the app has not set one, reading it refuses the sign-in
 * through the existing key-store failure. The app replaces it once, before the first sign-in.
 * It lives here, not in the root, because the root gates allow no error calls and no literals. */
internal val unsetAccountChangeGuard: () -> AccountChangeGuard = {
    error("account-change guard provider not wired")
}

/** Refuses a second assignment of the guard provider: the provider is set once. */
internal fun refuseSecondGuardSet(): Nothing =
    error("the account-change guard provider is set once")
