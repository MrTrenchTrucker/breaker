package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.PreviousIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The app's account-change guard: the compare and, on a differing owner, the clear. These drive the
 * guard with fakes for the stores and a real owner and marker file in a temporary directory. The
 * owner is never logged and never in a message, so nothing here checks a message.
 */
class LocalAccountChangeGuardTest {
    private lateinit var dir: File
    private lateinit var ownerFile: LocalOwnerFile
    private lateinit var markerFile: File
    private val rows = mutableListOf<String>()
    private var queueCleared = false
    private var cursorCleared = false
    private var tombstonesCleared = false

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("guard").toFile()
        ownerFile = LocalOwnerFile(File(dir, LocalOwnerFile.FILE_NAME))
        markerFile = File(dir, "signin-clear-marker")
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun guard(): LocalAccountChangeGuard = LocalAccountChangeGuard(
        ownerFile = ownerFile,
        markerFile = markerFile,
        clearQueue = { queueCleared = true },
        clearCursor = { cursorCleared = true },
        clearRows = { rows.clear() },
        clearTombstones = { tombstonesCleared = true },
        clearTraining = { },
    )

    @Test
    fun `a known different account clears the rows and records the new owner`() {
        ownerFile.write(1L)
        rows.addAll(listOf("a1", "a2"))
        guard().beforeStore(2L, PreviousIdentity.Known(1L))
        assertTrue(rows.isEmpty())
        assertTrue(queueCleared)
        assertTrue(cursorCleared)
        assertTrue(tombstonesCleared)
        assertEquals(OwnerState.Known(2L), ownerFile.read())
        assertTrue(markerFile.exists())
    }

    @Test
    fun `a legacy unknown identity clears the rows and records the new owner`() {
        rows.addAll(listOf("a1"))
        guard().beforeStore(2L, PreviousIdentity.Unknown)
        assertTrue(rows.isEmpty())
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `an unknown previous identity clears even when the owner already matches`() {
        ownerFile.write(2L)
        rows.addAll(listOf("b1"))
        guard().beforeStore(2L, PreviousIdentity.Unknown)
        assertTrue(rows.isEmpty())
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `the same account does not clear and keeps the rows`() {
        ownerFile.write(2L)
        rows.addAll(listOf("b1"))
        guard().beforeStore(2L, PreviousIdentity.Known(2L))
        assertEquals(listOf("b1"), rows)
        assertEquals(OwnerState.Known(2L), ownerFile.read())
        assertFalse(markerFile.exists())
    }

    @Test
    fun `T3 a first sign-in with no owner file records the owner and deletes nothing`() {
        // A first sign-in: no owner claim and no prior identity. The rows on the device belong
        // to no previous account, so the sign-in records the owner and keeps every row.
        rows.addAll(listOf("a1", "b1"))
        guard().beforeStore(2L, PreviousIdentity.None)
        assertEquals(listOf("a1", "b1"), rows)
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `an absent owner with a known previous that matches the new account keeps the rows`() {
        // The owner file is absent but the phone already knows the signing-in account, so no
        // owner claim differs and the known previous is the new account: nothing is cleared.
        rows.addAll(listOf("a1"))
        guard().beforeStore(2L, PreviousIdentity.Known(2L))
        assertEquals(listOf("a1"), rows)
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `an owner equal to the new account with a known different previous still clears`() {
        // The crash that leaves the owner naming the new account while the old session is still
        // live: the owner matches, but the phone's previous identity is a different known account,
        // so the previous account's rows are cleared (RULING_U4 section 3 line 2).
        ownerFile.write(2L)
        rows.addAll(listOf("a1"))
        guard().beforeStore(2L, PreviousIdentity.Known(1L))
        assertTrue(rows.isEmpty())
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `a garbled owner file clears the rows even when the previous matches the new account`() {
        // A corrupt owner claim cannot be read as an account id, so it is Unknown and Unknown
        // differs: the rows are cleared even though the previous identity names the new account.
        File(dir, LocalOwnerFile.FILE_NAME).writeText("not-a-valid-owner")
        rows.addAll(listOf("a1"))
        guard().beforeStore(2L, PreviousIdentity.Known(2L))
        assertTrue(rows.isEmpty())
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `the owner is written only after the queue and history are cleared`() {
        ownerFile.write(1L)
        var ownerWhenQueueCleared: OwnerState? = null
        val g = LocalAccountChangeGuard(
            ownerFile = ownerFile,
            markerFile = markerFile,
            clearQueue = { ownerWhenQueueCleared = ownerFile.read() },
            clearCursor = { },
            clearRows = { },
            clearTombstones = { },
            clearTraining = { },
        )
        g.beforeStore(2L, PreviousIdentity.Known(1L))
        assertEquals(OwnerState.Known(1L), ownerWhenQueueCleared)
    }

    @Test
    fun `commit clears the sign-in marker set by beforeStore`() {
        ownerFile.write(1L)
        val g = guard()
        g.beforeStore(2L, PreviousIdentity.Known(1L))
        assertTrue(markerFile.exists())
        g.commit()
        assertFalse(markerFile.exists())
    }

    @Test
    fun `abandon clears the marker only when beforeStore was entered this attempt`() {
        ownerFile.write(1L)
        val entered = guard()
        entered.beforeStore(2L, PreviousIdentity.Known(1L))
        assertTrue(markerFile.exists())
        entered.abandon()
        assertFalse(markerFile.exists())

        val notEntered = guard()
        markerFile.writeText("")
        notEntered.abandon()
        assertTrue(markerFile.exists())
    }

    @Test
    fun `abandon restores the owner to the previous identity and clears the marker`() {
        ownerFile.write(1L)
        rows.addAll(listOf("a1"))
        val g = guard()
        g.beforeStore(2L, PreviousIdentity.Known(1L))
        assertTrue(markerFile.exists())
        g.abandon()
        assertEquals(OwnerState.Known(1L), ownerFile.read())
        assertFalse(markerFile.exists())
    }

    @Test
    fun `abandon with an unknown previous identity leaves the owner file absent`() {
        rows.addAll(listOf("a1"))
        val g = guard()
        g.beforeStore(2L, PreviousIdentity.Unknown)
        assertEquals(OwnerState.Known(2L), ownerFile.read())
        g.abandon()
        assertEquals(OwnerState.None, ownerFile.read())
        assertFalse(markerFile.exists())
    }

    @Test
    fun `abandon without beforeStore leaves a marker it never set`() {
        markerFile.writeText("")
        ownerFile.write(1L)
        guard().abandon()
        assertTrue(markerFile.exists())
        assertEquals(OwnerState.Known(1L), ownerFile.read())
    }

    @Test
    fun `commit ends the attempt so a later abandon is a no-op`() {
        ownerFile.write(1L)
        rows.addAll(listOf("a1"))
        val g = guard()
        g.beforeStore(2L, PreviousIdentity.Known(1L))
        g.commit()
        assertFalse(markerFile.exists())
        assertFalse(g.beforeStoreEntered)
        g.abandon()
        assertEquals(OwnerState.Known(2L), ownerFile.read())
    }

    @Test
    fun `the entered flag follows the attempt`() {
        val g = guard()
        assertFalse(g.beforeStoreEntered)
        g.beforeStore(2L, PreviousIdentity.None)
        assertTrue(g.beforeStoreEntered)
        g.commit()
        assertFalse(g.beforeStoreEntered)
    }

    @Test
    fun `abandon with an unwritable owner file keeps the marker and never throws`() {
        // A directory now sits where the owner file was, so the atomic owner write cannot land.
        // abandon must swallow that failure and leave the marker SET: the gate stays closed and
        // the start-up finish heals the half-cleared state. The rethrow and the delete-first
        // mutants turn this test red.
        ownerFile.write(1L)
        val g = guard()
        g.beforeStore(2L, PreviousIdentity.Known(1L))
        assertTrue(markerFile.exists())
        ownerFile.clear()
        val ownerPath = File(dir, LocalOwnerFile.FILE_NAME)
        assertTrue(ownerPath.mkdir())
        File(ownerPath, "blocker").writeText("x")
        g.abandon()
        assertTrue("the marker must stay set when the owner cannot be restored", markerFile.exists())
    }
}