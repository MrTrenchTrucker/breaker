package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the server-wait wiring that no JVM test can see from the root: the root hands its one holder to the
 * component by name and caps the local engine's decode by it, and the component gives the use case the
 * holder's remaining time. Each pin holds on the real file, is broken by at least one edited sample, and stays
 * quiet on a harmless edit. If the component's default holder were used in production, the first pin would fail.
 */
internal class ServerWaitWiringGateTest {

    private val rootPath: String = "kotlin/dev/breaker/dictation/BreakerCompositionRoot.kt"
    private val componentPath: String = "kotlin/dev/breaker/dictation/wiring/DictationComponent.kt"

    private fun count(code: String, pattern: String): Int = Regex(pattern).findAll(code).count()

    /** [old] replaced by [new] at its first place; fails by name when it is not there. */
    private fun edit(text: String, old: String, new: String): String {
        val at = text.indexOf(old)
        check(at >= 0) { "app: a server wait gate sample lost its text '$old'" }
        return text.substring(0, at) + new + text.substring(at + old.length)
    }

    private val rootPins: Map<String, Pair<String, Int>> = mapOf(
        "ROOT_PASSES_THE_REAL_HOLDER" to Pair("""\bserverWait\s*=\s*serverWait\b""", 1),
        "ROOT_CAPS_THE_LOCAL_DECODE" to Pair("""\bDecodeDeadline\s*\.\s*afterAudioWithin\s*\(\s*serverWait\s*::\s*consumeRemainingMs\s*\)""", 1),
    )

    private val componentPins: Map<String, Pair<String, Int>> = mapOf(
        "COMPONENT_GIVES_THE_USE_CASE_THE_REMAINING_TIME" to Pair("""\bremainingPhoneMs\s*=\s*serverWait\s*::\s*remainingMs\b""", 1),
        "COMPONENT_BUILDS_NO_NINE_PARAMETER_USE_CASE" to Pair("""localFormatter\s*=\s*localFormatter\s*,?\s*\)""", 0),
    )

    private val rootSample: String = AppSourceFiles.mainFile(rootPath)
    private val componentSample: String = AppSourceFiles.mainFile(componentPath)

    private fun rootCode(text: String): String = AppSourceFiles.strip(text).code
    private fun componentCode(text: String): String = AppSourceFiles.strip(text).code

    /** Per pin: the edits (old to new) that must break it, each on the root or the component text. */
    private val rootFiring: Map<String, List<Pair<String, String>>> = mapOf(
        "ROOT_PASSES_THE_REAL_HOLDER" to listOf(
            "serverWait = serverWait," to "serverWait = ServerWaitHolder { 0L },",
            "serverWait = serverWait," to "",
        ),
        "ROOT_CAPS_THE_LOCAL_DECODE" to listOf(
            "decodeDeadline = DecodeDeadline.afterAudioWithin(serverWait::consumeRemainingMs)" to "decodeDeadline = DecodeDeadline.afterAudio()",
            "afterAudioWithin(serverWait::consumeRemainingMs)" to "afterAudioWithin(serverWait::consumeRemaining)",
        ),
    )

    private val componentFiring: Map<String, List<Pair<String, String>>> = mapOf(
        "COMPONENT_GIVES_THE_USE_CASE_THE_REMAINING_TIME" to listOf(
            "remainingPhoneMs = serverWait::remainingMs," to "remainingPhoneMs = { null },",
            "remainingPhoneMs = serverWait::remainingMs," to "",
        ),
        "COMPONENT_BUILDS_NO_NINE_PARAMETER_USE_CASE" to listOf(
            "            remainingPhoneMs = serverWait::remainingMs,\n" to "",
        ),
    )

    @Test
    fun `every pin holds on the real root and component`() {
        val root = rootCode(rootSample)
        for ((name, pin) in rootPins) {
            assertEquals("app: the composition root breaks pin $name", pin.second, count(root, pin.first))
        }
        val component = componentCode(componentSample)
        for ((name, pin) in componentPins) {
            assertEquals("app: the component breaks pin $name", pin.second, count(component, pin.first))
        }
    }

    @Test
    fun `every root pin breaks on its edited samples`() {
        for ((name, samples) in rootFiring) {
            val pin = rootPins.getValue(name)
            for ((old, new) in samples) {
                val edited = rootCode(edit(rootSample, old, new))
                assertFalse("app: pin $name must break on '$old' => '$new'", count(edited, pin.first) == pin.second)
            }
        }
    }

    @Test
    fun `every component pin breaks on its edited samples`() {
        for ((name, samples) in componentFiring) {
            val pin = componentPins.getValue(name)
            for ((old, new) in samples) {
                val edited = componentCode(edit(componentSample, old, new))
                assertFalse("app: pin $name must break on '$old' => '$new'", count(edited, pin.first) == pin.second)
            }
        }
    }

    @Test
    fun `a harmless spacing edit keeps every pin`() {
        val root = rootCode(edit(rootSample, "serverWait = serverWait,", "serverWait =\n                serverWait,"))
        assertEquals("app: spacing must not break the root's holder pin", 1, count(root, rootPins.getValue("ROOT_PASSES_THE_REAL_HOLDER").first))
        val component = componentCode(edit(componentSample, "remainingPhoneMs = serverWait::remainingMs,", "remainingPhoneMs =\n                serverWait::remainingMs,"))
        assertEquals("app: spacing must not break the component's pin", 1, count(component, componentPins.getValue("COMPONENT_GIVES_THE_USE_CASE_THE_REMAINING_TIME").first))
    }

    @Test
    fun `a sample whose target text is missing fails by name`() {
        val thrown = assertThrows("app: a missing target must fail", IllegalStateException::class.java) {
            edit("val a = 1", "no such text", "x")
        }
        assertTrue("app: the failure must name the lost text", thrown.message!!.contains("no such text"))
    }
}
