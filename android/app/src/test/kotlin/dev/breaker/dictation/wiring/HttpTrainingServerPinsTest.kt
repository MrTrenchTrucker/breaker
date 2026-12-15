package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.PhraseKind
import dev.breaker.dictation.gates.AppSourceFiles
import dev.breaker.dictation.gates.Stripped
import dev.breaker.shared.api.TrainingKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pins on the training server over HTTP, and the one link between the phone's phrase kinds and the contract's
 * kinds. Each rule reads the code of the real file with comments and string literal text cut out, and is proven on
 * its own samples: two sources that break it and one that does not.
 */
class HttpTrainingServerPinsTest {

    private val serverFile: String = "kotlin/dev/breaker/dictation/wiring/HttpTrainingServer.kt"

    private class Rule(
        val name: String,
        val holds: (Stripped, String) -> Boolean,
        val broken: List<String>,
        val quiet: String,
    )

    private fun squeezed(code: String): String = code.replace(Regex("\\s+"), "")

    private fun region(code: String, from: String, to: String): String {
        val start = code.indexOf(from)
        val end = code.indexOf(to, start + 1)
        return if (start < 0 || end < 0) "" else code.substring(start, end)
    }

    private val rules: List<Rule> = listOf(
        Rule(
            "the bearer is read from the session of the call and no field holds a token",
            { s, code ->
                !Regex("\\b(val|var)\\s+\\w*[Tt]oken\\b").containsMatchIn(s.code) &&
                    Regex("addressed\\.session\\.token").findAll(code).count() == 1 && s.literals.contains("Bearer ")
            },
            listOf(
                "class S { private var cachedToken: String = \"\" fun h(addressed: A) = \"Bearer \" + addressed.session.token }",
                "class S { fun h(addressed: A) = \"Bearer \" + addressed.session.token fun g(addressed: A) = addressed.session.token }",
            ),
            "class S { fun h(addressed: A) = \"Bearer \" + addressed.session.token }",
        ),
        Rule(
            "the text form of the server is fixed",
            { s, code -> s.literals.contains("HttpTrainingServer") && code.contains("overridefuntoString():String=") },
            listOf(
                "class S { override fun toString(): String = \"Server \" + transport }",
                "class S { fun f() { } }",
            ),
            "class S { override fun toString(): String = \"HttpTrainingServer\" }",
        ),
        Rule(
            "the caps come from the limits of the training client",
            { _, code -> code.contains("TrainingLimits.MAX_UPLOAD_BYTES") && code.contains("TrainingLimits.MAX_MODEL_BYTES") },
            listOf(
                "class S { fun f(w: ByteArray) = w.size > 131072 && TrainingLimits.MAX_MODEL_BYTES > 0 }",
                "class S { fun f(w: ByteArray) = w.size > TrainingLimits.MAX_UPLOAD_BYTES && 33554432L > 0 }",
            ),
            "class S { fun f(w: ByteArray) = w.size > TrainingLimits.MAX_UPLOAD_BYTES && TrainingLimits.MAX_MODEL_BYTES > 0 }",
        ),
        Rule(
            "the model is read through the open call and never through the send call",
            { _, code ->
                val body = region(code, "overridefundownloadModel(", "overridefundeleteMySamples")
                body.contains("transport.open(") && !body.contains("transport.send(")
            },
            listOf(
                "class S { override fun downloadModel(j: J) { transport.send(r) } override fun deleteMySamples() { } }",
                "class S { override fun downloadModel(j: J) { transport.open(r) transport.send(r) } override fun deleteMySamples() { } }",
            ),
            "class S { override fun downloadModel(j: J) { transport.open(r) } override fun deleteMySamples() { } }",
        ),
        Rule(
            "an expected outcome is an answer and is never thrown",
            { s, _ -> !Regex("\\bthrow\\b").containsMatchIn(s.code) },
            listOf(
                "class S { fun f() { throw IllegalStateException(token) } }",
                "class S { fun f(x: Int) = if (x > 0) 1 else throw IOException() }",
            ),
            "class S { fun f(x: Int) = if (x > 0) 1 else 2 }",
        ),
    )

    private fun codeOf(source: String): Pair<Stripped, String> {
        val stripped = AppSourceFiles.strip(source)
        return stripped to squeezed(stripped.code)
    }

    @Test
    fun `every rule holds on the real source`() {
        val (stripped, code) = codeOf(AppSourceFiles.mainFile(serverFile))
        for (rule in rules) {
            assertTrue("app: the real source breaks the rule '${rule.name}'", rule.holds(stripped, code))
        }
    }

    @Test
    fun `every rule fires on two broken samples`() {
        for (rule in rules) {
            assertTrue("app: the rule '${rule.name}' has fewer than two broken samples", rule.broken.size >= 2)
            for (sample in rule.broken) {
                val (stripped, code) = codeOf(sample)
                assertFalse("app: the rule '${rule.name}' did not fire on a broken sample: $sample", rule.holds(stripped, code))
            }
        }
    }

    @Test
    fun `every rule stays quiet on its quiet sample`() {
        for (rule in rules) {
            val (stripped, code) = codeOf(rule.quiet)
            assertTrue("app: the rule '${rule.name}' fired on its quiet sample", rule.holds(stripped, code))
        }
    }

    @Test
    fun `the phone's phrase kinds are the contract's training kinds by name`() {
        assertEquals(
            "app: the phrase kinds and the contract kinds differ, so the path word would drift",
            TrainingKind.values().map { it.name },
            PhraseKind.entries.map { it.name },
        )
    }
}
