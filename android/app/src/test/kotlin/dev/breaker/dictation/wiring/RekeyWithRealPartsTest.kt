package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.core.model.StoredAccountKeys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A password change and the finish after it, with the real root, key services, record keys, key file, re-seal
 * pass, uploader and pull transport over one fake server that keeps rows and wrapped keys.
 */
class RekeyWithRealPartsTest : RekeyRealPartsFixture() {
    private fun assertEveryRowOpens(built: BreakerCompositionRoot, version: Int) {
        for ((clientId, row) in ada.rows) {
            assertEquals("wiring: the row version", version, row.keyVersion)
            val opened = recordKeys(built).open(clientId, row.keyVersion, row.encrypted)
            assertNotNull("wiring: the row opens with the key of the account", opened)
            assertArrayEquals("wiring: the row gives its own text", text(clientId), opened)
        }
    }

    private fun assertFinished(built: BreakerCompositionRoot) {
        assertNull("wiring: the server holds no previous key", ada.previousWrapped)
        assertFalse("wiring: a login answer carries no previous key", ada.loginJson("t").contains("prev_wrapped_dek"))
        assertFalse("wiring: the phone holds no previous key", auth(built).hasUnfinishedRekey())
    }

    @Test
    fun `the finish after a change seals the older rows with the new key`() {
        val built = signedInWithRows()
        assertEquals(2, change(built, "first", "second"))
        assertTrue("wiring: the change keeps the previous key", auth(built).hasUnfinishedRekey())
        assertNotNull(ada.previousWrapped)

        built.rekey.finish()

        assertEquals(ids.size, ada.rows.size)
        assertEveryRowOpens(built, 2)
        assertFinished(built)
    }

    @Test
    fun `the finish runs with every sync part of the root absent`() {
        val built = signedInWithRows()
        val parts = built.sealedSync(false)
        assertNull("wiring: no record keys with sync off", parts.keys)
        assertNull("wiring: no pending fetch with sync off", parts.pending)
        change(built, "first", "second")

        built.rekey.finish()

        assertEveryRowOpens(built, 2)
        assertFinished(built)
    }

    @Test
    fun `a row sealed with the previous key is sealed again and opens with the new one`() {
        val built = signedInWithRows(ids.take(1))
        val before = ada.rows.getValue(ids[0]).encrypted
        change(built, "first", "second")
        assertNull("wiring: the new key alone does not open it", recordKeys(built).open(ids[0], 2, before))

        built.rekey.finish()

        assertFalse(before == ada.rows.getValue(ids[0]).encrypted)
        assertEveryRowOpens(built, 2)
    }

    @Test
    fun `a finish cut by the network goes on at the next start and a later change works`() {
        val built = signedInWithRows()
        change(built, "first", "second")
        server.cutAfterUploads = 1

        built.rekey.finish()

        assertEquals("wiring: one row is sealed and none is lost", listOf(1, 1, 2), versions().sorted())
        assertTrue("wiring: the phone holds the previous key", auth(built).hasUnfinishedRekey())
        assertNotNull("wiring: the server holds the previous key", ada.previousWrapped)

        server.cutAfterUploads = null
        val again = root()
        finishRekeyAtStart(ClearMarkers(tmp.root), InlineBackground) { again.rekey.finish() }

        assertEveryRowOpens(again, 2)
        assertFinished(again)
        assertEquals(3, change(again, "second", "third"))
        again.rekey.finish()
        assertEveryRowOpens(again, 3)
        assertFinished(again)
    }

    @Test
    fun `the start finish runs nothing with an unfinished clear and sends nothing with no key held`() {
        val built = signedInWithRows()
        val markers = ClearMarkers(tmp.root)
        finishRekeyAtStart(markers, InlineBackground) { built.rekey.finish() }
        assertEquals("wiring: no key held, so no record request", emptyList<String>(), server.recordBearers)
        change(built, "first", "second")

        markers.setSignInClearMarker()
        finishRekeyAtStart(markers, InlineBackground) { built.rekey.finish() }
        markers.clearSignInClearMarker()
        markers.setSignOutClearMarker()
        finishRekeyAtStart(markers, InlineBackground) { built.rekey.finish() }

        assertEquals("wiring: an unfinished clear skips the finish", emptyList<String>(), server.recordBearers)
        assertTrue(auth(built).hasUnfinishedRekey())
    }

    @Test
    fun `a sign-out during the finish leaves every row as it is`() {
        val built = signedInWithRows()
        change(built, "first", "second")
        server.atUploadArrival = { if (it == 1) built.authService.logout() }

        built.rekey.finish()

        assertEquals("wiring: no row is written", listOf(1, 1, 1), versions())
        assertEquals("wiring: one token for the whole finish", 1, server.recordBearers.toSet().size)
        assertNull("wiring: the sign-out leaves no key", built.credentialVault.readKeys())
        assertNotNull("wiring: the server holds the previous key", ada.previousWrapped)
    }

    private fun sameStored(a: StoredAccountKeys, b: StoredAccountKeys): Boolean =
        a.keyVersion == b.keyVersion && a.previousKeyVersion == b.previousKeyVersion &&
            a.keys.dek.bytes.contentEquals(b.keys.dek.bytes) &&
            a.previousDek?.bytes.contentEquals(b.previousDek?.bytes)

    /** Runs a finish during which bob signs in at [point]; answers the rows of ada afterwards. */
    private fun finishWithBobAt(point: (() -> Unit) -> Unit): List<Int> {
        val built = signedInWithRows()
        change(built, "first", "second")
        var afterSignIn: StoredAccountKeys? = null
        point {
            built.authService.login("bob", "bobs".toCharArray())
            afterSignIn = built.credentialVault.readKeys()
        }
        val bobRows = bob.rows.toMap()

        built.rekey.finish()

        assertNotNull("wiring: bob signed in during the finish", afterSignIn)
        assertEquals("wiring: nothing is written for bob", bobRows, bob.rows.toMap())
        assertTrue("wiring: bob's keys and previous slot stay", sameStored(afterSignIn!!, built.credentialVault.readKeys()!!))
        assertTrue("wiring: one token for the whole finish", server.recordBearers.all { it.startsWith("token-ada-") })
        return versions()
    }

    @Test
    fun `another sign-in while a sealed row is on its way writes nothing`() {
        val rows = finishWithBobAt { signIn -> server.atUploadArrival = { if (it == 1) signIn() } }

        assertEquals(listOf(1, 1, 1), rows)
    }

    @Test
    fun `another sign-in between two rows writes no further row`() {
        val rows = finishWithBobAt { signIn -> server.afterUpload = { if (it == 1) signIn() } }

        assertEquals(listOf(1, 1, 2), rows.sorted())
    }

    @Test
    fun `another sign-in before the drop keeps the other person's keys`() {
        val rows = finishWithBobAt { signIn -> server.afterUpload = { if (it == ids.size) signIn() } }

        assertEquals(listOf(2, 2, 2), rows)
    }

    @Test
    fun `a new sign-in of the same person does not change the token of a running finish`() {
        val built = signedInWithRows()
        change(built, "first", "second")
        server.afterUpload = { if (it == 1) built.authService.login("ada", "second".padEnd(12, '.').toCharArray()) }

        built.rekey.finish()

        assertFalse("wiring: a new token is stored", built.authService.currentSession()!!.token in server.recordBearers)
        assertEquals("wiring: one token for the whole finish", 1, server.recordBearers.toSet().size)
        assertEquals("wiring: the signed-out token writes no further row", listOf(1, 1, 2), versions().sorted())
        assertTrue("wiring: the phone holds the previous key", auth(built).hasUnfinishedRekey())
        server.afterUpload = {}
        built.rekey.finish()
        assertEveryRowOpens(built, 2)
        assertFinished(built)
    }

    @Test
    fun `a second change during the finish is refused and the finish completes`() {
        val built = signedInWithRows()
        change(built, "first", "second")
        var refusal: AuthFailureReason? = null
        server.atUploadArrival = {
            if (it == 1) {
                try {
                    change(built, "second", "third")
                } catch (failure: AuthFailure) {
                    refusal = failure.reason
                }
            }
        }

        built.rekey.finish()

        assertEquals(AuthFailureReason.PASSWORD_CHANGE_REFUSED, refusal)
        assertEquals("wiring: only the first change reaches the server", 1, server.changeRequests)
        assertEveryRowOpens(built, 2)
        assertFinished(built)
    }
}
