package dev.breaker.dictation.ui.screen.settings

import dev.breaker.dictation.ui.gate.mainSourceOf
import dev.breaker.dictation.ui.gate.withoutComments
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-text rules for the change-password wiring of the settings host: the row flag is set from the
 * callback and the live session on both drawing paths, the tap on the row is answered with the callback,
 * and the host declares the callback property with a null default and implements ChangePasswordRow. Each rule holds on the real file and is
 * reported on an edited copy of it. Comments are removed and white space is made into one space.
 */
class SettingsChangePasswordHostRulesTest {
    private val code = withoutComments(mainSourceOf("render/SettingsHostView.kt")).replace(Regex("""\s+"""), " ")

    private val flagLine = "handler.showingChangePassword(onChangePassword != null && !signedOut())"

    private val tapLine = "intent is ScreenIntent.Home && intent.action == HomeActions.CHANGE_PASSWORD -> onChangePassword?.invoke()"

    private val propertyLine = "override var onChangePassword: (() -> Unit)? = null"

    private val headerLine = "DownloadControl, ChangePasswordRow {"

    private fun countOf(text: String, part: String): Int = Regex(Regex.escape(part)).findAll(text).count()

    private fun problems(text: String): List<String> = listOfNotNull(
        "the row flag is not set from the callback and the live session on both drawing paths".takeIf { countOf(text, flagLine) != 2 },
        "the tap on the change password row is not answered with the callback".takeIf { countOf(text, tapLine) != 1 },
        "the host does not declare the change password property with a null default".takeIf { countOf(text, propertyLine) != 1 },
        "the host does not implement ChangePasswordRow".takeIf { countOf(text, headerLine) != 1 },
    )

    @Test
    fun `the row flag comes from the callback and the live session on both drawing paths`() {
        assertTrue("settings host: change password: a flag without the session check must be reported",
            problems(code.replace(flagLine, "handler.showingChangePassword(onChangePassword != null)")).isNotEmpty())
        assertTrue("settings host: change password: a flag without the callback check must be reported",
            problems(code.replace(flagLine, "handler.showingChangePassword(!signedOut())")).isNotEmpty())
        assertTrue("settings host: change password: the flag rules on the real file: ${problems(code)}", problems(code).isEmpty())
    }

    @Test
    fun `a tap on the change password row is answered with the callback`() {
        assertTrue("settings host: change password: a deleted tap intercept must be reported",
            problems(code.replace("$tapLine ", "")).isNotEmpty())
        assertTrue("settings host: change password: a tap answered by sign in must be reported",
            problems(code.replace("-> onChangePassword?.invoke()", "-> onSignIn()")).isNotEmpty())
        assertTrue("settings host: change password: the tap rule on the real file: ${problems(code)}", problems(code).isEmpty())
    }

    @Test
    fun `the host declares the change password property and implements ChangePasswordRow`() {
        assertTrue("settings host: change password: a removed property must be reported",
            problems(code.replace(propertyLine, "")).isNotEmpty())
        assertTrue("settings host: change password: a property typed non-null must be reported",
            problems(code.replace(propertyLine, "override var onChangePassword: () -> Unit = {}")).isNotEmpty())
        assertTrue("settings host: change password: a host that does not implement ChangePasswordRow must be reported",
            problems(code.replace(headerLine, "DownloadControl {")).isNotEmpty())
        assertTrue("settings host: change password: the property rules on the real file: ${problems(code)}", problems(code).isEmpty())
    }
}
