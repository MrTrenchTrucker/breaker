package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.BeginResult
import dev.breaker.dictation.training.client.StoreResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The training wiring's accounts: one folder and one ledger per signed-in account, the account found from its stored
 * identity, and what an account change does to the parts. The delete calls are in TrainingWiringDeleteTest. Typed
 * fakes only; not tried on a phone.
 */
class TrainingWiringTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val kit by lazy { TrainingWiringKit(tmp.root) }

    @Test
    fun `with nobody signed in there is no session and nothing is written`() {
        kit.account = null
        assertNull("app: a session was made with nobody signed in", kit.wiring().session())
        assertFalse("app: the training folder was made with nobody signed in", File(tmp.root, TRAINING_FOLDER).exists())
    }

    @Test
    fun `building the parts writes no file and sends nothing`() {
        kit.wiring().session()
        assertEquals("app: building the parts touched the server or the model", emptyList<String>(), kit.events)
        assertFalse("app: building the parts made a folder", File(tmp.root, TRAINING_FOLDER).exists())
    }

    @Test
    fun `the samples of an account are stored under its own folder`() {
        val w = kit.wiring()
        val id = kit.put(w)
        assertTrue("app: the sample is not under the folder of the account", File(kit.folderOf(7L), "wake/$id.wav").isFile)
    }

    @Test
    fun `the same account gets the same parts and another account gets its own`() {
        val w = kit.wiring()
        val first = checkNotNull(w.session())
        assertSame("app: the same account was given new parts", first, w.session())
        kit.account = 8L
        val second = checkNotNull(w.session())
        assertNotSame("app: another account was given the first account's parts", first, second)
        assertEquals("app: the parts do not name the account", 8L, second.accountId)
    }

    @Test
    fun `another account never sees the samples of the first and the first still has them`() {
        val w = kit.wiring()
        val id = kit.put(w)
        kit.account = 8L
        assertEquals("app: another account sees the first account's samples", emptyList<String>(), kit.store(w).list(PhraseKind.WAKE))
        assertEquals("app: another account counts the first account's samples", 0, checkNotNull(w.session()).guided.progress(PhraseKind.WAKE).have)
        kit.account = 7L
        assertEquals("app: the first account lost its samples", listOf(id), kit.store(w).list(PhraseKind.WAKE))
    }

    @Test
    fun `the owed server delete of one account is not the owed delete of another`() {
        val w = kit.wiring()
        assertTrue(kit.store(w).setServerDeletePending(true) is StoreResult.Ok)
        kit.account = 8L
        assertFalse("app: another account inherited the owed server delete", kit.store(w).serverDeletePending())
        kit.account = 7L
        assertTrue("app: the first account lost its owed server delete", kit.store(w).serverDeletePending())
    }

    @Test
    fun `an account change ends the recording of the account that was there`() {
        val w = kit.wiring()
        assertEquals(BeginResult.STARTED, checkNotNull(w.session()).guided.begin(PhraseKind.WAKE))
        kit.account = 8L
        w.session()
        assertTrue("app: the old recording was not ended", kit.events.contains("source stop"))
    }

    @Test
    fun `the account id is the one of a known stored identity and nothing for any other`() {
        assertEquals("app: a known identity did not give its id", 42L, accountIdOf(PreviousIdentity.Known(42L)))
        assertNull("app: an unreadable record gave an account", accountIdOf(PreviousIdentity.Unknown))
        assertNull("app: no record gave an account", accountIdOf(PreviousIdentity.None))
    }
}
