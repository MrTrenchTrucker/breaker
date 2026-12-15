package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The application class hands the training clear to both account-change paths: the guard it builds and the start-up
 * finish of an interrupted sign-in. Each rule reads the real main source with comments and literal text removed, and
 * is proven on samples: two edits that must fire and one that must stay quiet.
 */
internal class TrainingClearAttachedGateTest {

    private val appPath = "kotlin/dev/breaker/dictation/BreakerApp.kt"

    private val clearCall = """(?:dev\s*\.\s*breaker\s*\.\s*dictation\s*\.\s*wiring\s*\.\s*)?clearTrainingData\s*\(\s*filesDir\s*\)"""

    private val guardRule: Regex =
        Regex("""\blocalAccountChangeGuard\s*\(\s*filesDir\s*,[^\n]*\{\s*$clearCall\s*\}\s*\)""")

    private val startUpRule: Regex =
        Regex("""\bfinishStartUpClears\s*\(.*?\bclearTraining\s*=\s*\{\s*$clearCall\s*\}""", RegexOption.DOT_MATCHES_ALL)

    private fun realCode(): String = AppSourceFiles.strip(AppSourceFiles.mainFile(appPath)).code

    private fun code(text: String): String = AppSourceFiles.strip(text).code

    @Test
    fun `the application class hands the training clear to the guard it builds`() {
        assertTrue("app: the guard is built without the training clear", guardRule.containsMatchIn(realCode()))
    }

    @Test
    fun `the application class hands the training clear to the start up finish`() {
        assertTrue("app: the start-up finish is called without the training clear", startUpRule.containsMatchIn(realCode()))
    }

    @Test
    fun `the guard rule fires on a guard built with an empty training clear and on one that names another folder`() {
        val empty = "val g = localAccountChangeGuard(filesDir, clearMarkers, { a() }, { b() }, { c() }, { d() }, { })"
        val other = "val g = localAccountChangeGuard(filesDir, clearMarkers, { a() }, { b() }, { c() }, { d() }, { clearTrainingData(cacheDir) })"
        val quiet = "val g = localAccountChangeGuard(filesDir, clearMarkers, { a() }, { b() }, { c() }, { d() }, { clearTrainingData(filesDir) })"
        assertFalse("app: the guard rule stayed quiet on an empty training clear", guardRule.containsMatchIn(code(empty)))
        assertFalse("app: the guard rule stayed quiet on another folder", guardRule.containsMatchIn(code(other)))
        assertTrue("app: the guard rule fired on the real shape", guardRule.containsMatchIn(code(quiet)))
    }

    @Test
    fun `the start up rule fires on a finish without the clear and on one that clears nothing`() {
        val without = "val x = finishStartUpClears(markers = m, filesDir = filesDir, clearTombstones = { t() })"
        val nothing = "val x = finishStartUpClears(markers = m, filesDir = filesDir, clearTombstones = { t() }, clearTraining = { })"
        val quiet = "val x = finishStartUpClears(markers = m, filesDir = filesDir, clearTombstones = { t() }, clearTraining = { clearTrainingData(filesDir) },\n)"
        assertFalse("app: the start-up rule stayed quiet on a finish without the clear", startUpRule.containsMatchIn(code(without)))
        assertFalse("app: the start-up rule stayed quiet on an empty clear", startUpRule.containsMatchIn(code(nothing)))
        assertTrue("app: the start-up rule fired on the real shape", startUpRule.containsMatchIn(code(quiet)))
    }
}
