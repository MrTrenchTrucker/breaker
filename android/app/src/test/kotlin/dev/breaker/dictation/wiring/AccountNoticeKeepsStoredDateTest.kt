package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AccountNotices
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.HomeControl
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keeps the lines the Home view was given. */
private class KeepHome : HomeControl {
    val shown = mutableListOf<String?>()

    override fun showLine(line: String?) {}

    override fun showRecording(recording: Boolean) {}

    override fun refresh() {}

    override fun showNotice(notice: String?) {
        shown.add(notice)
    }
}

/**
 * An in-memory settings store that keeps its values in [current]. It records each call to
 * [recordNoticesShown] with the dates it received, and applies them, so a test reads the
 * stored values back from the store itself.
 */
private class KeepSettings(initial: AppSettings) : SettingsStore {
    var current: AppSettings = initial
    val received = mutableListOf<Pair<Long, Long>>()
    val saves = mutableListOf<AppSettings>()

    override fun load(): AppSettings = current

    override fun save(settings: AppSettings) {
        saves.add(settings)
        current = settings
    }

    override fun recordNoticesShown(resetMillis: Long, keysMillis: Long) {
        received.add(resetMillis to keysMillis)
        current = current.copy(accountResetShownMillis = resetMillis, keysChangedShownMillis = keysMillis)
    }
}

class AccountNoticeKeepsStoredDateTest {
    private fun resume(store: SettingsStore, notices: AccountNotices, view: HomeControl) =
        AccountNoticeHome(store, { notices }, { "date-$it" }).onResume(view)

    @Test
    fun `a notice with only the keys date new keeps the stored reset date`() {
        val store = KeepSettings(AppSettings(accountResetShownMillis = 1000L, keysChangedShownMillis = 0L))
        val view = KeepHome()
        resume(store, AccountNotices(null, 2000L), view)
        assertEquals("shown", listOf("The keys of this account last changed on date-2000."), view.shown)
        assertEquals("reset kept", 1000L, store.current.accountResetShownMillis)
        assertEquals("keys stored", 2000L, store.current.keysChangedShownMillis)
    }

    @Test
    fun `a notice with only the reset date new keeps the stored keys date`() {
        val store = KeepSettings(AppSettings(accountResetShownMillis = 0L, keysChangedShownMillis = 2000L))
        val view = KeepHome()
        resume(store, AccountNotices(1000L, null), view)
        assertEquals("shown", listOf("This account was reset on date-1000."), view.shown)
        assertEquals("reset stored", 1000L, store.current.accountResetShownMillis)
        assertEquals("keys kept", 2000L, store.current.keysChangedShownMillis)
    }

    @Test
    fun `two null dates show nothing, record nothing, and leave both stored dates unchanged`() {
        val store = KeepSettings(AppSettings(accountResetShownMillis = 1000L, keysChangedShownMillis = 2000L))
        val view = KeepHome()
        resume(store, AccountNotices(null, null), view)
        assertEquals("shown", emptyList<String?>(), view.shown)
        assertEquals("received", emptyList<Pair<Long, Long>>(), store.received)
        assertEquals("saves", emptyList<AppSettings>(), store.saves)
        assertEquals("reset unchanged", 1000L, store.current.accountResetShownMillis)
        assertEquals("keys unchanged", 2000L, store.current.keysChangedShownMillis)
    }
}
