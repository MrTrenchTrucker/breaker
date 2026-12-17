package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-text rules for the devices wiring of the settings host: the row flag is set from the callback and the
 * live session on both drawing paths, the tap on the row is answered with the callback, and the host declares the
 * callback property with a null default and implements DevicesRow. Each rule holds on the real file and is
 * reported on an edited copy of it. Comments are removed and white space is made into one space.
 */
class SettingsDevicesHostRulesTest {
    private val code = withoutComments(mainSourceOf("render/SettingsHostView.kt")).replace(Regex("""\s+"""), " ")

    private val flagLine = "handler.showingDevices(onDevices != null && !signedOut())"

    private val tapLine = "intent is ScreenIntent.Home && intent.action == HomeActions.DEVICES -> onDevices?.invoke()"

    private val propertyLine = "override var onDevices: (() -> Unit)? = null"

    private val headerLine = "DevicesRow, DownloadControl, ChangePasswordRow {"

    private fun countOf(text: String, part: String): Int = Regex(Regex.escape(part)).findAll(text).count()

    private fun problems(text: String): List<String> = listOfNotNull(
        "the devices flag is not set from the callback and the live session on both drawing paths".takeIf { countOf(text, flagLine) != 2 },
        "the tap on the devices row is not answered with the callback".takeIf { countOf(text, tapLine) != 1 },
        "the host does not declare the devices property with a null default".takeIf { countOf(text, propertyLine) != 1 },
        "the host does not implement DevicesRow".takeIf { countOf(text, headerLine) != 1 },
    )

    @Test
    fun `the devices flag comes from the callback and the live session on both drawing paths`() {
        assertTrue("settings host: devices: a flag without the session check must be reported",
            problems(code.replace(flagLine, "handler.showingDevices(onDevices != null)")).isNotEmpty())
        assertTrue("settings host: devices: a flag without the callback check must be reported",
            problems(code.replace(flagLine, "handler.showingDevices(!signedOut())")).isNotEmpty())
        assertTrue("settings host: devices: the flag rules on the real file: ${problems(code)}", problems(code).isEmpty())
    }

    @Test
    fun `a tap on the devices row is answered with the callback`() {
        assertTrue("settings host: devices: a deleted tap intercept must be reported",
            problems(code.replace("$tapLine ", "")).isNotEmpty())
        assertTrue("settings host: devices: a tap answered by sign in must be reported",
            problems(code.replace("-> onDevices?.invoke()", "-> onSignIn()")).isNotEmpty())
        assertTrue("settings host: devices: the tap rule on the real file: ${problems(code)}", problems(code).isEmpty())
    }

    @Test
    fun `the host declares the devices property and implements DevicesRow`() {
        assertTrue("settings host: devices: a removed property must be reported",
            problems(code.replace(propertyLine, "")).isNotEmpty())
        assertTrue("settings host: devices: a property typed non-null must be reported",
            problems(code.replace(propertyLine, "override var onDevices: () -> Unit = {}")).isNotEmpty())
        assertTrue("settings host: devices: a host that does not implement DevicesRow must be reported",
            problems(code.replace(headerLine, "DownloadControl, ChangePasswordRow {")).isNotEmpty())
        assertTrue("settings host: devices: the property rules on the real file: ${problems(code)}", problems(code).isEmpty())
    }
}
