package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.File
import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Another person signs in by password over the real root, the real files and the real guard, and the process ends while
 * the server is asked to log out the session of the first person. The files hold the keys and the session of the
 * second person, and no clear is left for the next start.
 */
class EarlierLogoutCutShortTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** Stands for the end of the process: nothing in the app catches it. */
    private class ProcessEnds : Error("the process ends here")

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val firstDataKey = ByteArray(32) { 7 }
    private val markers by lazy { ClearMarkers(tmp.root) }
    private val ownerFile by lazy { LocalOwnerFile(File(tmp.root, LocalOwnerFile.FILE_NAME)) }

    /** The transport of the second person's sign-in; the logout request ends the process. */
    private val http = HrHttp { url ->
        val salt = Base64.getEncoder().encodeToString(ByteArray(16))
        when {
            url.endsWith("/v1/auth/salt") -> AuthHttpReply(
                200,
                ("""{"salt":"$salt","kdf_params":{"memory_kib":65536,"iterations":3,"parallelism":1},""" +
                    """"kdf_version":1}""").toByteArray(),
            )
            url.endsWith("/v1/auth/login") ->
                AuthHttpReply(200, """{"token":"tok-9","role":"user","key_version":0,"account_id":9}""".toByteArray())
            else -> throw ProcessEnds()
        }
    }

    private fun root(): BreakerCompositionRoot =
        BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(http, 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
        ).also {
            it.accountChangeGuard = {
                LocalAccountChangeGuard(
                    ownerFile = ownerFile,
                    markerFile = markers.signInMarkerFile,
                    clearQueue = { },
                    clearCursor = { },
                    clearRows = { },
                    clearTombstones = { },
                    clearTraining = { },
                )
            }
            it.settingsStore.save(AppSettings().copy(serverUrl = address))
        }

    /** The files as the first person, account 7, leaves them: keys, session and owner. */
    private fun seedFirstPerson(built: BreakerCompositionRoot) {
        built.credentialVault.saveKeys(
            AccountKeys(DataEncryptionKey(firstDataKey), BoxPrivateKey(ByteArray(32) { 8 })),
            3,
            PreviousKeySlot.Drop,
        )
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal { softwareKey }).save(
            "{\"user_id\":\"u-7\",\"username\":\"alice\",\"token\":\"tok-7\",\"role\":\"user\"," +
                "\"scopes\":[\"transcribe\"],\"server\":\"$address\",\"account_id\":7}",
        )
        ownerFile.write(7L)
    }

    @Test
    fun `a process that ends in the logout of the first person leaves the keys and the session of the second`() {
        val built = root()
        seedFirstPerson(built)
        assertEquals("wiring: the first person is signed in", 7L, accountOf(built))

        assertThrows(ProcessEnds::class.java) {
            built.authService.login("bob", "a-very-long-password".toCharArray())
        }

        val logout = http.sent.last()
        assertEquals("$address/v1/auth/logout", logout.url)
        assertEquals("Bearer tok-7", logout.headers.single { it.first == "Authorization" }.second)
        val next = root()
        assertFalse(
            "wiring: the keys are not those of the first person",
            next.credentialVault.readKeys()!!.keys.dek.bytes.contentEquals(firstDataKey),
        )
        assertEquals("wiring: the session is that of the second person", 9L, accountOf(next))
        assertEquals("tok-9", next.authService.currentSession()?.token)
        assertEquals("wiring: the owner is the second person", OwnerState.Known(9L), ownerFile.read())
        assertFalse("wiring: no clear is left for the next start", markers.signInClearMarkerIsSet())
    }

    private fun accountOf(built: BreakerCompositionRoot): Long? =
        (built.previousIdentity() as? PreviousIdentity.Known)?.accountId
}
