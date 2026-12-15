package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.core.model.PhraseModel
import dev.breaker.dictation.core.model.TrainedPhraseModel
import dev.breaker.dictation.stt.ondevice.UserInstall
import dev.breaker.dictation.stt.ondevice.UserKeywordReason
import dev.breaker.dictation.stt.ondevice.UserKeywordStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The install bridge of the user keyword model: it runs as one block of the take worker, quiets idle listening
 * around the store and always lets it go again, passes the store's answer on without text, and answers busy without
 * touching anything. The slot is a typed fake; a real model archive cannot be built in the app test source set (no
 * archive writer is on its classpath), so the real store is only given a model whose digest does not match, which it
 * refuses before it writes. Not tried on a phone.
 */
class UserModelInstallTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val events: MutableList<String> = ArrayList()
    private val background = ManualBackground()
    private val slot = FakeSlot(events)
    private var busy = false
    private var pauseError: RuntimeException? = null
    private var resumeError: RuntimeException? = null

    private class FakeSlot(private val events: MutableList<String>) : UserKeywordSlot {
        var answer: UserInstall = UserInstall.Installed("digest", false)
        var removed: Boolean = true
        var error: RuntimeException? = null
        var received: TrainedPhraseModel? = null

        override fun install(model: TrainedPhraseModel): UserInstall {
            events.add("install")
            received = model
            error?.let { throw it }
            return answer
        }

        override fun remove(): Boolean {
            events.add("remove")
            error?.let { throw it }
            return removed
        }
    }

    private class RecordingGate(private val events: MutableList<String>) : IdleGate {
        override fun pause() {
            events.add("gate pause")
        }

        override fun nudge() {
            events.add("gate nudge")
        }
    }

    private class InlineMain : MainPost {
        override fun post(block: () -> Unit) = block()
    }

    private fun model(): TrainedPhraseModel =
        TrainedPhraseModel(PhraseKind.WAKE, PhraseModel(PhraseKind.WAKE, ByteArray(8) { 1 }, "0".repeat(64)), 15)

    private fun bridge(): UserModelInstall = UserModelInstall(
        background,
        slot,
        {
            events.add("pause")
            pauseError?.let { throw it }
        },
        {
            events.add("resume")
            resumeError?.let { throw it }
        },
        { busy },
    )

    private fun installAnswer(): UserModelInstallResult? {
        var answer: UserModelInstallResult? = null
        bridge().install(model()) { answer = it }
        background.runAll()
        return answer
    }

    private fun removeAnswer(): UserModelRemoval? {
        var answer: UserModelRemoval? = null
        bridge().remove { answer = it }
        background.runAll()
        return answer
    }

    @Test
    fun `an install is one block of the background and does nothing on the caller`() {
        var called = false
        bridge().install(model()) { called = true }
        assertEquals("app: the install ran before the take worker took it", emptyList<String>(), events)
        assertFalse("app: the install answered before the take worker ran", called)
        assertEquals("app: the install is not one block of the background", 1, background.pending)
        background.runAll()
        assertTrue("app: the install never answered", called)
    }

    @Test
    fun `an install quiets idle listening, installs, then lets idle listening go again`() {
        installAnswer()
        assertEquals("app: wrong order around the install", listOf("pause", "install", "resume"), events)
    }

    @Test
    fun `the model reaches the slot as it was given`() {
        val given = model()
        bridge().install(given) {}
        background.runAll()
        assertSame("app: the slot got another model", given, slot.received)
    }

    @Test
    fun `an installed answer carries whether the same model was already there`() {
        slot.answer = UserInstall.Installed("digest", false)
        assertEquals("app: a new install was not Installed(false)", UserModelInstallResult.Installed(false), installAnswer())
        slot.answer = UserInstall.Installed("digest", true)
        assertEquals("app: an unchanged install was not Installed(true)", UserModelInstallResult.Installed(true), installAnswer())
    }

    @Test
    fun `a refusal passes its reason on and idle listening is let go again`() {
        slot.answer = UserInstall.Refused(UserKeywordReason.DIGEST_MISMATCH)
        assertEquals(
            "app: the refusal reason was lost",
            UserModelInstallResult.Refused(UserKeywordReason.DIGEST_MISMATCH),
            installAnswer(),
        )
        assertEquals("app: idle listening was not let go again after a refusal", "resume", events.last())
    }

    @Test
    fun `a failure passes its reason on`() {
        slot.answer = UserInstall.Failed(UserKeywordReason.SWAP_FAILED)
        assertEquals("app: the failure reason was lost", UserModelInstallResult.Failed(UserKeywordReason.SWAP_FAILED), installAnswer())
    }

    @Test
    fun `a slot that throws answers failed with no reason and idle listening is let go again`() {
        slot.error = IllegalStateException("store")
        assertEquals("app: a throwing store was not Failed(null)", UserModelInstallResult.Failed(null), installAnswer())
        assertEquals("app: idle listening was not let go again after a throw", listOf("pause", "install", "resume"), events)
    }

    @Test
    fun `a pause that throws stops the install and idle listening is let go again`() {
        pauseError = IllegalStateException("gate")
        assertEquals("app: a throwing pause was not Failed(null)", UserModelInstallResult.Failed(null), installAnswer())
        assertFalse("app: the store was touched while idle listening could not be quieted", events.contains("install"))
        assertEquals("app: idle listening was not let go again", "resume", events.last())
    }

    @Test
    fun `a resume that throws does not lose the answer`() {
        resumeError = IllegalStateException("gate")
        slot.answer = UserInstall.Installed("digest", false)
        assertEquals("app: the answer was lost to a throwing resume", UserModelInstallResult.Installed(false), installAnswer())
    }

    @Test
    fun `while a take runs an install answers busy and touches nothing`() {
        busy = true
        assertEquals("app: a running take did not answer busy", UserModelInstallResult.Busy, installAnswer())
        assertEquals("app: a busy install touched the gate or the store", emptyList<String>(), events)
    }

    @Test
    fun `a removal quiets idle listening, removes, then lets idle listening go again`() {
        assertEquals("app: a removed model was not REMOVED", UserModelRemoval.REMOVED, removeAnswer())
        assertEquals("app: wrong order around the removal", listOf("pause", "remove", "resume"), events)
    }

    @Test
    fun `a removal that leaves something behind answers failed`() {
        slot.removed = false
        assertEquals("app: a partial removal was not FAILED", UserModelRemoval.FAILED, removeAnswer())
    }

    @Test
    fun `a removal that throws answers failed and idle listening is let go again`() {
        slot.error = IllegalStateException("store")
        assertEquals("app: a throwing removal was not FAILED", UserModelRemoval.FAILED, removeAnswer())
        assertEquals("app: idle listening was not let go again", "resume", events.last())
    }

    @Test
    fun `while a take runs a removal answers busy and touches nothing`() {
        busy = true
        assertEquals("app: a running take did not answer busy", UserModelRemoval.BUSY, removeAnswer())
        assertEquals("app: a busy removal touched the gate or the store", emptyList<String>(), events)
    }

    @Test
    fun `the real store refuses a model whose digest does not match and writes nothing`() {
        val store = UserKeywordStore(File(tmp.root, "user"))
        val real = UserModelInstall(background, StoreUserKeywordSlot(store), {}, {})
        var answer: UserModelInstallResult? = null
        real.install(model()) { answer = it }
        background.runAll()
        assertEquals(
            "app: the real store did not refuse the wrong digest",
            UserModelInstallResult.Refused(UserKeywordReason.DIGEST_MISMATCH),
            answer,
        )
        assertFalse("app: a refused install left a model folder", store.directory().exists())
    }

    @Test
    fun `the real store removes nothing and answers removed when no model is there`() {
        val real = UserModelInstall(background, StoreUserKeywordSlot(UserKeywordStore(File(tmp.root, "user"))), {}, {})
        var answer: UserModelRemoval? = null
        real.remove { answer = it }
        background.runAll()
        assertEquals("app: an empty store did not answer REMOVED", UserModelRemoval.REMOVED, answer)
    }

    @Test
    fun `the real store removes the installed folder and answers removed`() {
        val store = UserKeywordStore(File(tmp.root, "user"))
        val folder = store.directory()
        folder.mkdirs()
        File(folder, "leftover").writeText("x")
        val real = UserModelInstall(background, StoreUserKeywordSlot(store), {}, {})
        var answer: UserModelRemoval? = null
        real.remove { answer = it }
        background.runAll()
        assertEquals("app: the real store did not answer removed", UserModelRemoval.REMOVED, answer)
        assertFalse("app: a removal left the model folder behind", folder.exists())
    }

    @Test
    fun `the user keyword store is the one under the user folder of the files folder`() {
        val files = tmp.newFolder("files")
        assertEquals(
            "app: the install store is not the folder the keyword source reads",
            File(files, "user-keywords/current"),
            userKeywordStore(files).directory(),
        )
    }

    @Test
    fun `the app bridge quiets and wakes idle listening through the phrase handler`() {
        val handler = PhraseSendHandler(background, InlineMain(), NoPhraseStream)
        handler.idleGate = RecordingGate(events)
        var answer: UserModelInstallResult? = null
        userModelInstallFor(background, handler, tmp.newFolder("files")).install(model()) { answer = it }
        background.runAll()
        assertEquals("app: the app bridge did not reach the real store", UserModelInstallResult.Refused(UserKeywordReason.DIGEST_MISMATCH), answer)
        assertEquals("app: the phrase handler was not paused then nudged", listOf("gate pause", "gate nudge"), events)
        assertNotNull("app: no answer reached the caller", answer)
    }
}
