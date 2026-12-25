package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where the start of the app seeds the server address, read as text because no JVM test runs the application
 * class: once, with the app's own assets, settings and files folder, after the wake guard and before the first
 * step that can ask for the address. Each edited sample must be reported; an edit whose text is missing fails.
 */
internal class ServerAddressSeedWiringGateTest {

    private val real: String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerApp.kt")
    private val call = "dev.breaker.dictation.wiring.seedServerAddressAtStart(assets::open, settingsStore, filesDir)"
    private val guard = "dev.breaker.dictation.wiring.startWakeGuard(this, SystemClockAdapter::nowEpochMillis)"
    private val observer = "dictationServiceController.setStateObserver {"

    private fun problems(source: String): List<String> {
        val code = AppSourceFiles.strip(source).code.replace(Regex("""\s+"""), " ")
        val create = code.indexOf("override fun onCreate()")
        val guardAt = code.indexOf("startWakeGuard(", create)
        val callAt = code.indexOf(call, create)
        val observerAt = code.indexOf(observer, create)
        return listOfNotNull(
            "the seed must be called once".takeUnless { Regex("seedServerAddress").findAll(code).count() == 1 },
            "the seed must get the app's assets, settings and files folder".takeUnless { callAt >= 0 },
            "the seed must stand after the wake guard".takeUnless { guardAt in 0 until callAt },
            "the seed must stand before the state observer".takeUnless { callAt in 0 until observerAt },
        )
    }

    private fun edited(old: String, new: String): String {
        check(real.contains(old)) { "app: the sample text '$old' is not in BreakerApp.kt" }
        return real.replace(old, new)
    }

    @Test
    fun `the app seeds the address once, after the wake guard and before the state observer`() {
        assertEquals("app: the place of the address seed", emptyList<String>(), problems(real))
    }

    @Test
    fun `a missing, moved, doubled or changed call is reported`() {
        val removed = edited(call, "")
        val samples = mapOf(
            "no call" to removed,
            "a call in a comment" to edited(call, "// $call"),
            "a call before the wake guard" to removed.replace(guard, "$call; $guard"),
            "a call after the observer" to removed.replace("if (syncOn) syncWorker.onStart()", "if (syncOn) syncWorker.onStart(); $call"),
            "two calls" to edited(call, "$call; $call"),
            "another folder" to edited(call, call.replace("filesDir", "cacheDir")),
            "other settings" to edited(call, call.replace("settingsStore", "otherStore")),
        )
        for ((label, source) in samples) {
            assertTrue("app: the sample '$label' changes nothing", source != real)
            assertTrue("app: $label was not reported", problems(source).isNotEmpty())
        }
    }

    @Test
    fun `spacing and comments are not reported`() {
        assertEquals("app: a line break", emptyList<String>(), problems(edited(call, "$call // seedServerAddress")))
        assertEquals("app: more space", emptyList<String>(), problems(edited("        $call", "\n            $call")))
    }
}
