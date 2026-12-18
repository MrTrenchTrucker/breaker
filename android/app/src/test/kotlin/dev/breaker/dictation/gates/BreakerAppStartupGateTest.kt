package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks the application class body, which is built before it is attached to its base context. A `val` or
 * `var` statement of the class body, or an `init` block, that names one of the context members filesDir,
 * applicationContext, getSystemService, contentResolver, resources, applicationInfo, cacheDir, packageName,
 * assets or dataDir must be a lazy initializer or a getter. A statement is excused when `by lazy` or `get()`
 * appears anywhere in it, so an eager read in the same statement as a lazy one is not caught.
 * Not read: a statement that begins with a modifier other than private, internal or public (such as override or
 * lateinit), a statement whose annotation sits on the same line as its `val` or `var`, companion objects, a
 * constructor body, a read made through a called function (the rule reads names only), and context members
 * other than the ten named.
 * The rule reads the real class with comments and literal text blanked by the shared scanner; a class member
 * is a statement that starts at the body's own depth, so a value declared inside a lazy block is not a member.
 */
internal class BreakerAppStartupGateTest {

    private val appPath = "kotlin/dev/breaker/dictation/BreakerApp.kt"

    /** The ten context members the rule names. */
    private val contextMember = Regex(
        """\b(filesDir|applicationContext|getSystemService|contentResolver|resources|applicationInfo|cacheDir|packageName|assets|dataDir)\b""",
    )

    /** The start of a class member: a val or var statement, or an init block. */
    private val memberStart = Regex("""^\s*((private|internal|public) )?(val|var)\s+\w+|^\s*init\s*\{""")

    /** The lazy form of the clear markers property, over the files directory. */
    private val clearMarkersLazy = Regex("""\bval\s+clearMarkers\s*:\s*ClearMarkers\s+by\s+lazy\s*\{\s*ClearMarkers\s*\(\s*filesDir\s*\)\s*\}""")

    /** The lazy form of the clear markers property, used by the lazy sample. */
    private val clearMarkersLazyLine = "private val clearMarkers: ClearMarkers by lazy { ClearMarkers(filesDir) }"

    /** The eager form of the clear markers property, used by the eager sample. */
    private val clearMarkersEagerLine = "private val clearMarkers: ClearMarkers = ClearMarkers(filesDir)"

    /** The statements that start at the class body's own depth, each with its continuation lines. */
    private fun classMembers(code: String): List<String> {
        val members: MutableList<String> = ArrayList()
        var depth = 0
        var open: StringBuilder? = null
        for (line in code.lines()) {
            if (depth == 1) {
                open?.let { members.add(it.toString()) }
                open = null
                if (memberStart.containsMatchIn(line)) open = StringBuilder(line)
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

    /** The members that name a context member and are neither lazy nor a getter. */
    private fun eagerContextReads(code: String): List<String> =
        classMembers(code).filter { member ->
            contextMember.containsMatchIn(member) && !member.contains("by lazy") && !member.contains("get()")
        }

    private fun codeOf(source: String): String = AppSourceFiles.strip(source).code

    private fun firstLines(members: List<String>): String = members.joinToString(" | ") { it.lineSequence().first().trim() }

    @Test
    fun `a val or var statement, or an init block, in the application class body names no context member unless it is lazy or a getter`() {
        val reads = eagerContextReads(codeOf(AppSourceFiles.mainFile(appPath)))
        assertEquals("app: a member of the application class body names a context member and is neither lazy nor a getter: ${firstLines(reads)}", emptyList<String>(), reads)
    }

    @Test
    fun `the clear markers are built by a lazy initializer over the files directory`() {
        assertTrue(
            "app: the clear markers of the application class are not a lazy initializer over the files directory",
            clearMarkersLazy.containsMatchIn(codeOf(AppSourceFiles.mainFile(appPath))),
        )
    }

    @Test
    fun `a class with an eager clear markers val is caught by the same rule`() {
        val eagerSample = "class EagerSample : android.app.Application() {\n    $clearMarkersEagerLine\n}\n"
        val lazySample = "class LazySample : android.app.Application() {\n    $clearMarkersLazyLine\n}\n"
        assertEquals("app: the eager sample must be reported once", 1, eagerContextReads(codeOf(eagerSample)).size)
        assertFalse("app: the lazy sample must pass the rule", eagerContextReads(codeOf(lazySample)).isNotEmpty())
    }

    @Test
    fun `a var statement that reads a context member eagerly is caught by the same rule`() {
        val sample = "class VarSample : android.app.Application() {\n    private var marker = ClearMarkers(filesDir)\n}\n"
        assertEquals("app: the eager var sample must be reported once", 1, eagerContextReads(codeOf(sample)).size)
    }

    @Test
    fun `an eager read of the application info is caught by the same rule`() {
        val sample = "class InfoSample : android.app.Application() {\n    private val flags = applicationInfo.flags\n}\n"
        assertEquals("app: the eager applicationInfo sample must be reported once", 1, eagerContextReads(codeOf(sample)).size)
    }

    @Test
    fun `an init block that reads a context member is caught by the same rule`() {
        val sample = "class InitSample : android.app.Application() {\n    init { ClearMarkers(filesDir) }\n}\n"
        assertEquals("app: the eager init sample must be reported once", 1, eagerContextReads(codeOf(sample)).size)
    }
}
