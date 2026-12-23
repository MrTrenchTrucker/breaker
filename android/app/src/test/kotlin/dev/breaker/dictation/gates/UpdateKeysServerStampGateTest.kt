package dev.breaker.dictation.gates

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the arm of the app build file for a release whose update key each server stamps: the property
 * name, the exact text true, the refusal of a key file together with the property, and the note.
 *
 * The name, value and text pins read the raw build file text, because the stripper empties string
 * literals. The rule about the arm reads the stripped code, so a comment cannot change the outcome.
 */
internal class UpdateKeysServerStampGateTest {

    private val stampsName: String = "breakerServerStampsKey"
    private val stampsBothLine: String = "val serverStampsKeyBothSentence = \"give an update key file or the property \$serverStampsKeyProperty, not both\""
    private val stampsNoteLine: String = "val serverStampsKeyNote = \"this release build holds no update key: each server stamps its own key into the app it serves\""
    private val stampsValue: Regex = Regex("\\bval\\s+serverStampsKey\\s*:\\s*Boolean\\s*=\\s*providers\\s*\\.\\s*gradleProperty\\s*\\(\\s*serverStampsKeyProperty\\s*\\)\\s*\\.\\s*orNull\\s*\\?\\.\\s*trim\\s*\\(\\s*\\)\\s*==\\s*\"true\"")
    private val stampsArm: Regex = Regex("\\bif\\s*\\(\\s*serverStampsKey\\s*\\)\\s*\\{\\s*if\\s*\\(\\s*source\\s*!=\\s*null\\s*\\)\\s*throw\\s+GradleException\\s*\\(\\s*serverStampsKeyBothSentence\\s*\\)\\s*logger\\s*\\.\\s*lifecycle\\s*\\(\\s*serverStampsKeyNote\\s*\\)\\s*\\}\\s*else\\s+if\\s*\\(\\s*source\\s*==\\s*null\\s*\\)\\s*\\{")

    /** A planted edit: [old] must occur once in the real file, and [replacement] takes its place. */
    private class StampPlant(val label: String, val old: String, val replacement: String, val fragment: String)

    private val firing: List<StampPlant> = listOf(
        StampPlant("a key file with the server property passes", "if (source != null) throw GradleException(serverStampsKeyBothSentence)", "if (source != null) logger.lifecycle(serverStampsKeyBothSentence)", "server property arm"),
        StampPlant("the server property is any value", "gradleProperty(serverStampsKeyProperty).orNull?.trim() == \"true\"", "gradleProperty(serverStampsKeyProperty).isPresent", "exact text true"),
        StampPlant("the server note is not logged", "        logger.lifecycle(serverStampsKeyNote)\n", "", "server property arm"),
        StampPlant("the server property name changed", "\"breakerServerStampsKey\"", "\"breakerServerStamps\"", "server property name"),
    )

    private fun buildText(): String {
        val script = File(AppSourceFiles.moduleRoot, "build.gradle.kts")
        check(script.isFile) { "app: build.gradle.kts is missing under ${AppSourceFiles.moduleRoot}" }
        return script.readText(Charsets.UTF_8)
    }

    private fun occurrences(text: String, part: String): Int = text.split(part).size - 1

    private fun count(text: String, rule: Regex): Int = rule.findAll(text).count()

    /** One line per rule of the server property the build file breaks; none means it matches the pinned rules. */
    private fun problems(text: String): List<String> {
        val code: String = AppSourceFiles.strip(text).code
        val rawLines: List<String> = text.lines().map { it.trim() }
        val found: MutableList<String> = mutableListOf()
        if (occurrences(text, stampsName) != 1) found.add("the server property name is not written once")
        if (rawLines.count { it == stampsBothLine } != 1 || rawLines.count { it == stampsNoteLine } != 1) found.add("the two server property texts changed")
        if (count(text, stampsValue) != 1) found.add("the server property does not count only as the exact text true")
        if (count(code, stampsArm) != 1) found.add("the server property arm does not refuse a key file, log the note and come before the unset arm")
        return found
    }

    @Test
    fun `the server property block matches the pinned rules`() {
        val found: List<String> = problems(buildText())
        assertEquals("app: the server property block differs from the pinned rules: $found", emptyList<String>(), found)
    }

    @Test
    fun `the server property rules reject a planted break`() {
        val real: String = buildText()
        for (plant in firing) {
            assertEquals("app: the planted edit ${plant.label} needs its old text once", 1, occurrences(real, plant.old))
            val found: List<String> = problems(real.replace(plant.old, plant.replacement))
            assertTrue("app: the server property rules did not say \"${plant.fragment}\" for ${plant.label}, it said $found", found.any { it.contains(plant.fragment) })
        }
    }
}
