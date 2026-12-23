package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AuthSession
import dev.breaker.dictation.core.model.TokenScope
import dev.breaker.dictation.core.model.UserRole
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Whose queue it is: the nameplate is a real file in a temporary folder, the clear is noted and can be made to fail. */
class QueueNameplateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val ada = person(7L, "ada")
    private val bob = person(7L, "bob")
    private val plate by lazy { QueueNameplate(File(tmp.root, QueueNameplate.FILE_NAME)) }

    /** What the nameplate said about the new person at each clear. */
    private val clears: MutableList<QueueNameplate.Answer> = mutableListOf()
    private var clearFails = false
    private val holder by lazy {
        queueHolder(tmp.root) {
            clears += plate.compare(bob)
            check(!clearFails) { "the queue cannot be cleared" }
        }
    }

    private fun person(id: Long, name: String): AuthSession =
        AuthSession(name, name, "tok-$name", UserRole.USER, setOf(TokenScope.TRANSCRIBE), id)

    /** Makes every write fail: a folder with something in it stands where the temporary file goes. */
    private fun blockWrites(): File {
        val block = File(tmp.root, QueueNameplate.FILE_NAME + ".tmp")
        assertTrue(File(block, "in-the-way").mkdirs())
        return block
    }

    @Test
    fun `a queue without a nameplate gets one and keeps its rows`() {
        assertTrue(holder.belongsTo(ada))
        assertEquals("app: the queue of the first person is emptied", 0, clears.size)
        assertEquals(QueueNameplate.Answer.SAME, plate.compare(ada))
        assertFalse("app: a temporary file is left", File(tmp.root, QueueNameplate.FILE_NAME + ".tmp").exists())
    }

    @Test
    fun `the same id and name goes on, in any ASCII case`() {
        plate.write(ada)
        assertTrue(holder.belongsTo(ada))
        assertTrue(holder.belongsTo(person(7L, "ADA")))
        assertEquals("app: the queue of the same person is emptied", 0, clears.size)
    }

    @Test
    fun `another name with the same id clears first and is named after that`() {
        plate.write(ada)
        assertTrue(holder.belongsTo(bob))
        assertEquals("app: one clear, before the new name", listOf(QueueNameplate.Answer.OTHER), clears)
        assertEquals(QueueNameplate.Answer.SAME, plate.compare(bob))
        assertTrue(holder.belongsTo(bob))
        assertEquals("app: the queue of the new person is emptied", 1, clears.size)
    }

    @Test
    fun `another id with the same name clears`() {
        plate.write(ada)
        assertTrue(holder.belongsTo(person(8L, "ada")))
        assertEquals(1, clears.size)
    }

    @Test
    fun `a nameplate that cannot be read clears`() {
        File(tmp.root, QueueNameplate.FILE_NAME).writeText("")
        assertTrue(holder.belongsTo(bob))
        assertEquals(1, clears.size)
        assertEquals(QueueNameplate.Answer.SAME, plate.compare(bob))
    }

    @Test
    fun `a clear that fails refuses, keeps the first name and is tried again`() {
        plate.write(ada)
        clearFails = true
        assertFalse(holder.belongsTo(bob))
        assertEquals("app: the new person is named over a full queue", QueueNameplate.Answer.SAME, plate.compare(ada))
        clearFails = false
        assertTrue(holder.belongsTo(bob))
        assertEquals(2, clears.size)
    }

    @Test
    fun `a write that fails refuses and is tried again`() {
        val block = blockWrites()
        assertFalse(holder.belongsTo(ada))
        assertEquals(QueueNameplate.Answer.ABSENT, plate.compare(ada))
        assertTrue(block.renameTo(File(tmp.root, "moved-away")))
        assertTrue(holder.belongsTo(ada))
    }

    @Test
    fun `the sign-out names a queue without a nameplate and leaves another name alone`() {
        holder.nameWhenAbsent(ada)
        assertEquals(QueueNameplate.Answer.SAME, plate.compare(ada))
        holder.nameWhenAbsent(bob)
        assertEquals("app: the queue changes hands without a clear", QueueNameplate.Answer.SAME, plate.compare(ada))
        assertEquals(0, clears.size)
    }

    @Test
    fun `a run has a session only when the queue belongs to its person`() {
        val stored = AddressedSession("https://server.test", ada)
        var answer = false
        val asked: MutableList<AuthSession> = mutableListOf()
        val run = SyncRunSession({ stored }, { false }, { asked += it; answer })
        run.begin()
        assertNull("app: a run over the queue of another person may send", run.session())
        run.end()
        answer = true
        run.begin()
        assertSame(stored, run.session())
        assertEquals("app: the queue is asked about once for each run", listOf(ada, ada), asked)
    }

    @Test
    fun `a run without a session asks nothing`() {
        val asked: MutableList<AuthSession> = mutableListOf()
        val run = SyncRunSession({ AddressedSession("https://server.test", ada) }, { true }, { asked += it; true })
        run.begin()
        assertNull(run.session())
        assertEquals("app: the queue is named while a sign-in is under way", 0, asked.size)
    }
}
