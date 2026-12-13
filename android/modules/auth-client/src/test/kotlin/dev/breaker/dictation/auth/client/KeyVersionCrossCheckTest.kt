package dev.breaker.dictation.auth.client

import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bound of the key step: the record already on disk against the key version the server
 * answered with. A stale record is one whose stored version is below the server's, a server that
 * went backwards is the case above, and the record's format is no bound at all - the bound reads
 * the version and nothing else, so a record's format can only ever be the vault's business.
 */
class KeyVersionCrossCheckTest {

    /** Plants a record at [version] in the store, the way a previous login leaves one. */
    private fun storedAt(kr: KeyRig, version: Int) {
        val keys = AccountKeys(
            DataEncryptionKey(ByteArray(32) { (it + 1).toByte() }),
            BoxPrivateKey(ByteArray(32) { (it + 2).toByte() }),
        )
        kr.credentials.saveKeys(keys, version)
        // the plant is the fixture, not the behaviour: the call log starts empty so an assertion
        // names only what the login under test did
        kr.credentials.calls.clear()
    }

    @Test
    fun `a stored version above the reply refuses with its own reason and touches nothing`() {
        // The refusal is its own name and not the
        // benign one for a local record that would not open, because the two have different causes
        // and different remedies. Nothing is stored and nothing is wiped: refusing destroys nothing.
        val kr = KeyRig()
        storedAt(kr, 9)
        kr.rig.answerSaltOk()
        kr.http.answer(200, keyedLoginBody("tok-k", 3))
        val failure = kr.failure()
        assertEquals(
            "the server went backwards, and the refusal names that",
            AuthFailureReason.KEY_VERSION_REGRESSED,
            failure.reason,
        )
        assertTrue(
            "the store was not touched: " + kr.credentials.calls,
            kr.credentials.calls.isEmpty(),
        )
    }

    @Test
    fun `a stored version below the reply drops the stale record before it is replaced`() {
        // The file is stale, so it is not served; it is dropped best
        // effort and the reply's keys are stored in its place.
        val kr = KeyRig()
        storedAt(kr, 2)
        kr.rig.answerSaltOk()
        kr.http.answer(200, keyedLoginBody("tok-k", 3))
        kr.login()
        assertKeysStored(kr, 3)
        assertEquals(
            "the stale record is dropped before the reply's keys are stored",
            listOf("wipeAll", "saveKeys"),
            kr.credentials.calls,
        )
    }

    @Test
    fun `a stale record that will not drop still lets the login through`() {
        // The drop is best effort: a refusal of the wipe is not a refusal of
        // the login, because the store that follows overwrites the stale record anyway.
        val kr = KeyRig()
        storedAt(kr, 2)
        kr.credentials.wipeFailure = IllegalStateException("the stale record did not drop")
        kr.rig.answerSaltOk()
        kr.http.answer(200, keyedLoginBody("tok-k", 3))
        kr.login()
        assertKeysStored(kr, 3)
    }

    @Test
    fun `a record that will not be read at all is still a keys unreadable failure`() {
        // The control: with no record on disk and a reply whose keys do not
        // open, the refusal is the local read failure and never the regression reason, so the two
        // names cannot be confused for one another.
        val kr = KeyRig()
        val changed = keyWrappedDek()
        changed[40] = (changed[40].toInt() xor 1).toByte()
        kr.rig.answerSaltOk()
        kr.http.answer(200, loginReplyWithKeysBody("tok-k", changed, keyWrappedBox(), keyPublic(), 3))
        val failure = kr.failure()
        assertEquals(
            "a local record that will not open names the local failure",
            AuthFailureReason.KEYS_UNREADABLE,
            failure.reason,
        )
    }
}