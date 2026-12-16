package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AccountNotices
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.HomeControl
import java.text.DateFormat
import java.util.Date

/**
 * The account notices on Home: the day the account was reset and the day its keys last changed.
 *
 * Each date is named once. A date is shown when it is set and differs from the one stored as shown,
 * and the two stored dates are written after the line is shown, so a notice that could not be drawn
 * is not recorded as seen. The words are written here, and the Home view draws them in its notice line.
 *
 * A failure in reading or writing settings, or in showing the line, is dropped: a notice is never
 * worth a crash.
 */
internal class AccountNoticeHome(
    private val settings: SettingsStore,
    private val notices: () -> AccountNotices,
    private val formatDate: (Long) -> String,
) {
    /** The launcher came to the front with [home] on screen; null while no home view is up, and nothing is done then. */
    fun onResume(home: HomeControl?) {
        if (home == null) return
        try {
            val notice = notices()
            val stored = settings.load()
            val reset = notice.resetAtMillis
            val keys = notice.rekeyedAtMillis
            val lines = mutableListOf<String>()
            if (reset != null && reset != stored.accountResetShownMillis) {
                lines.add("This account was reset on " + formatDate(reset) + ".")
            }
            if (keys != null && keys != stored.keysChangedShownMillis) {
                lines.add("The keys of this account last changed on " + formatDate(keys) + ".")
            }
            if (lines.isEmpty()) return
            home.showNotice(lines.joinToString(" "))
            settings.recordNoticesShown(
                reset ?: stored.accountResetShownMillis,
                keys ?: stored.keysChangedShownMillis,
            )
        } catch (failure: RuntimeException) {
            // A notice is never worth a crash; nothing is recorded when the failure comes first.
        }
    }
}

/** The phone's own date for [millis], in the phone's zone and language, in the medium style. */
internal fun localDateText(millis: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(millis))

/**
 * The account notices for the app's root: the dates come from the sign-in service the root holds,
 * and the shown dates from the settings store. The sign-in service is read through its own type,
 * because the root exposes the interface only.
 */
internal fun accountNoticeHomeOf(root: BreakerCompositionRoot): AccountNoticeHome = AccountNoticeHome(
    root.settingsStore,
    { (root.authService as? ServerAuthService)?.lastAccountNotices ?: AccountNotices.NONE },
    ::localDateText,
)
