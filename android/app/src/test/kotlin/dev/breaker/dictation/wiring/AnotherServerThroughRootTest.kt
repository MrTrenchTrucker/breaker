package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AppSettings
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Account ids count from one on every server, so two people can have the same id on two servers. The queue of the first
 * must not reach the second, and one person at two addresses keeps it. A kept recording goes with the address: it is
 * dropped at a sign-in at another one, whoever signs in. The phone is the one of [WaitingTakesRig],
 * whose website sign-in always names the account ada; a session of bob is put in the session file.
 */
class AnotherServerThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { WaitingTakesRig(tmp.root) }
    private val phone get() = rig.phone
    private val firstToken = "a".repeat(43)
    private val laterToken = "b".repeat(43)
    private val firstAddress = "https://first.test"
    private val secondAddress = "https://second.test"
    private val nameplateFile by lazy { File(tmp.root, QueueNameplate.FILE_NAME) }

    private fun useServer(address: String) = phone.root.settingsStore.save(AppSettings().copy(serverUrl = address))

    /** Puts a session of bob, account 7 at the first address, in the session file. No server accepts its token. */
    private fun storeSessionOfBob() {
        val record = "{\"user_id\":\"bob\",\"username\":\"bob\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$firstAddress\",\"account_id\":7}"
        val key = SecretKeySpec(ByteArray(32) { 3 }, "AES")
        FileSessionVault(authSessionFile(tmp.root), AesSessionSeal(SESSION_VAULT_PURPOSE) { key }).save(record)
    }

    /** Bob has a refused take on the phone. The sign-in before it only puts account keys on the phone. */
    private fun takeOfBobWaits() {
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, firstToken, 1))
        phone.settle()
        useServer(firstAddress)
        storeSessionOfBob()
        phone.worker.onStart()
        phone.settle()
        phone.take(1)
        phone.settle()
        assertEquals("app: the push of bob", listOf(401), rig.server.statuses)
        assertEquals("app: the take of bob must wait", 1, rig.rows.size)
    }

    /** Ada, account 7 of the second address, signs in; nothing of bob may be on her server or in the queue. */
    private fun adaSignsInAndGetsNothing() {
        useServer(secondAddress)
        rig.server.keyVersion = 2
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, laterToken, 2))
        phone.settle()
        assertTrue("app: a take reached another person", rig.server.stored.isEmpty())
        assertTrue("app: another person takes over the queue", rig.rows.isEmpty())
        val own = phone.take(2)
        phone.settle()
        assertEquals("app: the take of the new person", listOf(StoredTake(own, 2, 7L)), rig.server.stored)
    }

    @Test
    fun `another person with the same id on another server gets nothing after a sign-out`() {
        takeOfBobWaits()
        phone.signOut()
        assertEquals("app: the sign-out keeps the take", 1, rig.rows.size)
        adaSignsInAndGetsNothing()
    }

    @Test
    fun `another person with the same id on another server gets nothing after a refused session`() {
        takeOfBobWaits()
        adaSignsInAndGetsNothing()
    }

    @Test
    fun `the same person at a new address keeps every take`() {
        useServer(firstAddress)
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, firstToken, 1))
        phone.settle()
        rig.server.accounts.remove(firstToken)
        rig.server.keyVersion = 2
        val ids = listOf(phone.take(1), phone.take(2))
        phone.settle()
        phone.signOut()
        useServer(secondAddress)
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, laterToken, 2))
        phone.settle()
        assertEquals("app: the takes on the server", ids.map { StoredTake(it, 2, 7L) }, rig.server.stored)
    }

    /** A take of the person in use failed and is kept for a retry; answers its audio. */
    private fun keptRecording(): FloatArray {
        val audio = FloatArray(8) { 0.5f }
        val kept = checkNotNull(phone.root.dictation.runner.kept)
        kept.takeBegins()
        kept.keep(audio)
        assertEquals("app: the take must be kept", KeptState.KEPT, phone.root.dictation.runner.keptState())
        return audio
    }

    @Test
    fun `another person with the same id on another server is not offered the recording`() {
        takeOfBobWaits()
        val audio = keptRecording()
        phone.signOut()
        adaSignsInAndGetsNothing()
        assertEquals("app: another person is offered the recording", KeptState.NONE, phone.root.dictation.runner.keptState())
        assertTrue("app: the audio must be overwritten", audio.all { it == 0.0f })
    }

    @Test
    fun `a sign-in of the same person at a new address drops the recording`() {
        useServer(firstAddress)
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, firstToken, 1))
        phone.settle()
        val audio = keptRecording()
        phone.signOut()
        useServer(secondAddress)
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, laterToken, 2))
        phone.settle()
        assertEquals("app: the recording of another address is offered", KeptState.NONE, phone.root.dictation.runner.keptState())
        assertTrue("app: the audio must be overwritten", audio.all { it == 0.0f })
    }

    @Test
    fun `a recording made before the first sign-in is offered to the first person who signs in`() {
        keptRecording()
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, firstToken, 1))
        phone.settle()
        assertEquals("app: the first person lost the recording", KeptState.KEPT, phone.root.dictation.runner.keptState())
    }

    @Test
    fun `nothing is sent while the queue cannot be named and the next run sends it`() {
        val block = File(tmp.root, QueueNameplate.FILE_NAME + ".tmp")
        assertTrue(File(block, "in-the-way").mkdirs())
        phone.signIn(7L, firstToken, 1)
        phone.settle()
        val first = phone.take(1)
        phone.settle()
        assertTrue("app: a take went out of a queue nobody is named on", rig.server.statuses.isEmpty())
        assertEquals("app: the take must wait", 1, rig.rows.size)

        assertTrue(block.renameTo(File(tmp.root, "moved-away")))
        val second = phone.take(2)
        phone.settle()
        assertEquals(listOf(first, second), rig.server.stored.map { it.id })
    }

    @Test
    fun `the sign-out step names the queue from the stored session`() {
        useServer(firstAddress)
        storeSessionOfBob()
        assertFalse(nameplateFile.exists())
        phone.sync.signOutStep.recordOwner()
        assertEquals("app: the name on the queue", "7\nbob", nameplateFile.readText())
        assertEquals("app: the owner of the queue", OwnerState.Known(7L), rig.ownerFile.read())
    }

    /** Signs ada in over a nameplate of bob, with a queue that notes its calls; answers the notes of the step after it. */
    private fun stepAfterSignIn(clearFails: Boolean): List<String> {
        phone.signIn(7L, firstToken, 1)
        nameplateFile.writeText("7\nbob")
        val events: MutableList<String> = mutableListOf()
        val queue = object : PhoneQueue {
            override fun requeueKeyConflicts(): Int {
                events += "requeue"
                return 0
            }

            override fun waitingTakes(): Int = 0
            override fun conflictTakes(): Int = 0
            override fun clearAll() = Unit
            override fun clearForAnother() {
                events += "clear"
                check(!clearFails) { "the queue cannot be cleared" }
            }
        }
        val worker = makeWorker(gate = {
            events += "drain"
            null
        })
        SessionSync(phone.root, tmp.root, phone.markers, queue, true, ManualMain()).sendAfterSignIn { worker }
        phone.root.rekey.signedIn()
        return events
    }

    @Test
    fun `the step after a sign-in clears the queue of another person before it puts anything back`() {
        assertEquals(listOf("clear", "requeue", "drain"), stepAfterSignIn(clearFails = false))
    }

    @Test
    fun `a queue that cannot be cleared does not leave the recording to another person`() {
        keptRecording()
        stepAfterSignIn(clearFails = true)
        assertEquals("app: another person is offered the recording", KeptState.NONE, phone.root.dictation.runner.keptState())
    }

    @Test
    fun `a clear that fails puts nothing back`() {
        assertEquals(listOf("clear", "drain"), stepAfterSignIn(clearFails = true))
        assertEquals("app: the queue changes hands without a clear", "7\nbob", nameplateFile.readText())
    }
}
