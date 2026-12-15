package dev.breaker.dictation.wiring

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The owner marker file: a plain file holding the account id, read back as [OwnerState]. These tests
 * drive the real file in a temporary directory. The owner is never logged and never in a message, so
 * nothing here checks a message.
 */
class LocalOwnerFileTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("owner").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun owner(): LocalOwnerFile = LocalOwnerFile(File(dir, LocalOwnerFile.FILE_NAME))

    @Test
    fun `a written owner reads back as Known with the same account id`() {
        val owner = owner()
        owner.write(42)
        assertEquals(OwnerState.Known(42), owner.read())
    }

    @Test
    fun `an absent owner file reads as None`() {
        assertEquals(OwnerState.None, owner().read())
    }

    @Test
    fun `a garbled owner file reads as Unknown`() {
        File(dir, LocalOwnerFile.FILE_NAME).writeText("not-an-id")
        assertEquals(OwnerState.Unknown, owner().read())
    }

    @Test
    fun `an empty owner file reads as Unknown`() {
        File(dir, LocalOwnerFile.FILE_NAME).writeText("")
        assertEquals(OwnerState.Unknown, owner().read())
    }

    @Test
    fun `a crash between the temp write and the rename leaves the old owner`() {
        val owner = owner()
        owner.write(42)
        File(dir, LocalOwnerFile.FILE_NAME + ".tmp").writeText("99")
        assertEquals(OwnerState.Known(42), owner.read())
    }

    @Test
    fun `a successful write leaves no temporary file behind`() {
        val owner = owner()
        owner.write(7)
        assertFalse(File(dir, LocalOwnerFile.FILE_NAME + ".tmp").exists())
        assertEquals(OwnerState.Known(7), owner.read())
    }

    @Test
    fun `clearing removes the owner so it reads as None`() {
        val owner = owner()
        owner.write(42)
        owner.clear()
        assertEquals(OwnerState.None, owner.read())
    }
}