package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The account-change clear of the training wiring: after it, the same account gets a new session, its store lists
 * no sample of any kind, and no sample file is left in its folder. The control asks twice before the clear and gets
 * the same object back, so a wiring that always builds a new session cannot pass the clear test by accident.
 * Real files in a temporary folder, the shared kit for the wiring. Not tried on a phone.
 */
class TrainingWiringClearSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `asking twice for the same account before a clear returns the same session object`() {
        val kit = TrainingWiringKit(tmp.root)
        kit.account = ACCOUNT
        val wiring = kit.wiring()
        val first = checkNotNull(wiring.session())
        val second = checkNotNull(wiring.session())
        assertSame("app: the same account got a new session before any clear", first, second)
    }

    @Test
    fun `after the account-change clear the same account gets a new session object`() {
        val kit = TrainingWiringKit(tmp.root)
        kit.account = ACCOUNT
        val wiring = kit.wiring()
        val first = checkNotNull(wiring.session())
        val sampleId = kit.put(wiring)
        assertTrue("app: the sample was not on disk before the clear", sampleOnDisk(kit, sampleId))

        wiring.clearForAccountChange()
        val second = checkNotNull(wiring.session())

        assertNotSame("app: the same account kept its session after the account-change clear", first, second)
        PhraseKind.entries.forEach { kind ->
            assertTrue("app: a sample of kind $kind survived the account-change clear", second.store.list(kind).isEmpty())
        }
        assertFalse("app: the old sample file of the account survived the account-change clear", sampleOnDisk(kit, sampleId))
    }

    private fun sampleOnDisk(kit: TrainingWiringKit, sampleId: String): Boolean =
        kit.folderOf(ACCOUNT).walkTopDown().any { it.isFile && it.nameWithoutExtension == sampleId }

    private companion object {
        const val ACCOUNT: Long = 7L
    }
}
