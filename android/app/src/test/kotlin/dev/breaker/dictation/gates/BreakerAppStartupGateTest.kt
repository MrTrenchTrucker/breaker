package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The application class is built before it is attached to its base context, so a class property that
 * reads the context while it is built throws at every launch. Every property of the class that reads
 * the context must be lazy. The rule reads the real class with comments and literal text blanked by the
 * shared scanner; a class member is a statement that starts at the body's own depth, so a value declared
 * inside a lazy block is not a member.
 */
internal class BreakerAppStartupGateTest {

    private val appPath = "kotlin/dev/breaker/dictation/BreakerApp.kt"

    /** The context members a class property must not read while it is built. */
    private val contextMember = Regex("""\b(filesDir|applicationContext|getSystemService|contentResolver|resources)\b""")

    /** The one lazy form of the clear markers the fix uses. */
    private val clearMarkersLazy = Regex("""\bval\s+clearMarkers\s*:\s*ClearMarkers\s+by\s+lazy\s*\{\s*ClearMarkers\s*\(\s*filesDir\s*\)\s*\}""")

    /** The lazy line; the kept sample uses it. */
    private val clearMarkersFixed = "private val clearMarkers: ClearMarkers by lazy { ClearMarkers(filesDir) }"

    /** The eager form the fix removes; the reverted sample puts it back. */
    private val clearMarkersEager = "private val clearMarkers: ClearMarkers = ClearMarkers(filesDir)"

    /** The statements that start at the class body's own depth, each with its continuation lines. */
    private fun classMembers(code: String): List<String> {
        val members: MutableList<String> = ArrayList()
        var depth = 0
        var open: StringBuilder? = null
        for (line in code.lines()) {
            if (depth == 1) {
                open?.let { members.add(it.toString()) }
                open = null
                if (Regex("""^\s*(private |internal |public )?val\s+\w+""").containsMatchIn(line)) open = StringBuilder(line)
            } else {
                open?.append('\n')?.append(line)
            }
            for (c in line) {
                when (c) {
                    '{', '(', '[' -> depth++
                    '}', ')', ']' -> depth--
                }
            }
        }
        open?.let { members.add(it.toString()) }
        return members
    }

    /** The class properties whose statement reads the context while the class is built: not lazy, not a getter. */
    private fun eagerContextReads(code: String): List<String> =
        classMembers(code).filter { member ->
            contextMember.containsMatchIn(member) && member.contains('=') && !member.contains("by lazy") && !member.contains("get()")
        }

    private fun codeOf(source: String): String = AppSourceFiles.strip(source).code

    private fun firstLines(members: List<String>): String = members.joinToString(" | ") { it.lineSequence().first().trim() }

    @Test
    fun `the application class reads no context value in a class property outside a lazy initializer`() {
        val reads = eagerContextReads(codeOf(AppSourceFiles.mainFile(appPath)))
        assertEquals("app: a class property of the application class reads the context while it is built: ${firstLines(reads)}", emptyList<String>(), reads)
    }

    @Test
    fun `the clear markers are built by a lazy initializer over the files directory`() {
        assertTrue(
            "app: the clear markers of the application class are not a lazy initializer over the files directory",
            clearMarkersLazy.containsMatchIn(codeOf(AppSourceFiles.mainFile(appPath))),
        )
    }

    @Test
    fun `a class that reverts the clear markers to an eager initializer is caught by the same rule`() {
        val reverted = "class Reverted : android.app.Application() {\n    $clearMarkersEager\n}\n"
        val kept = "class Kept : android.app.Application() {\n    $clearMarkersFixed\n}\n"
        assertEquals("app: the reverted sample must name the eager clear markers", 1, eagerContextReads(codeOf(reverted)).size)
        assertFalse("app: the kept sample must pass the rule", eagerContextReads(codeOf(kept)).isNotEmpty())
    }
}
