package dev.breaker.dictation.ui.screen.training

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode as StoredThemeMode
import dev.breaker.dictation.core.model.TranscriptionSource
import dev.breaker.dictation.ui.TrainingControl
import dev.breaker.dictation.ui.screen.Screen
import dev.breaker.dictation.ui.screen.about.AboutScreen
import dev.breaker.dictation.ui.screen.about.AboutState
import dev.breaker.dictation.ui.screen.history.HistoryNotice
import dev.breaker.dictation.ui.screen.history.HistoryRow
import dev.breaker.dictation.ui.screen.history.HistoryScreen
import dev.breaker.dictation.ui.screen.history.HistoryState
import dev.breaker.dictation.ui.screen.history.LoadMorePhase
import dev.breaker.dictation.ui.screen.history.PAGE_SIZE
import dev.breaker.dictation.ui.screen.home.HomeScreen
import dev.breaker.dictation.ui.screen.home.HomeState
import dev.breaker.dictation.ui.screen.settings.ModelRow
import dev.breaker.dictation.ui.screen.settings.ModelRowItem
import dev.breaker.dictation.ui.screen.settings.Notice
import dev.breaker.dictation.ui.screen.settings.SettingsScreen
import dev.breaker.dictation.ui.testing.NONDEFAULT
import dev.breaker.dictation.ui.theme.ThemeState
import dev.breaker.shared.tokens.ThemeMode as ShownThemeMode

/*
 * The states the training tests render. Every function returns plain state values or the
 * screens rendered from them, so the vocabulary, dump and rule tests read the same trees.
 */

private val CAT_THEME = ThemeState(StoredThemeMode.LIGHT, ShownThemeMode.LIGHT, true)

/** A recording-page state; every argument defaults to the empty page of phrase 1. */
internal fun catRecord(
    phrase: Int = 1,
    stored: Int = 0,
    minimum: Int = 10,
    usual: Int = 15,
    most: Int = 20,
    recording: Boolean = false,
    kept: Boolean = false,
    note: RecordNote = RecordNote.NONE,
    anyStored: Boolean = false,
    canNext: Boolean = false,
): RecordState = RecordState(
    phrase = phrase,
    stored = stored,
    minimum = minimum,
    usual = usual,
    most = most,
    recording = recording,
    kept = kept,
    note = note,
    anyStored = anyStored,
    canNext = canNext,
)

/** A training-page state; every argument defaults to the idle page with both phrases at the minimum. */
internal fun catTrain(
    wakeStored: Int = 10,
    sendStored: Int = 10,
    minimum: Int = 10,
    step: TrainStep = TrainStep.IDLE,
    failure: TrainFailure = TrainFailure.NONE,
    plainHttp: Boolean = false,
    usingTrained: Boolean = false,
    anythingToDelete: Boolean = false,
    confirm: Confirm = Confirm.NONE,
): TrainState = TrainState(
    wakeStored = wakeStored,
    sendStored = sendStored,
    minimum = minimum,
    step = step,
    failure = failure,
    plainHttp = plainHttp,
    usingTrained = usingTrained,
    anythingToDelete = anythingToDelete,
    confirm = confirm,
)

/** The Settings screen for [settings], with the notice, model row, signed-out flag and training row given. */
internal fun catSettings(
    settings: AppSettings?,
    notice: Notice? = null,
    model: ModelRow = ModelRow.READY,
    signedOut: Boolean = false,
    trainingRow: Int = TrainingControl.ROW_HIDDEN,
): Screen = SettingsScreen().render(
    settings = settings,
    theme = CAT_THEME,
    notice = notice,
    model = model,
    signedOut = signedOut,
    trainingRow = trainingRow,
)

/** The recording-page states the structural dump writes, by file name. */
internal fun namedRecordStates(): Map<String, RecordState> = linkedMapOf(
    "idle" to catRecord(),
    "recording" to catRecord(stored = 3, anyStored = true, recording = true),
    "kept" to catRecord(stored = 3, anyStored = true, kept = true),
    "rejected" to catRecord(stored = 3, anyStored = true, note = RecordNote.TOO_SHORT),
)

/** The training-page states the structural dump writes, by file name. */
internal fun namedTrainStates(): Map<String, TrainState> = linkedMapOf(
    "idle-not-enough" to catTrain(wakeStored = 3),
    "idle-enough" to catTrain(usingTrained = true, anythingToDelete = true),
    "running" to catTrain(step = TrainStep.RUNNING, usingTrained = true),
    "failure" to catTrain(failure = TrainFailure.MODEL_REFUSED, plainHttp = true),
    "confirm" to catTrain(usingTrained = true, anythingToDelete = true, confirm = Confirm.EVERYTHING),
)

/** The Settings states the structural dump writes, by file name. */
internal fun namedSettingsStates(): Map<String, Screen> = linkedMapOf(
    "voice-on-row-hidden" to catSettings(NONDEFAULT.copy(wakeListening = true), trainingRow = TrainingControl.ROW_HIDDEN),
    "row-standard-voice-on" to catSettings(NONDEFAULT.copy(wakeListening = true), trainingRow = TrainingControl.ROW_STANDARD),
    "row-trained-voice-off" to catSettings(NONDEFAULT.copy(wakeListening = false), trainingRow = TrainingControl.ROW_TRAINED),
    "signed-out" to catSettings(NONDEFAULT, signedOut = true),
)

/** Recording-page states covering every note, both phrases, the counts and a take running. */
internal fun allRecordStates(): List<RecordState> {
    val states = mutableListOf<RecordState>()
    for (note in RecordNote.entries) {
        states += catRecord(phrase = 1, stored = 3, anyStored = true, note = note)
        states += catRecord(phrase = 2, stored = 10, anyStored = true, canNext = true, kept = true, note = note)
        states += catRecord(stored = 0, recording = true, note = note)
    }
    for (stored in listOf(0, 3, 10, 15, 20)) {
        states += catRecord(stored = stored, anyStored = stored > 0, canNext = stored >= 10)
    }
    states += catRecord(stored = 3, anyStored = true, kept = true)
    return states
}

/** Training-page states covering every step, every failure with both plain-http values, and every confirmation. */
internal fun allTrainStates(): List<TrainState> {
    val states = mutableListOf<TrainState>()
    for (step in TrainStep.entries) {
        for (failure in TrainFailure.entries) {
            states += catTrain(step = step, failure = failure, usingTrained = step == TrainStep.IDLE, anythingToDelete = true)
            states += catTrain(step = step, failure = failure, plainHttp = true, usingTrained = true)
        }
    }
    for (confirm in Confirm.entries) {
        states += catTrain(usingTrained = true, anythingToDelete = true, confirm = confirm)
    }
    states += catTrain(wakeStored = 3)
    states += catTrain(sendStored = 3, plainHttp = true)
    states += catTrain(anythingToDelete = true, usingTrained = true)
    return states
}

/** Settings states: the four named ones, every notice, an unread read, a model row each way and a signed-out row. */
internal fun allSettingsStates(): List<Screen> {
    val states = mutableListOf<Screen>()
    states += namedSettingsStates().values
    states += Notice.entries.map { catSettings(NONDEFAULT, notice = it) }
    states += catSettings(null)
    states += catSettings(null, notice = Notice.COULD_NOT_READ)
    states += catSettings(NONDEFAULT, model = ModelRow(ready = false, line = "Downloading now."))
    states += catSettings(NONDEFAULT, model = ModelRow(ready = true, line = null, rows = listOf(modelItem(installed = true, inUse = true))))
    states += catSettings(NONDEFAULT, model = ModelRow(ready = true, line = null, rows = listOf(modelItem(installed = true, inUse = false))))
    states += catSettings(NONDEFAULT, signedOut = true, trainingRow = TrainingControl.ROW_TRAINED)
    return states
}

private fun modelItem(installed: Boolean, inUse: Boolean): ModelRowItem = ModelRowItem(
    id = "medium",
    label = "Medium",
    rating = 3,
    sizeMb = 500,
    installed = installed,
    inUse = inUse,
    line = null,
)

/** Home-screen states: the plain page, the sign-out confirmation open and closed, the menu, and a page with a transcript. */
internal fun allHomeStates(): List<Screen> {
    val home = HomeScreen()
    return listOf(
        HomeState(),
        HomeState(confirmSignOut = true),
        HomeState(menuOpen = true),
        HomeState(menuOpen = true, sessionLive = false),
        HomeState(
            switchOn = true,
            modelReady = true,
            lastDictationAt = 1L,
            lastTranscript = "words",
            transcriptTime = "10:00",
            opened = true,
            notice = "n",
            line = "l",
        ),
        HomeState(sessionLive = false, confirmSignOut = true),
    ).map { home.render(it) }
}

/** History-screen states: the empty list, a row, a row with an open undo window, a failed read, and every notice. */
internal fun allHistoryStates(): List<Screen> {
    val screen = HistoryScreen()
    val row = HistoryRow("a", "TIME-a", TranscriptionSource.LOCAL, "words a")
    val plain = HistoryState(rows = listOf(row), pending = emptySet(), shown = PAGE_SIZE, fullPage = false)
    val empty = HistoryState(rows = emptyList(), pending = emptySet(), shown = PAGE_SIZE, fullPage = false)
    val states = listOf(
        screen.render(empty, null),
        screen.render(plain, null),
        screen.render(plain.copy(pending = setOf("a"), opened = setOf("a")), null),
        screen.render(plain.copy(listFailed = true, fullPage = true, serverOfferAllowed = true, serverPhase = LoadMorePhase.SERVER), null),
    )
    return states + HistoryNotice.entries.map { screen.render(plain, it) }
}

/** About-screen states: the plain page, a model notice, and each flag the screen draws a row or sentence for. */
internal fun allAboutStates(): List<Screen> = listOf(
    AboutScreen().render(AboutState()),
    AboutScreen(listOf("A model notice.")).render(AboutState(admin = true)),
    AboutScreen().render(AboutState(admin = true, updateAvailable = true, installReady = true)),
    AboutScreen().render(AboutState(admin = true, checking = true)),
    AboutScreen().render(AboutState(admin = true, installing = true)),
    AboutScreen().render(AboutState(admin = true, failed = true)),
    AboutScreen().render(AboutState(admin = true, upToDate = true)),
    AboutScreen().render(AboutState(admin = true, updateAvailable = true, installRefused = true)),
)

/** Every state of the four existing screens: Settings, Home, History and About. */
internal fun existingScreenStates(): List<Screen> =
    allSettingsStates() + allHomeStates() + allHistoryStates() + allAboutStates()

/** The Settings and Home states only: the two screens the training screens are read against for slots and spaces. */
internal fun settingsAndHomeStates(): List<Screen> = allSettingsStates() + allHomeStates()

/** Every training screen in every state of [allRecordStates] and [allTrainStates]. */
internal fun allTrainingScreens(): List<Screen> =
    allRecordStates().map { TrainingRecordScreen().render(it) } + allTrainStates().map { TrainingTrainScreen().render(it) }

/** The looks the existing screens use, read from every state of [existingScreenStates]. */
internal fun existingVocabulary(): ScreenVocabulary =
    existingScreenStates().map { vocabularyOf(it) }.reduce { a, b -> a.union(b) }

/** The looks Settings and Home use, read from every state of [settingsAndHomeStates]. */
internal fun settingsAndHomeVocabulary(): ScreenVocabulary =
    settingsAndHomeStates().map { vocabularyOf(it) }.reduce { a, b -> a.union(b) }
