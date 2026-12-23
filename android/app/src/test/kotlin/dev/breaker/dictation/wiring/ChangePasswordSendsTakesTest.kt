package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A password change on this phone while a take goes out: the server takes the change first and refuses the take for its
 * key version. The step after a sign-in then sends the take, through the real root and the handler the mount builds. The
 * queue is the stand-in of [WaitingTakesRig]. The mount line itself is held by `SessionSyncWiringGateTest`.
 */
class ChangePasswordSendsTakesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { WaitingTakesRig(tmp.root) }
    private val phone get() = rig.phone

    /** Counts the steps after a sign-in that run from here on; each one does its work as before. */
    private var steps = 0

    private fun signedIn() {
        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, "a".repeat(43), 1))
        phone.settle()
        val step = phone.root.rekey.afterSignIn
        phone.root.rekey.afterSignIn = {
            steps += 1
            step()
        }
    }

    /** Parks a take at the key version of the phone: the account has a newer one, from another device. */
    private fun takeIsParked() {
        rig.server.keyVersion = 2
        phone.take(1)
        phone.settle()
        assertEquals("app: the push answer", listOf(409), rig.server.statuses)
        assertEquals("app: the take must be parked", 1, phone.sync.refusedTakes())
    }

    private fun assertNothingRan() {
        assertEquals("app: a change that is not done ran the step", 0, steps)
        assertEquals("app: the take must stay parked", 1, phone.sync.refusedTakes())
        assertEquals("app: nothing more may be sent", listOf(409), rig.server.statuses)
    }

    /** A failure here means a take refused during the change waits for a sign-out and a sign-in. */
    @Test
    fun `a take refused while the password changes is sent once at the new key version`() {
        signedIn()
        var parkedDuringChange = 0
        rig.duringChange = {
            phone.settle()
            parkedDuringChange = phone.sync.refusedTakes()
        }
        val answers = phone.changePassword()
        val id = phone.take(1)
        phone.settle()

        assertEquals("app: the take must be refused during the change", 1, parkedDuringChange)
        assertEquals("app: the screen", listOf("done"), answers)
        assertEquals("app: the take after the change", listOf(StoredTake(id, 2, 7L)), rig.server.stored)
        assertEquals("app: one refusal, one push that is stored", listOf(409, 204), rig.server.statuses)
        assertEquals("app: nothing may wait", 0, phone.sync.waitingTakes())

        phone.worker.onStart()
        phone.settle()
        assertEquals("app: the take must be sent once", 1, rig.server.stored.size)
    }

    @Test
    fun `a done change runs the finish and then the step, each once and on the background`() {
        signedIn()
        val events = mutableListOf<String>()
        val step = phone.root.rekey.afterSignIn
        phone.root.rekey.afterSignIn = {
            events += "step"
            step()
        }
        val answers = phone.changePassword(finish = {
            events += "finish"
            phone.root.rekey.finish()
        })
        assertTrue("app: the change ran on the thread of the tap", events.isEmpty())
        phone.settle()
        assertEquals("app: the order after the change", listOf("finish", "step"), events)
        assertEquals("app: the screen", listOf("done"), answers)
    }

    @Test
    fun `a wrong current password and a failed change put nothing back`() {
        signedIn()
        takeIsParked()
        rig.changeStatus = 401
        val wrong = phone.changePassword()
        phone.settle()
        assertEquals("app: the screen", listOf("wrong current"), wrong)
        assertNothingRan()

        rig.changeStatus = 500
        val failed = phone.changePassword()
        phone.settle()
        assertEquals("app: the screen", listOf("failed"), failed)
        assertNothingRan()
    }

    @Test
    fun `a held change puts nothing back`() {
        signedIn()
        takeIsParked()
        val keys = AccountKeys(DataEncryptionKey(hrDekBytes()), BoxPrivateKey(hrBoxBytes()))
        phone.root.credentialVault.saveKeys(keys, 2, PreviousKeySlot.Set(1, ByteArray(32) { 6 }))
        val answers = phone.changePassword()
        phone.settle()
        assertEquals("app: the screen", listOf("held"), answers)
        assertNothingRan()
    }

    @Test
    fun `a step that throws changes no answer on the screen`() {
        signedIn()
        phone.root.rekey.afterSignIn = { throw IllegalStateException("no drain") }
        val answers = phone.changePassword()
        phone.settle()
        assertEquals("app: the screen", listOf("done"), answers)
    }
}
