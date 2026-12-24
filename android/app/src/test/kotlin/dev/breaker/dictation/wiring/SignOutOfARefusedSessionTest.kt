package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Sign out on a phone whose stored session the server refuses or the phone cannot read, through the real root. The
 * phone holds keys of a higher version than the server names, so a sign-in is refused until the sign-out cleared them.
 */
class SignOutOfARefusedSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { WaitingTakesRig(tmp.root) }
    private val phone: WaitingTakesRig.Phone get() = rig.phone
    private val address = "https://example.test"
    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val firstToken = "a".repeat(43)
    private val laterToken = "b".repeat(43)

    /** A queue that only counts; a clear empties it. */
    private class CountedQueue(var count: Int) : PhoneQueue {
        var asked = 0
        override fun requeueKeyConflicts(): Int = 0
        override fun waitingTakes(): Int {
            asked += 1
            return count
        }
        override fun conflictTakes(): Int = 0
        override fun clearAll() {
            count = 0
        }
    }

    private fun seedKeys() = credentialVaultWiring(tmp.root) { softwareKey }
        .saveKeys(AccountKeys(DataEncryptionKey(hrDekBytes()), BoxPrivateKey(hrBoxBytes())), 3)

    /** Stores the session record of [accountId], or a record that names no account when it is null. */
    private fun seedRecord(accountId: Long?) {
        val named = if (accountId == null) "" else ",\"account_id\":$accountId"
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { softwareKey }).save(
            "{\"user_id\":\"u-1\",\"username\":\"ada\",\"token\":\"$firstToken\",\"role\":\"user\"," +
                "\"scopes\":[\"transcribe\"],\"server\":\"$address\"$named}",
        )
    }

    /** Puts bytes that no key opens where the session file is; the first one is the version byte of a sealed file. */
    private fun seedUnreadableRecord() = authSessionFile(tmp.root).writeBytes(ByteArray(64) { (it * 7 + 1).toByte() })

    private fun seedTakes(count: Int): List<String> {
        val ids = (1..count).map { UUID(0L, it.toLong()).toString() }
        rig.rows += ids.map { TakeRow(it, "take $it") }
        return ids
    }

    /** With an owner on file: signs out, then lets account 7 in at a lower key version than the phone held. */
    private fun assertSignOutOpensTheWay(id: String) {
        assertFalse("app: the phone looks signed in", phone.root.sessionLive.liveNow())
        assertEquals("app: keys of a higher version refuse a sign-in", SignInReturnState.NOT_FINISHED, phone.signIn(7L, laterToken, 1))
        assertTrue("app: Sign out is not offered", phone.sync.accountStored())
        phone.signOut()
        assertFalse("app: Sign out is offered with nothing to clear", phone.sync.accountStored())
        assertFalse("app: the session file stays", authSessionFile(tmp.root).exists())
        assertFalse("app: the keys file stays", credentialsFile(tmp.root).exists())
        assertEquals("app: the owner of the waiting take", OwnerState.Known(7L), rig.ownerFile.read())
        assertEquals("app: the waiting take", listOf(id), rig.rows.map { it.id })

        rig.server.keyVersion = 1
        assertEquals("app: the sign-in after the sign-out", SignInReturnState.TAKEN, phone.signIn(7L, laterToken, 1))
        phone.settle()
        assertTrue("app: the phone does not look signed in", phone.root.sessionLive.liveNow())
        assertEquals("app: the take after the sign-in", listOf(StoredTake(id, 1, 7L)), rig.server.stored)
    }

    @Test
    fun `a session the server refuses can be signed out and the same person signs in below the held key version`() {
        rig.server.keyVersion = 3
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, firstToken, 3))
        phone.settle()
        assertTrue("app: a live session is stored", phone.sync.accountStored())
        rig.server.accounts.remove(firstToken)
        val id = phone.take(1)
        phone.settle()
        assertEquals("app: the push answer", listOf(401), rig.server.statuses)
        assertSignOutOpensTheWay(id)
    }

    @Test
    fun `a record that names no account can be signed out and the next sign-in succeeds`() {
        seedKeys()
        seedRecord(null)
        rig.ownerFile.write(7L)
        assertSignOutOpensTheWay(seedTakes(1).single())
    }

    @Test
    fun `a session file that does not open can be signed out and the next sign-in succeeds`() {
        seedKeys()
        seedUnreadableRecord()
        rig.ownerFile.write(7L)
        assertSignOutOpensTheWay(seedTakes(1).single())
    }

    @Test
    fun `keys without a session file can be signed out and the next sign-in succeeds`() {
        seedKeys()
        rig.ownerFile.write(7L)
        assertFalse("app: the seed stored a session", authSessionFile(tmp.root).exists())
        assertSignOutOpensTheWay(seedTakes(1).single())
    }

    /** A root whose every auth request gets [answer]; the requests are in [http]. */
    private fun rootOver(http: HrHttp): BreakerCompositionRoot = BreakerCompositionRoot(
        filesDir = tmp.root,
        historyStore = RecordingHistoryStore(),
        serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
        committer = FakeCommitter(),
        authHttp = { _ -> http },
        keyDerivation = { HrKeyDerivation() },
        keySupplier = { softwareKey },
        cryptoService = { HrFakeCrypto() },
    ).also { it.settingsStore.save(AppSettings().copy(serverUrl = address)) }

    private fun assertLogoutAnswerDoesNotMatter(answer: () -> AuthHttpReply) {
        seedKeys()
        seedRecord(7L)
        val http = HrHttp { answer() }
        val root = rootOver(http)
        val main = ManualMain()
        val background = ManualBackground()
        val markers = ClearMarkers(tmp.root)
        val queue = CountedQueue(2)
        val sync = SessionSync(root, tmp.root, markers, queue, true, main)
        sync.onRefused(checkNotNull(root.addressedSession()))
        main.drain()
        assertFalse("app: the refusal must end the live look", root.sessionLive.liveNow())
        assertTrue("app: Sign out is not offered", sync.accountStored())
        signOutAction(
            authService = root.authService,
            sessionLive = root.sessionLive,
            clearAll = { signOutClear(markers, { sync.signOutStep.clearWhenUnowned() }, { }, { }, { }) },
            refresh = { },
            pushForSignout = { },
            beforeLogout = { sync.signOutStep.recordOwner() },
            background = background,
            main = main,
        )()
        background.runAll()
        main.drain()
        assertEquals("app: the logout calls", listOf("$address/v1/auth/logout"), http.sent.map { it.url })
        assertFalse("app: the phone is not signed out", sync.accountStored())
        assertFalse("app: the phone looks signed in", root.sessionLive.liveNow())
        assertEquals("app: the takes of a named owner", 2, queue.count)
    }

    @Test
    fun `a logout the server answers with 401 ends signed out`() =
        assertLogoutAnswerDoesNotMatter { AuthHttpReply(401, ByteArray(0)) }

    @Test
    fun `a logout without an answer ends signed out`() =
        assertLogoutAnswerDoesNotMatter { throw IOException("no answer") }

    /** With no owner on file: the count names the takes, and the sign-out deletes them. */
    private fun assertNamedAndDeleted() {
        seedTakes(3)
        assertEquals("app: the takes that go", 3, phone.sync.unownedTakes())
        assertEquals("app: the takes that wait for an owner", 0, phone.sync.waitingTakes())
        phone.signOut()
        assertEquals("app: takes of nobody are kept", 0, rig.rows.size)
        assertEquals("app: an owner is guessed", OwnerState.None, rig.ownerFile.read())
        assertNull("app: a count with nothing stored", phone.sync.unownedTakes())
    }

    @Test
    fun `the takes beside a record that names no account are counted and go with the sign-out`() {
        seedRecord(null)
        assertNamedAndDeleted()
    }

    @Test
    fun `the takes beside a session file that does not open are counted and go with the sign-out`() {
        seedUnreadableRecord()
        assertNamedAndDeleted()
    }

    @Test
    fun `the takes beside keys alone are counted and go with the sign-out`() {
        seedKeys()
        assertNamedAndDeleted()
    }

    @Test
    fun `the takes beside a record that names its account are not counted and stay`() {
        seedRecord(7L)
        val ids = seedTakes(2)
        phone.root.sessionLive.setLive(false)
        assertNull("app: takes that stay are named as deleted", phone.sync.unownedTakes())
        phone.signOut()
        assertEquals("app: the takes after the sign-out", ids, rig.rows.map { it.id })
        assertEquals("app: the owner after the sign-out", OwnerState.Known(7L), rig.ownerFile.read())
    }

    @Test
    fun `there is no count with an owner on file or with nothing stored, and a count of none is one`() {
        assertFalse("app: a new phone has something to sign out of", phone.sync.accountStored())
        assertNull("app: nothing is stored", phone.sync.unownedTakes())
        seedRecord(null)
        assertEquals("app: no take waits, and the history goes all the same", 0, phone.sync.unownedTakes())
        seedTakes(2)
        assertEquals("app: both takes are counted", 2, phone.sync.unownedTakes())
        rig.ownerFile.write(7L)
        assertNull("app: an owner is on file", phone.sync.unownedTakes())
    }

    /** A failure means the question of a phone that looks signed in says that the history stays, and it is cleared. */
    @Test
    fun `the takes are counted while the session is live and its record cannot be read`() {
        rig.server.keyVersion = 3
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, firstToken, 3))
        phone.settle()
        seedTakes(2)
        rig.ownerFile.clear()
        assertNull("app: the control, the record names its account", phone.sync.unownedTakes())
        seedUnreadableRecord()
        assertTrue("app: the control, the phone looks signed in", phone.root.sessionLive.liveNow())
        assertEquals("app: the takes that go", 2, phone.sync.unownedTakes())
    }

    @Test
    fun `with sync off no take is counted and the queue is not asked`() {
        seedRecord(null)
        val queue = CountedQueue(2)
        val root = rootOver(HrHttp { throw IOException("no answer") })
        val counts = listOf(false, true).map { SessionSync(root, tmp.root, ClearMarkers(tmp.root), queue, it, ManualMain()).unownedTakes() }
        assertEquals("app: the count with sync off, then on", listOf<Int?>(0, 2), counts)
        assertEquals("app: the queue is opened for a drawing", 1, queue.asked)
    }

    /** A failure means a drawing of Home blocks the main thread while a sign-in waits for the network. */
    @Test
    fun `both answers come while a sign-in holds the auth service`() {
        seedRecord(null)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val root = rootOver(HrHttp {
            entered.countDown()
            release.await(30, TimeUnit.SECONDS)
            throw IOException("no answer")
        })
        val sync = SessionSync(root, tmp.root, ClearMarkers(tmp.root), CountedQueue(2), true, ManualMain())
        assertFalse("app: the live flag is read before the sign-in begins", root.sessionLive.liveNow())
        val threads = Executors.newFixedThreadPool(4) { task -> Thread(task, "stored-account-test").apply { isDaemon = true } }
        try {
            threads.submit(Callable { root.authService.login("ada", "pw".toCharArray()) })
            assertTrue("app: the sign-in does not reach the network", entered.await(10, TimeUnit.SECONDS))
            val waits = threads.submit(Callable { root.previousIdentity() })
            assertThrows(TimeoutException::class.java) { waits.get(200, TimeUnit.MILLISECONDS) }
            assertTrue("app: the stored account", threads.submit(Callable { sync.accountStored() }).get(10, TimeUnit.SECONDS))
            assertEquals("app: the count", 2, threads.submit(Callable { sync.unownedTakes() }).get(10, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            threads.shutdown()
            threads.awaitTermination(10, TimeUnit.SECONDS)
        }
    }
}
