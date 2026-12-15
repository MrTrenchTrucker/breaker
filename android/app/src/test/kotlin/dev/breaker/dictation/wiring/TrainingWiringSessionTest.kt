package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.training.client.BeginResult
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The session of the training wiring: the same account gets the same parts, nobody signed in gets none, another account
 * gets its own parts and ends the take of the old one, forgetSession drops the parts and ends a running take without
 * touching a file, and the account-change clear removes the folder. Observed through the kit's source events
 * ("source start" and "source stop"), which the microphone wrapper writes when a take begins and ends.
 * TrainingWiringClearSessionTest is not repeated here; this class adds the folder and the take checks.
 * The clear fires the process-wide hook, so each test resets it before and after. Real files in a temporary folder.
 */
class TrainingWiringSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val kit by lazy { TrainingWiringKit(tmp.root) }

    @Before
    fun resetHookBefore() {
        TrainingClearHook.reset()
    }

    @After
    fun resetHookAfter() {
        TrainingClearHook.reset()
    }

    @Test
    fun `the same account asked twice gets the same session`() {
        val w = kit.wiring()
        val first = checkNotNull(w.session())
        assertSame("app: the same account was given new parts", first, checkNotNull(w.session()))
    }

    @Test
    fun `with nobody signed in there is no session`() {
        kit.account = null
        assertNull("app: a session was given with nobody signed in", kit.wiring().session())
    }

    @Test
    fun `another account gets its own session and the take of the old account is ended`() {
        val w = kit.wiring()
        val first = checkNotNull(w.session())
        assertEquals("app: the take did not begin", BeginResult.STARTED, first.guided.begin(PhraseKind.WAKE))
        assertEquals("app: the take did not start the source", listOf("source start"), kit.events)
        kit.account = 8L
        val second = checkNotNull(w.session())
        assertNotSame("app: another account got the first account's parts", first, second)
        assertEquals("app: the parts do not name the new account", 8L, second.accountId)
        assertEquals("app: the take of the old account was not ended", listOf("source start", "source stop"), kit.events)
    }

    @Test
    fun `forgetSession drops the held parts and ends a running take and no file is touched`() {
        val w = kit.wiring()
        val id: String = kit.put(w)
        val first = checkNotNull(w.session())
        assertEquals("app: the take did not begin", BeginResult.STARTED, first.guided.begin(PhraseKind.WAKE))
        w.forgetSession()
        assertEquals("app: forgetSession did not end the running take", listOf("source start", "source stop"), kit.events)
        val sample = File(kit.folderOf(7L), "wake/$id.wav")
        assertTrue("app: forgetSession removed a sample file", sample.isFile)
        val second = checkNotNull(w.session())
        assertNotSame("app: forgetSession kept the held parts", first, second)
        assertEquals("app: the sample is not listed after forgetSession", listOf(id), second.store.list(PhraseKind.WAKE))
    }

    @Test
    fun `forgetSession with no take running and nothing held ends nothing`() {
        val w = kit.wiring()
        w.forgetSession()
        w.forgetSession()
        assertEquals("app: forgetSession with nothing running touched the source", emptyList<String>(), kit.events)
    }

    @Test
    fun `the account-change clear removes the folder, ends a running take and the next session is a new object`() {
        val w = kit.wiring()
        val first = checkNotNull(w.session())
        kit.put(w)
        assertEquals("app: the take did not begin", BeginResult.STARTED, first.guided.begin(PhraseKind.WAKE))
        w.clearForAccountChange()
        assertEquals("app: the clear did not end the running take", listOf("source start", "source stop"), kit.events)
        assertFalse("app: the training folder survived the account-change clear", File(tmp.root, TRAINING_FOLDER).exists())
        val second = checkNotNull(w.session())
        assertNotSame("app: the account kept its session after the clear", first, second)
        assertEquals("app: samples survived the clear", emptyList<String>(), second.store.list(PhraseKind.WAKE))
    }
}
