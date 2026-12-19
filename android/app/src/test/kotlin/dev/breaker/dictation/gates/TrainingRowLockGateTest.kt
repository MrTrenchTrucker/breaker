package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the answer the Settings training row takes its state from, because it lives in the Android application
 * sources: the wiring answers the locked row when the phone has no signed-in addressed session or no stored
 * server address, so the row appears on a phone that cannot open the training pages, the trained row for an
 * installed keyword model, and the standard row otherwise, with no hidden answer. Each pin is counted in the
 * code of its file, with comments and literal text blanked. Each control removes the pinned text from a copy
 * of the source and requires the pin to find nothing in that copy.
 */
internal class TrainingRowLockGateTest {

    private val wiringCode: String =
        AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/TrainingScreens.kt")).code

    private val lockedPin: String =
        "app.compositionRoot.addressedSession() == null || app.compositionRoot.serverUrl().isBlank() -> TrainingControl.ROW_LOCKED"
    private val trainedPin: String =
        "userKeywordStore(app.filesDir).installedDigest() != null -> TrainingControl.ROW_TRAINED"
    private val standardPin: String =
        "else -> TrainingControl.ROW_STANDARD"
    private val hiddenAnswerPin: String =
        "-> TrainingControl.ROW_HIDDEN"

    private fun occurrences(code: String, pin: String): Int = code.split(pin).size - 1

    @Test
    fun `app the wiring answers the locked row without a session or an address exactly once`() {
        assertEquals(
            "app: the wiring must answer the locked row without a session or an address exactly once",
            1,
            occurrences(wiringCode, lockedPin),
        )
    }

    @Test
    fun `app the wiring answers the trained row for an installed keyword model exactly once`() {
        assertEquals(
            "app: the wiring must answer the trained row for an installed keyword model exactly once",
            1,
            occurrences(wiringCode, trainedPin),
        )
    }

    @Test
    fun `app the wiring answers the standard row otherwise exactly once`() {
        assertEquals(
            "app: the wiring must answer the standard row otherwise exactly once",
            1,
            occurrences(wiringCode, standardPin),
        )
    }

    @Test
    fun `app the wiring answers no hidden row`() {
        assertEquals(
            "app: the wiring must not answer the hidden row",
            0,
            occurrences(wiringCode, hiddenAnswerPin),
        )
    }

    @Test
    fun `app a copy of the wiring without the locked row answer reports the pin missing`() {
        val withoutPin = wiringCode.replace(lockedPin, "")
        assertEquals(
            "app: the copy without the locked row answer must report the pin missing",
            0,
            occurrences(withoutPin, lockedPin),
        )
    }
}
