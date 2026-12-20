package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the two real wirings of the status ask and the website return that no JVM test can reach. The Home
 * wiring in ServiceStatusHomeWire.kt must build its home on the one-shot background, so the status ask never
 * runs on the main thread. BreakerApp must give the composition root the looper post for the website return,
 * so the session flag is set on the main thread. The rules read the real files with comments and literal text
 * removed by the shared scanner, and each one counts the matches in that code.
 */
internal class ServiceStatusWiringGateTest {

    private val dir: String = "kotlin/dev/breaker/dictation/"

    /** The number of matches of [pattern] in the code of the file [name] below the package folder. */
    private fun countOf(name: String, pattern: String): Int =
        Regex(pattern).findAll(AppSourceFiles.strip(AppSourceFiles.mainFile(dir + name)).code).count()

    @Test
    fun `the status ask is built on the one shot background and never on the inline one`() {
        assertEquals(
            "app: ServiceStatusHomeWire.kt must give ServiceStatusHome the one shot background",
            1,
            countOf("ServiceStatusHomeWire.kt", """ServiceStatusHome\s*\([\s\S]*?\bbackground\s*=\s*OneShotBackground\s*\("""),
        )
        assertEquals(
            "app: ServiceStatusHomeWire.kt must not name InlineBackground",
            0,
            countOf("ServiceStatusHomeWire.kt", """\bInlineBackground\b"""),
        )
    }

    @Test
    fun `the website return sets the root main post to the looper post and never the inline one`() {
        assertEquals(
            "app: BreakerApp.kt must set the root handoff main post to MainLooperPost once",
            1,
            countOf("BreakerApp.kt", """\.also\s*\{\s*it\.handoffMain\s*=\s*dev\s*\.\s*breaker\s*\.\s*dictation\s*\.\s*host\s*\.\s*MainLooperPost\s*\(\s*\)\s*\}"""),
        )
        assertEquals(
            "app: BreakerApp.kt must not name InlineMainPost",
            0,
            countOf("BreakerApp.kt", """\bInlineMainPost\b"""),
        )
    }
}
