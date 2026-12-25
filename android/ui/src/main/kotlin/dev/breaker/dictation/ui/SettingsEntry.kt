package dev.breaker.dictation.ui

import dev.breaker.dictation.ui.render.AndroidClipboard
import dev.breaker.dictation.ui.render.HistoryHostView
import dev.breaker.dictation.ui.render.LateDelayedWork
import dev.breaker.dictation.ui.render.ScreenRenderer
import dev.breaker.dictation.ui.render.SettingsHostView
import dev.breaker.dictation.ui.screen.about.AboutHostView
import dev.breaker.dictation.ui.screen.about.AboutScreen
import dev.breaker.dictation.ui.screen.history.HistoryDispatcher
import dev.breaker.dictation.ui.screen.history.LocalizedTimestampFormat
import dev.breaker.dictation.ui.screen.howitworks.HowItWorksHostView
import dev.breaker.dictation.ui.screen.howitworks.HowItWorksScreen
import dev.breaker.dictation.ui.screen.settings.SettingsIntentHandler
import dev.breaker.dictation.ui.screen.settings.ModelRowItem
import dev.breaker.dictation.ui.screen.settings.ServerAddressEntry
import dev.breaker.dictation.ui.screen.settings.SettingsScreen
import dev.breaker.dictation.ui.theme.ThemeController
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.theme.isNightMode
import dev.breaker.dictation.ui.theme.storedTheme
import dev.breaker.dictation.ui.theme.bindThemeChanges
import java.time.ZoneId

/*
 * The module's whole public surface: six functions and four interfaces, pinned by
 * the public surface check.
 *
 * The app owns the activity, the manifest entry, the settings store and the
 * switch that turns Breaker on and off; this module owns no window and no
 * storage. So there are six ways in, each of which takes what the app owns and
 * gives back a view to put in the layout, and four interfaces: BreakerSwitch, for
 * the app to implement, and three controls the app calls on the views it is given.
 * Everything a screen needs is built here and held by its
 * view, which is what lets the whole module ship without an activity of its own
 * and without a reference that outlives the window it was made for.
 */

/**
 * Builds the settings screen as a view for [context].
 *
 * The phone's own light or dark mode is read from [context] once, here, and
 * never again: a mode that reports neither night nor day counts as light, and
 * the reading belongs to the controller that decides what to draw. A change to
 * the phone's mode brings the activity back up by default, which calls this
 * again and reads the mode again; an app that keeps its view across such a
 * change keeps the mode that was read when the view was made.
 *
 * Every setting is read from and written to [settings], including the theme, so
 * this function touches no storage of its own and creates nothing that persists
 * after the returned view is dropped.
 *
 * The model download line is drawn with the ui kit's DownloadBarView. The
 * download state wires to the view through the app's ModelDownloadNotice callbacks
 * the app calls on the returned view.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the store the app owns, through which every change is written.
 * @param modelReady answers whether the speech model is on the phone right now.
 * @param downloadLine answers the sentence to show under the model download, or null.
 * @param onDownloadModel asks the app to download the speech model.
 * @param sessionLive answers whether the session is live, or null for always live; the signed-out block shows when it is not.
 * @param onSignIn asks the app to start signing in, or null for nothing; called when that block's Sign in is tapped.
 * @param serverAddressStatus answers the app's reading of the stored server addresses, or null for no status line; read once per drawing.
 * @param offeredModels answers the speech models offered, each with its id, label, rating, size and credit; empty keeps the one Download button.
 * @param installedModel answers whether the model with that id is on the phone.
 * @param downloadingModelId answers the id of the model downloading now, or null.
 * @param onDownloadModelId asks the app to download the model with that id.
 * @param onDeleteModel asks the app to delete the model with that id; the model in use is never passed.
 * @param onUseModel asks the app to save the model with that id as the model in use.
 * @param trainingRow answers the Settings training row to draw (ROW_HIDDEN, ROW_STANDARD or ROW_TRAINED), or null for no row.
 * @param onOpenTraining asks the app to open the training screens, or null for nothing.
 * @return a view that shows the settings and can be put in a layout as it stands.
 */
// The parameter types are written out in full: this is the one line of this
// module that an app reads, and it should say what it takes without asking the
// reader to follow an import.
fun createSettingsView(
    context: android.content.Context,
    settings: dev.breaker.dictation.core.port.SettingsStore,
    modelReady: () -> Boolean,
    downloadLine: () -> String?,
    onDownloadModel: () -> Unit,
    onThemeChanged: (() -> Unit)? = null,
    sessionLive: (() -> Boolean)? = null,
    onSignIn: (() -> Unit)? = null,
    serverAddressStatus: (() -> dev.breaker.dictation.ui.screen.settings.ServerAddressStatus)? = null,
    offeredModels: (() -> List<dev.breaker.dictation.ui.SpeechModelChoice>)? = null,
    installedModel: ((String) -> Boolean)? = null,
    downloadingModelId: (() -> String?)? = null,
    onDownloadModelId: ((String) -> Unit)? = null,
    onDeleteModel: ((String) -> Unit)? = null,
    onUseModel: ((String) -> Unit)? = null,
    trainingRow: (() -> Int)? = null,
    onOpenTraining: (() -> Unit)? = null,
): android.view.View {
    val phoneIsDark = isNightMode(context.resources.configuration.uiMode)
    val themes = ThemeController(settings, phoneIsDark)
    bindThemeChanges(themes, onThemeChanged)
    val handler = SettingsIntentHandler(settings, themes, SettingsScreen())
    // The model fallbacks are written in the body, after the view's first lines, so no brace sits in the signature.
    val offeredFn: () -> List<SpeechModelChoice> = offeredModels ?: { emptyList() }
    val installedFn: (String) -> Boolean = installedModel ?: { false }
    val downloadingFn: () -> String? = downloadingModelId ?: { null }
    val downloadIdFn: (String) -> Unit = onDownloadModelId ?: {}
    val deleteFn: (String) -> Unit = onDeleteModel ?: {}
    val useFn: (String) -> Unit = onUseModel ?: {}
    val openTrainingFn: () -> Unit = onOpenTraining ?: {}
    return SettingsHostView(
        context, handler, themes, ScreenRenderer(context), modelReady, downloadLine, onDownloadModel,
        sessionLive ?: ALWAYS_LIVE, onSignIn ?: NO_SIGN_IN, serverAddressStatus,
        offeredModels = { rowItemsOf(offeredFn()) },
        installedModel = installedFn,
        heldModelId = { settings.load().modelSize },
        downloadingModelId = downloadingFn,
        onDownloadModelId = downloadIdFn,
        onDeleteModel = deleteFn,
        onUseModel = useFn,
    ).also {
        it.trainingRow = trainingRow
        it.onOpenTraining = openTrainingFn
        it.refresh()
    }
}

/**
 * Builds the history screen as a view for [context].
 *
 * The screen lists what was dictated, newest first, with a copy and a delete action
 * on each row. A deletion can be undone for a short time: the row leaves [history]
 * only when that time has passed, or when the view leaves the window.
 *
 * The colours this screen draws in come from the shared reader [storedTheme], so it
 * stays with the stored choice; its phone's own light or dark mode is resolved there.
 * A mode that reports neither night nor day still counts as light once resolved. The
 * screen reads and deletes only through
 * [history], and copies text only to the system clipboard.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param history the store the app owns, through which every read and delete goes.
 * @param settings the store the app owns, through which the stored theme is read.
 * @param older the older-rows read port for Load more phase two, or null to keep Load more one-phase.
 * @return a view that shows the history and can be put in a layout as it stands.
 */
// The parameter types are written out in full, for the same reason as above.
fun createHistoryView(
    context: android.content.Context,
    history: dev.breaker.dictation.core.port.HistoryStore,
    settings: dev.breaker.dictation.core.port.SettingsStore,
    older: dev.breaker.dictation.core.port.OlderHistory? = null,
): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    val format = LocalizedTimestampFormat(context.resources.configuration.locales[0], ZoneId.systemDefault())
    val work = LateDelayedWork()
    val host = HistoryHostView(context, history, AndroidClipboard(context), format, work, HistoryDispatcher.serial, theme, ScreenRenderer(context), older)
    work.bind(host.scheduler())
    return host
}

/**
 * Builds the How it works screen as a view for [context].
 *
 * The screen's sections and pictures come from the shared source of the information
 * pages, which the website reads too.
 *
 * The colours this screen draws in come from the shared reader [storedTheme], so it
 * stays with the stored choice; its phone's own light or dark mode is resolved there.
 * A mode that reports neither night nor day still counts as light once resolved.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the store the app owns, through which the stored theme is read.
 * @return a view that shows the How it works screen and can be put in a layout
 *   as it stands.
 */
// The parameter types are written out in full, for the same reason as above.
fun createHowItWorksView(
    context: android.content.Context,
    settings: dev.breaker.dictation.core.port.SettingsStore,
): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    return HowItWorksHostView(context, HowItWorksScreen(), theme, ScreenRenderer(context))
}

/**
 * Builds the About screen as a view for [context].
 *
 * The screen draws the About layout that the app and the website share: its words, its order, its
 * buttons and its list of licences come from the shared source of the information pages. The installed
 * version, and the server facts and updater rows the app drives through [AboutControl], stand in its
 * setup card.
 *
 * The colours this screen draws in come from the shared reader [storedTheme], so it
 * stays with the stored choice; its phone's own light or dark mode is resolved there.
 * A mode that reports neither night nor day still counts as light once resolved.
 *
 * @param context the context the views are built with, normally an activity's.
 * @param settings the store the app owns, through which the stored theme is read.
 * @param modelNotices accepted and not drawn: the notice a model's licence asks for is read under the
 *   Open source licenses button, from the shared list of licences.
 * @param versionName the name of the installed build, or null; with a blank name or a null [versionCode] no app version is shown.
 * @param versionCode the code of the installed build, or null; with a null [versionName] no app version is shown.
 * @return a view that shows the About screen and can be put in a layout as it
 *   stands.
 */
// The parameter types are written out in full, for the same reason as above.
fun createAboutView(
    context: android.content.Context,
    settings: dev.breaker.dictation.core.port.SettingsStore,
    modelNotices: List<String>? = null,
    versionName: String? = null,
    versionCode: Long? = null,
): android.view.View {
    val theme = storedTheme(settings, isNightMode(context.resources.configuration.uiMode))
    val notices: List<String> = modelNotices ?: emptyList()
    return AboutHostView(context, AboutScreen(notices, versionName, versionCode), theme, ScreenRenderer(context))
}

/**
 * The server address to store for [text], or null when it is blank or the address rule refuses it.
 *
 * It is the rule of the settings screen's address field, for an address the app holds from somewhere else, so
 * the app never stores one that the field would refuse.
 */
fun acceptServerAddress(text: String): String? {
    return ServerAddressEntry.accepted(text)?.takeIf { it.isNotEmpty() }
}

// What the entry uses when the app gives no session check or no sign-in callback: signed in, and nothing to start.
private val ALWAYS_LIVE: () -> Boolean = { true }
private val NO_SIGN_IN: () -> Unit = {}

/** The rows the settings section starts from: one per offered model, with nothing yet known about the phone; the host fills in whether it is on the phone, in use and downloading. */
internal fun rowItemsOf(offered: List<SpeechModelChoice>): List<ModelRowItem> =
    offered.map { ModelRowItem(id = it.id, label = it.label, rating = it.rating, sizeMb = it.sizeMb, installed = false, inUse = false, line = null, credit = it.credit) }
