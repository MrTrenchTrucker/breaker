package dev.breaker.dictation.ui.gate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * Thirty declarations, offered on purpose.
 *
 * This module hands an app twelve views, two switches to implement, ten controls, two rows, three types and the
 * rule for a server address, and nothing else: the app owns the activity, the manifest entry, the settings store
 * and what turns Breaker on, so everything else is an implementation detail a later change may rename. Every
 * other top level declaration carries `internal` or `private`, and each of the thirty has a fixed shape.
 *
 * A declaration is read as top level when it starts in the first column, so a
 * name inside a body is not offered. How a declaration is read out of a file
 * is settled once, in GateScan.kt.
 */

/** The first file allowed to offer the view builders. */
private const val ENTRY_FILE = "SettingsEntry.kt"

/** The second file allowed to offer a view builder. */
private const val HOME_ENTRY_FILE = "HomeEntry.kt"

/** The file of the switch interface, which is offered too. */
private const val SWITCH_FILE = "BreakerSwitch.kt"

/** The file of the model-step control, which is offered too. */
private const val MODEL_CONTROL_FILE = "ModelStepControl.kt"

/** The file of the download control, which is offered too. */
private const val DOWNLOAD_CONTROL_FILE = "DownloadControl.kt"

/** The auth entry file, offering two declarations together: the view builder and its control interface. */
private const val AUTH_ENTRY_FILE = "AuthEntry.kt"

/**
 * The file of the server address status type. It is offered because the app owns the probe and
 * hands its answer to this module through `createSettingsView`, so the type has to be visible
 * across the module boundary. Its name is the only declaration that file offers.
 */
private const val SERVER_ADDRESS_STATUS_FILE = "screen/settings/ServerAddressStatusLine.kt"

/** The status type, as written in its file. */
private const val SETTLED_SERVER_ADDRESS_STATUS = "sealed class ServerAddressStatus"

/** The file of the About control, which is offered too. */
private const val ABOUT_CONTROL_FILE = "AboutControl.kt"

/** The About control, as written in its file. */
private const val SETTLED_ABOUT_CONTROL = "interface AboutControl"

/** The file of the offered speech model row, which the app passes in to the entries. */
private const val SPEECH_MODEL_CHOICE_FILE = "SpeechModelChoice.kt"

/** The offered speech model row, as written in its file. */
private const val SETTLED_SPEECH_MODEL_CHOICE = "data class SpeechModelChoice(val id: String, val label: String, val rating: Int, val sizeMb: Int, val credit: String? = null)"

/** The file of the training view entry, which is offered too: the view builder and its control interface. */
private const val TRAINING_ENTRY_FILE = "TrainingEntry.kt"

/** The file of the change password entry, which is offered too: the view builder and its control interface. */
private const val CHANGE_PASSWORD_ENTRY_FILE = "ChangePasswordEntry.kt"

/** The change password view builder, as written in its file. */
private const val SETTLED_CHANGE_PASSWORD_VIEW =
    "fun createChangePasswordView(context: android.content.Context, " +
        "settings: SettingsStore, " +
        "onSubmit: (current: CharArray, replacement: CharArray) -> Unit): android.view.View"

/** The change password control interface, as written in its file. */
private const val SETTLED_CHANGE_PASSWORD_CONTROL = "interface ChangePasswordControl"

/** The file of the change password row, which is offered too. */
private const val CHANGE_PASSWORD_ROW_FILE = "ChangePasswordRow.kt"

/** The change password row, as written in its file. */
private const val SETTLED_CHANGE_PASSWORD_ROW = "interface ChangePasswordRow"

/** The file of the complete a reset entry, which is offered too: the view builder and its control interface. */
private const val COMPLETE_RESET_ENTRY_FILE = "CompleteResetEntry.kt"

/** The complete a reset view builder, as written in its file. */
private const val SETTLED_COMPLETE_RESET_VIEW =
    "fun createCompleteResetView(context: android.content.Context, " +
        "settings: dev.breaker.dictation.core.port.SettingsStore, " +
        "onSubmit: (username: String, resetCode: CharArray, replacement: CharArray) -> Unit): android.view.View"

/** The complete a reset control interface, as written in its file. */
private const val SETTLED_COMPLETE_RESET_CONTROL = "interface CompleteResetControl"

/** The file of the complete a reset switch, which is offered too. */
private const val COMPLETE_RESET_SWITCH_FILE = "CompleteResetSwitch.kt"

/** The complete a reset switch interface, as written in its file. */
private const val SETTLED_COMPLETE_RESET_SWITCH = "interface CompleteResetSwitch"

/** The training view builder, as written in its file. */
private const val SETTLED_TRAINING_VIEW =
    "fun createTrainingView(context: android.content.Context, " +
        "settings: dev.breaker.dictation.core.port.SettingsStore, " +
        "micView: android.view.View, doneMark: android.view.View, usableHeightDp: Float, " +
        "onShownMode: (dev.breaker.shared.tokens.ThemeMode) -> Unit): android.view.View"

/** The training control interface, as written in its file. */
private const val SETTLED_TRAINING_CONTROL = "interface TrainingControl"

/** The first declaration allowed to be offered. */
private const val ENTRY_FUNCTION = "createSettingsView"

/**
 * The entry shape, parameter types in full: an entry that takes `Any` or
 * returns something other than a view must compare unequal. The brace is
 * left off.
 */
private const val SETTLED_ENTRY =
    "fun createSettingsView(context: android.content.Context, " +
        "settings: dev.breaker.dictation.core.port.SettingsStore, " +
        "modelReady: () -> Boolean, downloadLine: () -> String?, " +
        "onDownloadModel: () -> Unit, onThemeChanged: (() -> Unit)? = null, " +
        "sessionLive: (() -> Boolean)? = null, onSignIn: (() -> Unit)? = null, " +
        "serverAddressStatus: (() -> dev.breaker.dictation.ui.screen.settings.ServerAddressStatus)? = null, " +
        "offeredModels: (() -> List<dev.breaker.dictation.ui.SpeechModelChoice>)? = null, " +
        "installedModel: ((String) -> Boolean)? = null, downloadingModelId: (() -> String?)? = null, " +
        "onDownloadModelId: ((String) -> Unit)? = null, onDeleteModel: ((String) -> Unit)? = null, " +
        "onUseModel: ((String) -> Unit)? = null, trainingRow: (() -> Int)? = null, " +
        "onOpenTraining: (() -> Unit)? = null): android.view.View"

private const val SETTLED_HISTORY = "fun createHistoryView(context: android.content.Context, " +
    "history: dev.breaker.dictation.core.port.HistoryStore, settings: dev.breaker.dictation.core.port.SettingsStore, older: dev.breaker.dictation.core.port.OlderHistory? = null): android.view.View"
private const val SETTLED_HOW_IT_WORKS = "fun createHowItWorksView(context: android.content.Context, " +
    "settings: dev.breaker.dictation.core.port.SettingsStore): android.view.View"
private const val SETTLED_ABOUT = "fun createAboutView(context: android.content.Context, " +
    "settings: dev.breaker.dictation.core.port.SettingsStore, modelNotices: List<String>? = null, " +
    "versionName: String? = null, versionCode: Long? = null): android.view.View"
private const val SETTLED_SWITCH = "interface BreakerSwitch"
private const val SETTLED_MODEL_CONTROL = "interface ModelStepControl : DownloadControl"
private const val SETTLED_DOWNLOAD_CONTROL = "interface DownloadControl"

/** The home entry, as written in its file. */
private const val SETTLED_HOME = "fun createHomeView(context: android.content.Context, " +
    "switch: BreakerSwitch, " +
    "modelReady: () -> Boolean, " +
    "lastDictationAt: () -> Long?, " +
    "lastTranscript: () -> String?, " +
    "transcriptTime: () -> String?, " +
    "onCopy: (String) -> Unit, " +
    "onHistory: () -> Unit, " +
    "onHowItWorks: () -> Unit, " +
    "onAbout: () -> Unit, " +
    "onSettings: () -> Unit, " +
    "onTap: () -> Unit, " +
    "settings: dev.breaker.dictation.core.port.SettingsStore, " +
    "micView: android.view.View, " +
    "usableHeightDp: Float, " +
    "onShownMode: (dev.breaker.shared.tokens.ThemeMode) -> Unit, " +
    "sessionLive: () -> Boolean, " +
    "onSignIn: () -> Unit, " +
    "onSignOut: () -> Unit, accountStored: () -> Boolean, unownedTakes: () -> Int?, serverAddress: () -> String, waitingTakes: () -> Int, refusedTakes: () -> Int, recordingKept: () -> Boolean): android.view.View"

/** The home control, as written in its file. */
private const val SETTLED_HOME_CONTROL = "interface HomeControl"

/** The auth entry builder, as written in its file. */
private const val SETTLED_AUTH_VIEW =
    "fun createAuthView(context: android.content.Context, " +
        "settings: dev.breaker.dictation.core.port.SettingsStore, " +
        "onSubmit: (username: String, password: CharArray, register: Boolean) -> Unit): android.view.View"

/** The auth control interface, as written in its file. */
private const val SETTLED_AUTH_CONTROL = "interface AuthControl"

/** The sign-in start view builder, as written in its file. */
private const val SETTLED_SIGN_IN_VIEW =
    "fun createSignInStartView(context: android.content.Context, " +
        "settings: dev.breaker.dictation.core.port.SettingsStore, " +
        "serverUrl: () -> String, onStart: () -> Unit, onCancel: () -> Unit, sessionLive: () -> Boolean): android.view.View"

/** The sign-in start control interface, as written in its file. */
private const val SETTLED_SIGN_IN_CONTROL = "interface SignInStartControl"
private const val DEVICES_ENTRY_FILE = "DevicesEntry.kt"
private const val SETTLED_DEVICES_VIEW = "fun createDevicesView(context: android.content.Context, settings: dev.breaker.dictation.core.port.SettingsStore, onSignOut: (id: Long) -> Unit, onSignOutOthers: () -> Unit): android.view.View"
private const val SETTLED_DEVICES_CONTROL = "interface DevicesControl"
/** The device item as written in its file: the created text is its last parameter and defaults to null. */
private const val SETTLED_DEVICE_ITEM = "data class DeviceItem(val id: Long, val name: String?, val lastSeenText: String, val thisPhone: Boolean, val createdText: String? = null)"
private const val DEVICES_ROW_FILE = "DevicesRow.kt"
private const val SETTLED_DEVICES_ROW = "interface DevicesRow"
/** Each offered file with the one shape it offers: nothing more, nothing less, nothing elsewhere. */
private val SETTLED_SURFACE = setOf(
    ENTRY_FILE to SETTLED_ENTRY, ENTRY_FILE to SETTLED_HISTORY,
    ENTRY_FILE to SETTLED_HOW_IT_WORKS, ENTRY_FILE to SETTLED_ABOUT,
    ENTRY_FILE to "fun acceptServerAddress(text: String): String?",
    HOME_ENTRY_FILE to SETTLED_HOME, HOME_ENTRY_FILE to SETTLED_HOME_CONTROL,
    SWITCH_FILE to SETTLED_SWITCH, MODEL_CONTROL_FILE to SETTLED_MODEL_CONTROL, DOWNLOAD_CONTROL_FILE to SETTLED_DOWNLOAD_CONTROL, FIRST_RUN_FILE to SETTLED_FIRST_RUN,
    AUTH_ENTRY_FILE to SETTLED_AUTH_VIEW, AUTH_ENTRY_FILE to SETTLED_AUTH_CONTROL,
    AUTH_ENTRY_FILE to SETTLED_SIGN_IN_VIEW, AUTH_ENTRY_FILE to SETTLED_SIGN_IN_CONTROL,
    SERVER_ADDRESS_STATUS_FILE to SETTLED_SERVER_ADDRESS_STATUS,
    ABOUT_CONTROL_FILE to SETTLED_ABOUT_CONTROL,
    SPEECH_MODEL_CHOICE_FILE to SETTLED_SPEECH_MODEL_CHOICE,
    TRAINING_ENTRY_FILE to SETTLED_TRAINING_VIEW, TRAINING_ENTRY_FILE to SETTLED_TRAINING_CONTROL,
    CHANGE_PASSWORD_ENTRY_FILE to SETTLED_CHANGE_PASSWORD_VIEW, CHANGE_PASSWORD_ENTRY_FILE to SETTLED_CHANGE_PASSWORD_CONTROL,
    CHANGE_PASSWORD_ROW_FILE to SETTLED_CHANGE_PASSWORD_ROW,
    COMPLETE_RESET_ENTRY_FILE to SETTLED_COMPLETE_RESET_VIEW, COMPLETE_RESET_ENTRY_FILE to SETTLED_COMPLETE_RESET_CONTROL,
    COMPLETE_RESET_SWITCH_FILE to SETTLED_COMPLETE_RESET_SWITCH,
    DEVICES_ENTRY_FILE to SETTLED_DEVICES_VIEW, DEVICES_ENTRY_FILE to SETTLED_DEVICES_CONTROL, DEVICES_ENTRY_FILE to SETTLED_DEVICE_ITEM, DEVICES_ROW_FILE to SETTLED_DEVICES_ROW,
)

/** Compares the offered shapes with the settled ones; the device item is pinned at SETTLED_DEVICE_ITEM above. */
private fun isSettled(offered: List<Pair<String, String>>): Boolean =
    offered.size == SETTLED_SURFACE.size && offered.map { (path, text) -> path to shaped(text) }.toSet() == SETTLED_SURFACE
/** The declarations this module offers to an app. */
private val OFFERED: List<Pair<String, String>> = MAIN_SOURCES.flatMap { (path, text) ->
    offeredIn(text).map { declaration -> path to declaration }
}

/**
 * Nothing is offered but the twelve view builders, the two switch interfaces, the ten controls, the two rows, the three types and
 * the address rule, and each is the shape the app was promised.
 */
class PublicSurfaceGateTest {
    @Test
    fun `the entry functions, the switch and the model control are the only declarations offered`() {
        assertEquals(
            "declarations offered outside $ENTRY_FILE, $FIRST_RUN_FILE, $HOME_ENTRY_FILE, $SWITCH_FILE, $MODEL_CONTROL_FILE and $DOWNLOAD_CONTROL_FILE: $OFFERED",
            setOf(ENTRY_FILE, FIRST_RUN_FILE, HOME_ENTRY_FILE, SWITCH_FILE, MODEL_CONTROL_FILE, DOWNLOAD_CONTROL_FILE, AUTH_ENTRY_FILE, SERVER_ADDRESS_STATUS_FILE, ABOUT_CONTROL_FILE, SPEECH_MODEL_CHOICE_FILE, TRAINING_ENTRY_FILE, CHANGE_PASSWORD_ENTRY_FILE, CHANGE_PASSWORD_ROW_FILE, COMPLETE_RESET_ENTRY_FILE, COMPLETE_RESET_SWITCH_FILE, DEVICES_ENTRY_FILE, DEVICES_ROW_FILE),
            OFFERED.map { it.first }.toSet(),
        )
        assertEquals("declarations offered: $OFFERED", 30, OFFERED.size)
    }

    @Test
    fun `the offered declarations have the settled shapes, with their parameter types in full`() {
        assertEquals("offered: $OFFERED", SETTLED_SURFACE, OFFERED.map { (path, text) -> path to shaped(text) }.toSet())
    }

    @Test
    fun `an extra declaration, a changed shape and a declaration in the wrong file are caught`() {
        assertTrue("the real surface must pass its own check", isSettled(OFFERED))
        assertTrue("an eleventh offered declaration passed", !isSettled(OFFERED + (ENTRY_FILE to "fun createThirdView(): android.view.View")))
        assertTrue("a missing declaration passed", !isSettled(OFFERED.drop(1)))
        assertTrue("a weakened parameter passed", !isSettled(OFFERED.map { (p, d) -> p to d.replace("switch: BreakerSwitch", "switch: Any") }))
        assertTrue("a renamed interface passed", !isSettled(OFFERED.map { (p, d) -> p to d.replace("interface BreakerSwitch", "interface BreakerToggle") }))
        assertTrue("the interface offered from the entry file passed", !isSettled(OFFERED.map { (p, d) -> (if (p == SWITCH_FILE) ENTRY_FILE else p) to d }))
    }

    @Test
    fun `the module really does declare a top level function in each entry file`() {
        val entry = mainSourceOf(ENTRY_FILE)
        assertTrue(
            "the entry file does not declare $ENTRY_FUNCTION at all",
            entry.lines().any { it.startsWith("fun $ENTRY_FUNCTION(") },
        )
        assertTrue(
            "the entry functions or the switch interface are not declared and offered, so this gate would pass on an empty module",
            offeredIn(entry).isNotEmpty() && entry.lines().any { it.startsWith("fun createHistoryView(") } &&
                mainSourceOf(SWITCH_FILE).lines().any { it.startsWith("interface BreakerSwitch") },
        )
        val homeEntry = mainSourceOf(HOME_ENTRY_FILE)
        assertTrue(
            "the home entry file does not declare createHomeView at all",
            homeEntry.lines().any { it.startsWith("fun createHomeView(") },
        )
        assertTrue(
            "the home entry does not offer createHomeView, so this rule would pass on an empty home module",
            offeredIn(homeEntry).any { it.startsWith("fun createHomeView(") },
        )
    }

    @Test
    fun `every other file marks its declarations internal or private`() {
        val marked = MAIN_SOURCES
            .filter { (path, _) -> path != ENTRY_FILE && path != HOME_ENTRY_FILE && path != FIRST_RUN_FILE && path != SWITCH_FILE && path != MODEL_CONTROL_FILE && path != DOWNLOAD_CONTROL_FILE && path != AUTH_ENTRY_FILE && path != SERVER_ADDRESS_STATUS_FILE && path != ABOUT_CONTROL_FILE && path != SPEECH_MODEL_CHOICE_FILE && path != TRAINING_ENTRY_FILE && path != CHANGE_PASSWORD_ENTRY_FILE && path != CHANGE_PASSWORD_ROW_FILE && path != COMPLETE_RESET_ENTRY_FILE && path != COMPLETE_RESET_SWITCH_FILE && path != DEVICES_ENTRY_FILE && path != DEVICES_ROW_FILE }
            .flatMap { (path, text) -> topLevelDeclarationsIn(text).map { path to it } }
        assertTrue("no other file in the module declares anything at the top level", marked.isNotEmpty())
        val unmarked = marked.filterNot { (_, declaration) ->
            declaration.startsWith("internal ") || declaration.startsWith("private ")
        }
        assertEquals("top level declarations with no visibility: $unmarked", emptyList<Pair<String, String>>(), unmarked)
    }

    @Test
    fun `the offered list is read from the module, not from a list written here`() {
        assertTrue("no source was read, so the gate checked nothing", MAIN_SOURCES.size >= 10)
        assertTrue(
            "the entry file is not among the sources this gate read",
            MAIN_SOURCES.any { (path, _) -> path == ENTRY_FILE },
        )
        assertTrue(
            "the home entry file is not among the sources this rule read",
            MAIN_SOURCES.any { (path, _) -> path == HOME_ENTRY_FILE },
        )
        assertEquals(
            "the gate found the same declaration twice",
            OFFERED.size,
            OFFERED.distinct().size,
        )
    }
}
