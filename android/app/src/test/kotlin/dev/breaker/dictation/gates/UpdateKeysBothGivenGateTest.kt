package dev.breaker.dictation.gates

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the refusal of a release build that is given a key file and the server property together: its
 * exact message, the condition it stands in, and its place as the first decision of the check task.
 *
 * The message pin reads the raw build file text, because the stripper empties string literals. The
 * rules about the condition and the place read the stripped code, so a comment cannot change the
 * outcome.
 */
internal class UpdateKeysBothGivenGateTest {

    private val messageLine: String = "val serverStampsKeyBothSentence = \"give an update key file or the property \$serverStampsKeyProperty, not both\""
    private val refusal: Regex = Regex("\\bthrow\\s+GradleException\\s*\\(\\s*serverStampsKeyBothSentence\\s*\\)")
    private val condition: Regex = Regex("\\bif\\s*\\(\\s*serverStampsKey\\s*\\)\\s*\\{\\s*if\\s*\\(\\s*source\\s*!=\\s*null\\s*\\)\\s*throw\\s+GradleException\\s*\\(\\s*serverStampsKeyBothSentence\\s*\\)")
    private val place: Regex = Regex("\\bval\\s+checkUpdateKeys\\s+by\\s+tasks\\s*\\.\\s*registering\\s*\\{\\s*doLast\\s*\\{\\s*val\\s+source\\s*:\\s*File\\?\\s*=\\s*updateKeysSource\\s+if\\s*\\(\\s*serverStampsKey\\s*\\)\\s*\\{")

    /** A planted edit: [old] must occur once in the real file, and [replacement] takes its place. */
    private class BothPlant(val label: String, val old: String, val replacement: String, val fragment: String)

    private val firing: List<BothPlant> = listOf(
        BothPlant("the message changed", "\$serverStampsKeyProperty, not both\"", "\$serverStampsKeyProperty\"", "message"),
        BothPlant("the condition turned round", "if (source != null) throw GradleException(serverStampsKeyBothSentence)", "if (source == null) throw GradleException(serverStampsKeyBothSentence)", "condition"),
        BothPlant("the refusal taken out", "            if (source != null) throw GradleException(serverStampsKeyBothSentence)\n", "", "not thrown once"),
    )

    private fun buildText(): String {
        val script = File(AppSourceFiles.moduleRoot, "build.gradle.kts")
        check(script.isFile) { "app: build.gradle.kts is missing under ${AppSourceFiles.moduleRoot}" }
        return script.readText(Charsets.UTF_8)
    }

    private fun occurrences(text: String, part: String): Int = text.split(part).size - 1

    private fun count(text: String, rule: Regex): Int = rule.findAll(text).count()

    /** One line per rule of the refusal the build file breaks; none means it matches the pinned rules. */
    private fun problems(text: String): List<String> {
        val code: String = AppSourceFiles.strip(text).code
        val found: MutableList<String> = mutableListOf()
        if (text.lines().count { it.trim() == messageLine } != 1) found.add("the message of the refusal is not the fixed line once")
        if (count(code, refusal) != 1) found.add("the refusal is not thrown once")
        if (count(code, condition) != 1) found.add("the condition of the refusal is not a given key file under the server property")
        if (count(code, place) != 1) found.add("the server property is not the first decision of the check task")
        return found
    }

    @Test
    fun `a key file together with the server property is refused with the fixed message`() {
        val found: List<String> = problems(buildText())
        assertEquals("app: the refusal differs from the pinned rules: $found", emptyList<String>(), found)
    }

    @Test
    fun `the rules of the refusal reject each planted break`() {
        val real: String = buildText()
        for (plant in firing) {
            assertEquals("app: the planted edit ${plant.label} needs its old text once", 1, occurrences(real, plant.old))
            val found: List<String> = problems(real.replace(plant.old, plant.replacement))
            assertTrue("app: the rules of the refusal did not say \"${plant.fragment}\" for ${plant.label}, it said $found", found.any { it.contains(plant.fragment) })
        }
    }
}
