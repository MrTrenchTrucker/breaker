package dev.breaker.dictation.wiring

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Takes that wait on the phone while the account keys change, from the refusal to the push that is stored, through the
 * wiring of the application class. The queue is a stand-in with the rules of the sync module; see [WaitingTakesRig].
 */
class WaitingTakesThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val rig by lazy { WaitingTakesRig(tmp.root) }
    private val firstToken = "a".repeat(43)
    private val laterToken = "b".repeat(43)
    private val otherToken = "c".repeat(43)

    /** Stands for the Settings screen; the session side holds it weakly, so the test keeps it. */
    private val settingsScreen = Any()

    /** Stands for the sign-in block under the Settings screen, kept here for the same reason. */
    private val signInBlock = Any()

    private fun signedIn(): WaitingTakesRig.Phone {
        assertEquals(SignInReturnState.TAKEN, rig.phone.signIn(7L, firstToken, 1))
        rig.phone.settle()
        return rig.phone
    }

    /** The password changes on another device: the server drops the session of this phone and wants newer keys. */
    private fun passwordChangesElsewhere() {
        rig.server.accounts.remove(firstToken)
        rig.server.keyVersion = 2
    }

    @Test
    fun `a refused session ends the signed-in look and the same person sends the take once with the newer keys`() {
        val phone = signedIn()
        val drawn = phone.redraws
        passwordChangesElsewhere()
        val id = phone.take(1)
        phone.settle()
        assertEquals("app: the push answer", listOf(401), rig.server.statuses)
        assertFalse("app: the phone keeps looking signed in", phone.root.sessionLive.liveNow())
        assertTrue("app: Home is not drawn again after the refusal", phone.redraws > drawn)
        assertNotNull("app: the refusal removed the stored session", phone.root.addressedSession())
        assertEquals("app: the take must wait", 1, phone.sync.waitingTakes())

        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, laterToken, 2))
        phone.settle()
        assertEquals("app: the take after the sign-in", listOf(StoredTake(id, 2, 7L)), rig.server.stored)
        assertTrue("app: the phone does not look signed in", phone.root.sessionLive.liveNow())
        assertEquals("app: nothing may wait", 0, phone.sync.waitingTakes())

        phone.worker.onStart()
        phone.settle()
        assertEquals("app: the take must be sent once", 1, rig.server.stored.size)
    }

    @Test
    fun `Settings is drawn again when the session ends and not for a park or a sign-in`() {
        val phone = signedIn()
        val liveAtDraw = mutableListOf<Boolean>()
        phone.sync.showSettings(settingsScreen) { liveAtDraw += phone.root.sessionLive.liveNow() }
        rig.server.keyVersion = 2
        phone.take(1)
        phone.settle()
        assertEquals("app: a park draws Settings", emptyList<Boolean>(), liveAtDraw)
        passwordChangesElsewhere()
        phone.take(2)
        phone.settle()
        assertEquals("app: Settings after the refusal", listOf(false), liveAtDraw)
        phone.signIn(7L, laterToken, 2)
        phone.settle()
        assertEquals("app: a sign-in draws Settings from here", listOf(false), liveAtDraw)
        phone.sync.endOnThisPhone()
        phone.settle()
        assertEquals("app: Settings after the session ended on the phone", listOf(false, false), liveAtDraw)
    }

    @Test
    fun `the sign-in block is drawn again beside Settings when the session ends`() {
        val phone = signedIn()
        val drawn = mutableListOf<String>()
        phone.sync.showSettings(settingsScreen) { drawn += "settings " + phone.root.sessionLive.liveNow() }
        phone.sync.showSignIn(signInBlock) { drawn += "block " + phone.root.sessionLive.liveNow() }
        phone.sync.endOnThisPhone()
        phone.settle()
        assertEquals("app: both parts of the Settings screen must read the ended session", listOf("settings false", "block false"), drawn)
    }

    @Test
    fun `a take refused for its key version is named on Home and sent once after a sign-in with newer keys`() {
        val phone = signedIn()
        rig.server.keyVersion = 2
        val drawn = phone.redraws
        val id = phone.take(1)
        phone.settle()
        assertEquals("app: the push answer", listOf(409), rig.server.statuses)
        assertEquals("app: the refused take must be counted", 1, phone.sync.refusedTakes())
        assertEquals("app: the refused take can be sent, so it waits", 1, phone.sync.waitingTakes())
        assertTrue("app: Home is not drawn again after the park", phone.redraws > drawn)
        phone.worker.onStart()
        phone.settle()
        assertEquals("app: a parked take must not be sent again by a drain", 1, rig.server.statuses.size)

        assertEquals(SignInReturnState.TAKEN, phone.signIn(7L, laterToken, 2))
        phone.settle()
        assertEquals("app: the take after the sign-in", listOf(StoredTake(id, 2, 7L)), rig.server.stored)
        assertEquals("app: no take may stay refused", 0, phone.sync.refusedTakes())
    }

    @Test
    fun `a second refusal parks the take again and only the next key version sends it`() {
        val phone = signedIn()
        rig.server.keyVersion = 3
        val id = phone.take(1)
        phone.settle()
        phone.signIn(7L, laterToken, 2)
        phone.settle()
        assertEquals("app: one push for each key version", listOf(409, 409), rig.server.statuses)
        assertEquals("app: the take must be named again", 1, phone.sync.refusedTakes())
        phone.root.rekey.signedIn()
        phone.settle()
        assertEquals("app: the same key version must not send it again", 2, rig.server.statuses.size)

        phone.signIn(7L, otherToken, 3)
        phone.settle()
        assertEquals("app: the take at the newest version", listOf(StoredTake(id, 3, 7L)), rig.server.stored)
    }

    @Test
    fun `takes that wait over a sign-out are sent once when the same person signs in`() {
        val phone = signedIn()
        passwordChangesElsewhere()
        val ids = listOf(phone.take(1), phone.take(2))
        phone.settle()
        phone.signOut()
        assertEquals("app: the takes after the sign-out", ids, rig.rows.map { it.id })

        phone.signIn(7L, laterToken, 2)
        phone.settle()
        assertEquals("app: the takes on the server", ids.map { StoredTake(it, 2, 7L) }, rig.server.stored)
        assertTrue("app: a sent take stays queued", rig.rows.isEmpty())
    }

    @Test
    fun `another person never sends the takes of the first after a sign-out`() {
        val phone = signedIn()
        passwordChangesElsewhere()
        phone.take(1)
        phone.settle()
        phone.signOut()
        phone.signIn(8L, otherToken, 2)
        phone.settle()
        assertTrue("app: a take reached another account", rig.server.stored.isEmpty())
        assertTrue("app: another person takes over the queue", rig.rows.isEmpty())
        assertEquals("app: the owner of the queue", OwnerState.Known(8L), rig.ownerFile.read())
    }

    @Test
    fun `another person never sends the takes of the first after a refused session`() {
        val phone = signedIn()
        passwordChangesElsewhere()
        phone.take(1)
        phone.settle()
        phone.signIn(8L, otherToken, 2)
        phone.settle()
        assertTrue("app: a take reached another account", rig.server.stored.isEmpty())
        assertTrue("app: another person takes over the queue", rig.rows.isEmpty())
    }

    @Test
    fun `a take another person saves before the first check of the queue is sent once and nothing of the first is`() {
        val phone = signedIn()
        passwordChangesElsewhere()
        phone.take(1)
        phone.settle()
        assertTrue("app: the queue has no name", File(tmp.root, QueueNameplate.FILE_NAME).exists())
        val step = phone.root.rekey.afterSignIn
        val own = mutableListOf<String>()
        phone.root.rekey.afterSignIn = {
            own += phone.take(2)
            step()
        }
        phone.signIn(8L, otherToken, 2)
        assertEquals("app: the take of the new person before the drain", own, rig.rows.map { it.id })
        phone.settle()
        assertEquals("app: the takes on the server", own.map { StoredTake(it, 2, 8L) }, rig.server.stored)
        assertEquals("app: the new person saved one take", 1, own.size)
        assertTrue("app: a sent take stays queued", rig.rows.isEmpty())
    }

    @Test
    fun `another person who signs in between two pushes of a run receives neither take`() {
        val phone = signedIn()
        val first = phone.take(1)
        phone.take(2)
        rig.server.duringNextCall = { phone.signIn(8L, otherToken, 1) }
        phone.settle()
        assertEquals("app: the takes on the server", listOf(StoredTake(first, 1, 7L)), rig.server.stored)
    }

    @Test
    fun `a sign-out killed after its marker keeps the takes over the next start and the same person sends them`() {
        val phone = signedIn()
        passwordChangesElsewhere()
        val id = phone.take(1)
        phone.settle()
        phone.signOut(killedAfterMarker = true)
        assertTrue("app: the marker must be set when the process ends", phone.markers.signOutClearMarkerIsSet())

        rig.restart()
        rig.phone.startUp()
        assertFalse("app: the start must finish the sign-out", rig.phone.markers.signOutClearMarkerIsSet())
        assertEquals("app: the takes after the start", listOf(id), rig.rows.map { it.id })
        rig.phone.signIn(7L, laterToken, 2)
        rig.phone.settle()
        assertEquals("app: the take after the sign-in", listOf(StoredTake(id, 2, 7L)), rig.server.stored)
    }
}
