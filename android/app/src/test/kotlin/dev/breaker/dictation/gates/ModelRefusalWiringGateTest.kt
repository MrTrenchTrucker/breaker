package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins how a refusal kept by the app reaches Settings and leaves it with a deleted model. No JVM test can build the
 * hosts, so the rules read the real files without comments and literal text. Each rule holds on the real file and
 * fires on an edited copy.
 */
internal class ModelRefusalWiringGateTest {
    private class Rule(val what: String, val file: String, val needed: String, val old: String, val new: String)

    private val rules: List<Rule> = listOf(
        Rule(
            "a screen reads the refusals of the speech models",
            "wiring/ModelSources.kt",
            "control.showModelRefusal { id -> app.tileHost.modelSources.refusalFor(id) }",
            "app.tileHost.modelSources.refusalFor(id)", "null",
        ),
        Rule(
            "each Settings view that is built anew gets the readers",
            "host/LauncherEntry.kt",
            ".also { view -> dev.breaker.dictation.wiring.showModelSourceOn(app, view) }",
            ".also { view -> dev.breaker.dictation.wiring.showModelSourceOn(app, view) }", "",
        ),
        Rule(
            "the delete of a speech model takes its refusal away",
            "host/TileHost.kt",
            "ModelDeletion( modelSources.forgettingDeleted(StoreModelDelete(root.modelStore,",
            "modelSources.forgettingDeleted(StoreModelDelete(", "((StoreModelDelete(",
        ),
    )

    private fun holds(rule: Rule, text: String): Boolean =
        AppSourceFiles.strip(text).code.replace(Regex("\\s+"), " ").split(rule.needed).size == 2

    @Test
    fun `each rule holds on the real file and fires on its edited copy`() {
        for (rule in rules) {
            val text = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/" + rule.file)
            assertTrue("app: not so in ${rule.file}: ${rule.what}", holds(rule, text))
            assertEquals("app: the text to change is not there exactly once: ${rule.old}", 1, text.split(rule.old).size - 1)
            assertFalse("app: the edited copy was not caught: ${rule.what}", holds(rule, text.replace(rule.old, rule.new)))
        }
    }

    @Test
    fun `the Settings view is built anew in the block that gives it the readers`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/host/LauncherEntry.kt")).code
        val built = code.substringAfter("internal fun buildSettingsRebuilt(", "").substringAfter("return Rebuilt {", "").substringBefore("\n    }\n}")
        assertTrue("app: the view is not built in the block", "createSettingsView(" in built)
        assertTrue("app: the readers are not given in the block", "showModelSourceOn(app, view)" in built)
    }
}
