package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AccountNotices
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.HomeControl
import org.junit.Assert.assertEquals
import org.junit.Test

/** Records what the Home view was given; [failShow] makes the view refuse the line. */
private class RecordingHome(
    private val events: MutableList<String>,
    private val failShow: Boolean = false,
) : HomeControl {
    val shown = mutableListOf<String?>()

    override fun showLine(line: String?) {}

    override fun showRecording(recording: Boolean) {}

    override fun refresh() {}

    override fun showNotice(notice: String?) {
        events.add("show")
        if (failShow) throw IllegalStateException("the view refused the line")
        shown.add(notice)
    }
}

/** An in-memory settings store that records every save, in order, into the shared [events]. */
private class MemorySettings(
    initial: AppSettings,
    private val events: MutableList<String>,
    private val failLoad: Boolean = false,
) : SettingsStore {
    var current: AppSettings = initial
    val saves = mutableListOf<AppSettings>()

    override fun load(): AppSettings {
        if (failLoad) throw IllegalStateException("the settings could not be read")
        return current
    }

    override fun save(settings: AppSettings) {
        events.add("save")
        saves.add(settings)
        current = settings
    }
}

class AccountNoticeHomeTest {
    private val events = mutableListOf<String>()

    private fun settings(reset: Long = 0L, keys: Long = 0L, failLoad: Boolean = false) =
        MemorySettings(AppSettings(accountResetShownMillis = reset, keysChangedShownMillis = keys), events, failLoad)

    private fun resume(store: SettingsStore, given: AccountNotices, home: HomeControl?) =
        AccountNoticeHome(store, { given }, { "date-$it" }).onResume(home)

    @Test
    fun `no dates shows nothing and saves nothing`() {
        val store = settings()
        val view = RecordingHome(events)
        resume(store, AccountNotices.NONE, view)
        assertEquals("shown", emptyList<String?>(), view.shown)
        assertEquals("saves", emptyList<AppSettings>(), store.saves)
    }

    @Test
    fun `a new reset date shows the reset sentence and is recorded after the show`() {
        val store = settings()
        val view = RecordingHome(events)
        resume(store, AccountNotices(1000L, null), view)
        assertEquals("shown", listOf("This account was reset on date-1000."), view.shown)
        assertEquals("reset stored", 1000L, store.current.accountResetShownMillis)
        assertEquals("keys untouched", 0L, store.current.keysChangedShownMillis)
        assertEquals("order", listOf("show", "save"), events)
    }

    @Test
    fun `a new keys date shows the keys sentence`() {
        val store = settings()
        val view = RecordingHome(events)
        resume(store, AccountNotices(null, 2000L), view)
        assertEquals("shown", listOf("The keys of this account last changed on date-2000."), view.shown)
        assertEquals("keys stored", 2000L, store.current.keysChangedShownMillis)
        assertEquals("reset untouched", 0L, store.current.accountResetShownMillis)
    }

    @Test
    fun `both new dates join the two sentences with one space and save once with both`() {
        val store = settings()
        val view = RecordingHome(events)
        resume(store, AccountNotices(1000L, 2000L), view)
        assertEquals(
            "shown",
            listOf("This account was reset on date-1000. The keys of this account last changed on date-2000."),
            view.shown,
        )
        assertEquals("one save", 1, store.saves.size)
        assertEquals("reset", 1000L, store.saves[0].accountResetShownMillis)
        assertEquals("keys", 2000L, store.saves[0].keysChangedShownMillis)
    }

    @Test
    fun `the same dates as stored show nothing and save nothing`() {
        val store = settings(reset = 1000L, keys = 2000L)
        val view = RecordingHome(events)
        resume(store, AccountNotices(1000L, 2000L), view)
        assertEquals("shown", emptyList<String?>(), view.shown)
        assertEquals("saves", emptyList<AppSettings>(), store.saves)
    }

    @Test
    fun `only the keys date changed shows the keys sentence and keeps the stored reset date`() {
        val store = settings(reset = 1000L, keys = 1500L)
        val view = RecordingHome(events)
        resume(store, AccountNotices(1000L, 2000L), view)
        assertEquals("shown", listOf("The keys of this account last changed on date-2000."), view.shown)
        assertEquals("reset kept", 1000L, store.current.accountResetShownMillis)
        assertEquals("keys", 2000L, store.current.keysChangedShownMillis)
    }

    @Test
    fun `a date earlier than the stored one but different counts as new`() {
        val store = settings(reset = 5000L)
        val view = RecordingHome(events)
        resume(store, AccountNotices(1000L, null), view)
        assertEquals("shown", listOf("This account was reset on date-1000."), view.shown)
        assertEquals("reset", 1000L, store.current.accountResetShownMillis)
    }

    @Test
    fun `a missing keys date keeps the stored keys date when the reset date is new`() {
        val store = settings(reset = 1000L, keys = 2000L)
        val view = RecordingHome(events)
        resume(store, AccountNotices(3000L, null), view)
        assertEquals("reset", 3000L, store.current.accountResetShownMillis)
        assertEquals("keys kept", 2000L, store.current.keysChangedShownMillis)
    }

    @Test
    fun `a view that refuses the line saves nothing and throws nothing`() {
        val store = settings()
        resume(store, AccountNotices(1000L, null), RecordingHome(events, failShow = true))
        assertEquals("saves", emptyList<AppSettings>(), store.saves)
    }

    @Test
    fun `no home view does nothing at all`() {
        val store = settings()
        resume(store, AccountNotices(1000L, 2000L), null)
        assertEquals("events", emptyList<String>(), events)
        assertEquals("saves", emptyList<AppSettings>(), store.saves)
    }

    @Test
    fun `a failure to read the settings is swallowed and shows nothing`() {
        val store = settings(failLoad = true)
        val view = RecordingHome(events)
        resume(store, AccountNotices(1000L, 2000L), view)
        assertEquals("shown", emptyList<String?>(), view.shown)
    }

    @Test
    fun `a failure to read the notices is swallowed and shows nothing`() {
        val store = settings()
        val view = RecordingHome(events)
        AccountNoticeHome(store, { throw IllegalStateException("the notices could not be read") }, { "date-$it" }).onResume(view)
        assertEquals("shown", emptyList<String?>(), view.shown)
        assertEquals("saves", emptyList<AppSettings>(), store.saves)
    }
}
