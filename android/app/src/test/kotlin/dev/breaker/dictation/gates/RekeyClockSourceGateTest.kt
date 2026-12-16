package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the clock of the rekey finish in its source. The finish takes its clock from the app's one elapsed-time
 * function, and that function reads the monotonic clock: the wiring file reads no clock word itself, and the root
 * file that holds the function reads System.nanoTime() and never the wall clock. A behaviour test cannot tell
 * these apart on a test host, so this gate reads the source. The controls show that the pin finds a clock word in
 * code and does not find one in a comment, so a zero from the pin means absent.
 */
internal class RekeyClockSourceGateTest {

    private val wallClock: String = "System.currentTimeMillis"
    private val monotonicClock: String = "System.nanoTime()"
    private val elapsedName: String = "elapsedMillisNow"
    private val clockWords: List<String> = listOf("currentTimeMillis", "nanoTime", "SystemClock")

    private val converterCode: String = AppSourceFiles.strip(
        AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/RekeyConverterWiring.kt"),
    ).code

    private val elapsedCode: String = AppSourceFiles.strip(
        AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/ElapsedMillis.kt"),
    ).code

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    @Test
    fun `the rekey finish takes its clock from the elapsed function`() {
        assertTrue(
            "app: the rekey finish must use elapsedMillisNow in code",
            occurrences(converterCode, elapsedName) > 0,
        )
    }

    @Test
    fun `the rekey finish reads no clock word in code`() {
        for (word in clockWords) {
            assertEquals(
                "app: the rekey finish must not read a clock, found $word",
                0,
                occurrences(converterCode, word),
            )
        }
    }

    @Test
    fun `the elapsed function reads the monotonic clock`() {
        assertTrue(
            "app: ElapsedMillis.kt must read System.nanoTime() in code",
            occurrences(elapsedCode, monotonicClock) > 0,
        )
    }

    @Test
    fun `the elapsed function reads no wall clock`() {
        assertEquals(
            "app: ElapsedMillis.kt must not read the wall clock",
            0,
            occurrences(elapsedCode, wallClock),
        )
    }

    @Test
    fun `a sample that reads the wall clock in code is found by the pin`() {
        val sample: String = AppSourceFiles.strip("val now: () -> Long = { System.currentTimeMillis() }").code
        assertEquals(
            "app: the control sample must show the wall clock pin finds a use in code",
            1,
            occurrences(sample, wallClock),
        )
    }

    @Test
    fun `a wall clock word inside a comment is not a use`() {
        val sample: String = AppSourceFiles.strip("// System.currentTimeMillis is named here only\nval x = 1").code
        assertEquals(
            "app: the control sample must show a comment is stripped before the pin reads it",
            0,
            occurrences(sample, wallClock),
        )
    }
}
