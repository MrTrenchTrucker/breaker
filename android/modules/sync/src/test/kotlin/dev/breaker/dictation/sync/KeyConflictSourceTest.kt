package dev.breaker.dictation.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The statements of the key-conflict rows in the phone's adapter, checked on its source text because
 * the adapter runs in no JVM test. Each check runs on short samples first: a wrong sample must be
 * reported and a correct sample must not.
 */
class KeyConflictSourceTest {

    private val readParts = listOf(
        "rawQuery(SyncQueueSql.SELECT_SAVE_ROWS, emptyArray())", "moveToNext()",
        "SaveRow(cursor.getString(0), cursor.getString(1))",
    )
    private val writeParts = listOf(
        "compileStatement(SyncQueueSql.UNPARK_ROW)", "bindString(1, clientId)", "executeUpdateDelete() > 0",
    )

    /** The [parts] that the function [name] of [source] does not hold, or the missing function. */
    private fun missing(source: String, name: String, parts: List<String>): List<String> {
        val body = AdapterSource.segment(AdapterSource.code(source), name) ?: return listOf("found no function $name")
        return parts.filterNot { body.contains(it) }
    }

    private fun sample(name: String, parts: List<String>) =
        "class A {\n    override fun $name(clientId: String): Any =\n        x(" + parts.joinToString(", ") + ")\n}\n"

    private fun check(name: String, parts: List<String>) {
        assertEquals("android_sync: control: a correct sample is quiet", emptyList<String>(), missing(sample(name, parts), name, parts))
        parts.forEach { part ->
            assertEquals("android_sync: control: a sample without the part is reported", listOf(part), missing(sample(name, parts - part), name, parts))
        }
        assertTrue("android_sync: control: no function is reported", missing("class A {}", name, parts).single().contains("found no function"))
        assertEquals("android_sync: the adapter's $name", emptyList<String>(), missing(AdapterSource.load(), name, parts))
    }

    /** A failure here means the phone reads the save rows from another statement or another column. */
    @Test
    fun `the adapter reads the save rows with their reasons`() = check("saveRows", readParts)

    /** A failure here means the phone clears the reason of another row, or reports a change that did not happen. */
    @Test
    fun `the adapter clears the reason of the named row`() = check("unparkRow", writeParts)
}
