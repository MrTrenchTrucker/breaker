package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The application class takes the installed user model out on sign-out, in the sign-out clear and in the start-up
 * finish of an interrupted sign-out. Each rule reads the real main source with comments and literal text removed
 * (no squeezing), and is proven on samples: edits that must fire and one that must stay quiet.
 */
internal class SignOutModelClearAttachedGateTest {

    private val appPath = "kotlin/dev/breaker/dictation/BreakerApp.kt"

    private val removeCall = """removeInstalledModel\s*\(\s*filesDir\s*\)"""

    private val signOutRule: Regex =
        Regex("""\bsignOutClear\s*\(\s*clearMarkers\s*,[^\n]*\{\s*$removeCall\s*\}\s*\)""")

    private val startUpRule: Regex =
        Regex("""\bfinishStartUpClears\s*\(.*?\bclearInstalledModel\s*=\s*\{\s*$removeCall\s*\}""", RegexOption.DOT_MATCHES_ALL)

    private val namedArgument: Regex = Regex("""\bclearInstalledModel\s*=""")

    private fun realCode(): String = AppSourceFiles.strip(AppSourceFiles.mainFile(appPath)).code

    private fun code(text: String): String = AppSourceFiles.strip(text).code

    @Test
    fun `the application class takes the installed model out in the sign-out clear`() {
        assertTrue("app: the sign-out clear does not remove the installed model", signOutRule.containsMatchIn(realCode()))
    }

    @Test
    fun `the application class takes the installed model out in the start-up finish and only there`() {
        assertTrue("app: the start-up finish does not remove the installed model", startUpRule.containsMatchIn(realCode()))
        assertEquals("app: the model step is named more than once", 1, namedArgument.findAll(realCode()).count())
    }

    @Test
    fun `the sign-out rule fires on an empty model step and on another folder and stays quiet on the real shape`() {
        val empty = "signOutClear(clearMarkers, { a() }, { b() }, { c() }, { })"
        val other = "signOutClear(clearMarkers, { a() }, { b() }, { c() }, { removeInstalledModel(cacheDir) })"
        val quiet = "signOutClear(clearMarkers, { a() }, { b() }, { c() }, { removeInstalledModel(filesDir) })"
        assertFalse("app: the sign-out rule stayed quiet on an empty model step", signOutRule.containsMatchIn(code(empty)))
        assertFalse("app: the sign-out rule stayed quiet on another folder", signOutRule.containsMatchIn(code(other)))
        assertTrue("app: the sign-out rule fired on the real shape", signOutRule.containsMatchIn(code(quiet)))
    }

    @Test
    fun `the start-up rule fires on a finish without the model step and on an empty one and stays quiet on the real shape`() {
        val without = "val x = finishStartUpClears(markers = m, clearTraining = { t() })"
        val nothing = "val x = finishStartUpClears(markers = m, clearTraining = { t() }, clearInstalledModel = { })"
        val quiet = "val x = finishStartUpClears(markers = m, clearTraining = { t() },\n clearInstalledModel = { removeInstalledModel(filesDir) },\n)"
        assertFalse("app: the start-up rule stayed quiet on a finish without the model step", startUpRule.containsMatchIn(code(without)))
        assertFalse("app: the start-up rule stayed quiet on an empty model step", startUpRule.containsMatchIn(code(nothing)))
        assertTrue("app: the start-up rule fired on the real shape", startUpRule.containsMatchIn(code(quiet)))
    }
}
