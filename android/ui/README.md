# Ui — README

Screens: home, history, settings, how it works, about, auth, sign-in start, and the first-run
flow for the permissions Breaker needs.

## What it does now

Seven screens are built (home, history, settings, how it works, about, auth and sign-in start), and a first-run flow runs first on a phone with no speech model.

**Home.** The launcher opens on this screen, after the first-run flow on a phone with no speech model: an on/off card with the switch, the speech model row (Ready, or "Not downloaded"), the server row ("Not available") and the last dictation; a big mic that says "Tap to talk"; the last transcript with a Copy button, which is drawn only while there is a transcript; and a menu with History, Settings, How it works and About (and Sign out while a session is live). History and Settings open their screens through the app. How it works and About open their own screens through the app. The big mic is the overlay module's ScreenMic, which the app builds and this screen places in a slot 75 to 112.5 dp tall (`HomeGeometry.slotHeightDp`), centred; its labels (Tap to talk, Cancel, Done) come from `HomeControl` only. A tap on the big mic starts a take (or answers why it cannot); while it records, X is meant to cancel and the check or a second tap on the mic to finish (on the phone the X and the check do not answer yet, see Open defects); the take's line shows below the last transcript. Each redraw takes the mic out of its old parent before adding it again.

**Signed out (ADR-033).** Settings draws a quiet notice and a Sign in action while there is no live session, from the reader the app passes in; the tap reports its request to the app, which answers it. Home no longer draws the block. While a session is live, the menu carries a Sign out action that asks "Sign out of this phone?" and, once confirmed, reports it to the app. This module opens no sign-in screen by itself and nothing here blocks dictation, history or settings. The auth screen's view and model are built (`screen/auth/` and its entry `AuthEntry.kt`), and the app builds and opens it. The screen has a user name box (at most 64 characters) and a masked password box that the user types in, the register/login face, the busy, refused and weak-warning line and the submit control. A password that is too short is refused with a sentence and no callback; otherwise the submit gives the app the typed user name, the password and the chosen face. The app's own refusal reaches the screen through `AuthControl.refused`, which shows the line the app carries on the refused state. None of this has been run on a device. Built 2026-11-18: the Create account face gets one optional install-code field, and a closed-registration 403 shows the line "Registration is closed." on the same refused line.

**Settings.** The appearance choice (System, Light or Dark), the routing mode, the switches (the preload, the formatting and Voice control), the wake-gesture choice (a three-cell row), the model
row with its download button (shown while the model is not on the phone), and the server address, a real text
box pre-filled with the stored address. The box is checked and saved when the person presses Done or leaves
the box, by a small rule: https or http, a host, an optional port, an optional path, and no user name, query,
fragment or IPv6 literal, at most 2000 characters. An empty box clears the address. A refused address changes
nothing and shows one fixed message. While no server is set, the box is empty and shows "(not set)" in the
muted colour. A redraw while the person types discards the text not yet saved. Every change is written through
the settings store the app passes in.

**History.** The transcriptions, newest first, from the history store the app passes in. Each row shows a mono timestamp in the phone's own short date and time, a source tag (phone or server) in a small outlined pill, the text, and Copy, Show all or Hide, and Delete buttons, which take the compact width (a 93.33 dp floor, so the three fit a 360 dp phone inside the card). A text that takes more than 6 lines at the card width is cut to 6 lines with an ellipsis; Show all opens the whole text and Hide folds it back. Copy puts the text on the clipboard, marked as sensitive, and always copies the whole text, even when the row is folded. Delete does not delete at once: the row is replaced by a "Deleted." line with an Undo button for 5 seconds. Only when that time ends is the transcription removed from the store. Undo brings the row back and the store is not touched. The list opens with 50 rows; Load more adds 50, up to 300. When a local read comes back short (the local list is exhausted) and the server port is offered, Load more asks the server for older rows, up to 300 server rows per visit; each server row is shown for the visit only and is never stored. The list is read off the main thread, and a screen that closes still carries out the deletes waiting. If the app closes the screen, or the screen is rotated, a delete still waiting is carried out once, right after, on the serial dispatcher. If the store refuses that delete, nothing is said and the row stays in the store. If the app is killed during the 5 seconds, nothing is deleted. A screen result that arrives after the view has closed is dropped, and a failed read's sentence is not lost: it is shown with the next result. Delete All, search, long-press delete are not built; the route into this screen is built in the app.

**First run.** On a phone with no speech model the app shows this flow first: a welcome page, the five permission pages (microphone, overlay, notifications, accessibility and the keyboard tile), then the model download page with a bar, the percent and the megabytes. The flow ends when the model is on the phone. Each permission page has its step mark, numbered 1 to 5. The missing list on the keyboard tile page, the last permission page, says what is still to be given. The pictures are fixed PNG files.

**Controls kit.** The shared look for the screens, internal to this module: the main button (a raised face
with a lit top line and a darker lip; pushed down with no lip while pressed; flat and muted while disabled),
the neutral Cancel button and the outlined button (both go flat and muted while disabled, the same as the main
button), the red Delete button and the full-width button (both are main buttons, so they go flat the same way
while disabled), the switch (its track is 48 by 80/3 dp, the art's 72 by 40 px at 1.5 px per dp), the Ready,
Phone only and Failed badges, the text field (a drawn look only: it takes no typing; its words can be drawn
muted, with the fill and the outline unchanged, and the art is silent about a muted field, so the muted colour
is the smallest look from the theme's own tokens) and the slanted step marks. Every colour comes from the
theme. The buttons on the History entry rows take a compact width: its floor is 93.33 dp (the 140 px of the
History mock-up), the kit default stays 113.33 dp, a long label still grows its button, and no colour is
added. The kit is drawn by the history screen (its Load more, Copy, Show all or Hide, Delete and Undo
buttons), by the settings screen (the selected cell of its theme and routing rows, its switch rows, its server
address box, a real text input that paints the kit's own field look, and its model download button) and by the
first-run flow (its full-width permission and download buttons, its Next button, its step marks and its
download bar); and the Ready, Phone only and Failed badges are drawn by no screen (the Settings model row
draws its READY badge as a plain node). The geometry and the colours are plain Kotlin with JVM tests
(`ui/controls/`); the views in `ui/render/controls/` only draw what that code returns.

**Speech training.** The training screens (`screen/training/`, opened from Settings through the app) have two pages. The recording page shows the phrase, how many recordings it has, and the mic: the app's own mic view, placed in the Home mic slot with the Home mic art (X cancels, the check stops). It draws no level pulse. The training page shows the counts, the training steps and the failure lines, and the actions that confirm a delete or a switch to the standard phrases. The recording page's mic placement (`placeMicSlot` in `render/MicSlot.kt`) is a copy of Home's `attachMicSlot` (in `render/HomeHostView.kt`); one shared function is a follow-up. Accessibility words: Try again says 'Record this phrase again', Keep says 'Keep this recording' and Delete last says 'Delete the last recording' (`Action.description`); the mic view says 'Record the phrase' and 'Stop recording', and its cancel is `HomeControl`'s 'Cancel'; `BackArrow.description` says 'Back'. The progress line (`TrainingTexts.progressLine`, for example '3 of 15 recorded') is plain visible text with no accessibility description of its own, and it does not name the phrase.

**Layout.** A screen is a tree of nodes (`screen/Screen.kt`) that the renderer draws. Every distance is a spacing name, XS 4, S 8, M 12, L 16 and XL 32 dp from the ui-tokens scale, and the renderer reads each name by its own name. The title bar (`screen/TitleBar.kt`) opens Settings and History; Home has the menu icon and the logo word instead. Rules and stripes run the full width through the one padding place, the host's padding: the app pads the screen root by the system bars, the display cutout and the 16 dp gutter, and no screen adds its own outer padding. The Settings view follows a theme change as a whole. Stock Android widgets are named only in the render layer and in the host files, and the settings column and the page scroller are the two containers the rule allows by name. Back closes an open Home menu, through the same close as the dim.

**Open defects (phone test of APK 8).** Home: while recording, holding the X or check let the page scroll take the press on a Home that did not fit one screen; cause found and fixed in code by PR #608 and PR #610 (2026-11-13), not yet tried on a phone build that includes them. Settings: drawn in a narrower band than Home; every screen must use the one 16 dp gutter, applied once. Fixed in main, emulator-proven and not yet seen on the project owner's phone: the History stretch (a few rows stretched the first card and hid the others); the separator and spacer are now platform `Space` views, and every card shows, folded to 6 lines, with its own Show all / Hide only when its text is longer. Rule for the render layer: every View measures itself, and a View re-added on a redraw is detached first (see the card).

## Public declarations

The module offers exactly nineteen, all in eleven files (SpeechModelChoice is the new one; built, unit-tested, not tried on a phone):

- `createHomeView(context, switch, modelReady, lastDictationAt, lastTranscript, transcriptTime, onCopy, onHistory, onHowItWorks, onAbout, onSettings, onTap, settings, micView, usableHeightDp, onShownMode, sessionLive, onSignIn, onSignOut)` builds the home view. It reads the stored theme through `settings` when the view is built. It hands the mode it resolved back through `onShownMode` as the view is built, so the app paints the mic it placed here with the same mode the page drew with instead of reading the phone's own mode again. The app passes the switch, the answers for the model, the last dictation and the last transcript, the phone's time for the transcript, the copy request, the four screen requests (history, how it works, about and settings), the request for a take from the big mic, the hand-back of the mode the page drew with, the reader that says whether a session is live, and the answers to the Sign in and Sign out taps; every fact is read again on each drawing.
- `createSettingsView(context, settings, modelReady, downloadLine, onDownloadModel, onThemeChanged, sessionLive, onSignIn)` builds the settings view. The last three are optional (null by default): `onThemeChanged` is called after each saved theme change, `sessionLive` says whether the session is live, and `onSignIn` is called when the signed-out block's Sign in is tapped. It draws live through the theme controller, not the stored-theme reader.
- `createFirstRunView(context, accessibilityServiceComponent, modelReady, downloadLine, modelDownloadMb, onDownloadModel, settings, onFinished)` builds the first-run view described above. `onFinished` is called once, when the model is on the phone on the download page. `modelReady`, `downloadLine` and `onDownloadModel` mean the same as for the settings view, and `modelDownloadMb` gives the download size in decimal megabytes. The phone's light or dark mode is read once from `context`, and the stored theme is read through `settings` when the view is built.
- `createHowItWorksView(context, settings)` builds the How it works view. The screen reuses the welcome headings and whys from the first-run pages. It reads the stored theme through `settings` when the view is built.
- `createAboutView(context, settings, modelNotices)` builds the About view. The screen shows what Breaker does, the license, then one line for each model notice it is given, in order; `modelNotices` is optional and null by default, and with none no notice line is shown. No version line unless one already exists on main. It reads the stored theme through `settings` when the view is built.
- `createHistoryView(context, history, settings, older)` builds the history view. `history` is the core `HistoryStore` port; `list(limit)` and `delete(id)` are the only local calls, and `older(bound)` and `older.delete(id)` are the only server calls, each on the serial queue. `older` defaults to null and keeps today's one-phase behaviour. Load more has a second phase: when the local list is exhausted (a read that comes back short) and the app offers `older`, the button stays and a press asks the server for the page older than the oldest row on screen; the local 300 cap ends the list instead. At most 300 server rows are shown in a visit, and a server row is shown for the visit only and is never stored. It reads the stored theme through `settings` when the view is built.
- `createTrainingView(context, settings, micView, usableHeightDp, onShownMode)` builds the speech-training view, which answers `TrainingControl`. The app passes the shared store, its mic view (placed in the recording page's mic slot), the usable height in dp, and `onShownMode`, which is handed the mode the view draws in once when it is built.
- `TrainingControl` is the interface the training view answers: `bind(onAction)` holds the one callback every accepted tap goes to, `showRecord(facts)` and `showTrain(facts)` draw a page for plain facts, and `refresh()` draws the page last shown again.
- `BreakerSwitch` is the interface the app implements: `isOn()`, `switchOn()` and `switchOff()`. `switchOn()` answers `BreakerSwitch.Result`, which is nested in the interface: `On`, `AlreadyOn` or `Refused(sentence)`. The sentence is shown to the user as the app wrote it.
- `DownloadControl` is the interface a view answers to the app for the model download: `refresh()` re-reads the model providers and draws the screen again, `focusDownload(): Boolean` puts focus on the model step's download button, and three download calls with empty defaults (`downloadProgress`, `downloadChecking`, `downloadStopped`). The app casts the settings view and the first-run view to it.
- `ModelStepControl` extends `DownloadControl`; the interface the first-run view answers for its switch notice. Adds `showSwitchRefused(sentence)`: draws a switch-on that the app refused as the notice. The app casts the first-run view to it.
- `SpeechModelChoice` is a public data class (id, label, rating, sizeMb) for each offered speech model. The app passes the offered models into `createSettingsView` and `createFirstRunView`, and leaves out a model with no label or rating. Built, unit-tested, not tried on a phone.

- `HomeControl` is the interface the home view answers: `showLine(line)` shows the line below the last-transcript box (nothing for null), and `showRecording(recording)` shows the recording look on the big mic. `refresh()` re-reads the app's facts and draws the screen again. The app casts the view from `createHomeView` to it.
- `createAuthView(context, settings, onSubmit)` builds the auth view: the app passes the shared store and the submit callback `(username, password: CharArray, register: Boolean, installCode: String?) -> Unit`. The screen has a user name input, a masked password input and an optional install code input shown on the create-account face only. The callback gets the typed user name, a password array it owns and must zero (the view keeps no copy past the submit), the chosen face and the install code (null when the field is blank after a trim, null on the sign-in face, otherwise the trimmed text). The handler zero-fills the array the view gave it whether the callback returns or throws.
- `AuthControl` is the interface the auth view answers: `refresh()` re-reads the screen's current state and draws it again, `submitted(register)` returns to idle on the same face after the app's submit attempt finished, and `refused(register, text)` shows a refused line the app gives (the default returns to idle). The refusal shows the carried text when it is set and the fixed refusal when it is blank.
- `createSignInStartView(context, settings, serverUrl, onStart)` builds the sign-in start view: a server line, the one control that opens the website, its hint and a state line. The app passes the shared store, a reader of the server address (read again at each drawing) and the start callback, which runs once per tap that starts a sign-in. The view answers `SignInStartControl`.
- `SignInStartControl` is the interface the sign-in start view answers: `idle()`, `opening()`, `waiting()`, `refused(noServer)` and `returned(finished)`, each of which draws its state again.
- `AboutControl` is the interface the About view answers: `bind(onCheck, onInstall)` holds the two row callbacks, `show(admin, updateAvailable, installReady, checking, installing, failed, upToDate)` draws the screen for the app's seven plain facts, `setInstallRefused(refused)` holds whether the last install answer was a refusal (it draws nothing, the next drawing shows the refusal sentence in place of the failure sentence, `show` keeps the held value, and its default does nothing), and `refresh()` redraws from the last facts. A tap before `bind` does nothing, and before the first `show` the screen is the two lines. Known gap, install not wired: an admin sees that an update is available but cannot install it from the phone yet.
- `ServerAddressStatus` is what the stored server addresses were last seen to be doing: `Checking`, `InUse(address)` or `NoneAnswered`. The app computes it and hands it in through `createSettingsView`; the line is left out when no address is set.

Everything else is internal or private.

## How the app uses it

- Pass the Activity itself as the context. Permission prompts need an Activity, and a context that wraps one is unwrapped. With no Activity the system pages still open, but the two prompts report that they could not open.
- Pass the accessibility service's flattened component name as a String to `createFirstRunView`, for example `ComponentName(context, TheService::class.java).flattenToString()`. This module names no class of another module. The name is compared whole against the phone's list of enabled services; "pkg/pkg.Class" and "pkg/.Class" both match.
- Implement `BreakerSwitch` over whatever keeps Breaker running. For "off" to hold, the app must not switch Breaker on again at its next start.
- Pass the app's `HistoryStore` and settings store to `createHistoryView`. The screen never touches the history module directly, so the app must wire the store there and call the store's purge on its own schedule.

## What it stores

The first-run view writes one thing: whether the microphone prompt was asked, into the settings store the app
passes in, after the system prompt has come back. The settings view writes the theme mode and the server
address through the same store. Which permissions are granted and whether Breaker is on are read afresh every
time the screen is drawn. The notification prompt that was already shown is remembered only in the running
view, and so is the in-memory copy of the microphone flag, so that the next tap on the same button opens a
settings page instead of asking again. The in-memory copies are gone when the view is; the stored microphone
flag stays. The history screen keeps the rows it has shown so far and any delete still waiting for its
5-second Undo, also only in the running view. A delete still waiting when the view goes is carried out once,
right after, on the serial dispatcher; the history screen does not otherwise keep anything.

## What is not unit-tested

How the views are measured, laid out and painted, and how taps are routed inside the host views, are not unit-tested. The same holds for `AndroidSetupPlatform` (reads the permission state and opens the settings pages) and `FirstRunHostView` (the scrolling container for the first-run screen). They are pinned by text scans in the test tree and by the device checklist in the card. The first-run flow has run on a phone in the test builds; the device checklist in AGENTS.md lists what is still unchecked.

The controls kit's views (`ui/render/controls/`) are not unit-tested either: how they measure, press and paint is pinned by text scans in the test tree and by the device checklist. The decisions the views make (a badge's fill, a button's width, the full-width width, the switch outline, which step marks are lit, where the badge pill sits) are plain Kotlin with their own JVM tests. The download bar's numbers (its fill, its percent and where its stripes sit) are plain Kotlin in `ui/controls/DownloadBarMath.kt`, with `DownloadBarMathTest`; `DownloadBarView` only draws what they return.

The history screen has unit tests: `HistoryIntentHandlerTest` and `HistoryScreenTest` drive the handler and the drawn tree with a fake store, clipboard and scheduler, so the 5-second Undo is checked by firing its window by hand, not by real time. `HistoryRenderCheckTest` reads the source text for the hand-off of pending deletes on detach, the clipboard's sensitive mark and the scheduling adapter (`ViewDelayedWork`); it does not run them. No test runs the real timer, the real clipboard or a real rotation; those are on the device checklist in AGENTS.md. The rule that folds a long text is unit-tested in `HistoryCollapseTest`; the line count the text is cut to, and whether its break settings match the TextView, are measured on a device only, and the device checklist in AGENTS.md lists both.


The auth screen's input views (`AuthFieldView.kt`, `PasswordEntryView.kt` and `UsernameEntryView.kt`) are pinned by source text only.

The theme control on the settings screen is three cells, System, Light and Dark, drawn as one segmented track. The selected cell is the stored choice, so System stays selected while the app follows the phone. The words on the first-run flow are drafts still to be checked. Each screen entry except the settings view reads the stored theme through the settings store each time a screen is built; the settings view draws live through the theme controller.

## Decided (ADR-050); built except where a line below says not built

Decided in ADR-050, built, unit-tested, not tried on a phone: a second speech model (Parakeet, labelled "Better", 2 of 3 truck emoji; `small` is "Good", 1 of 3). The first-run step gets a second button under the first one. Settings gets a speech model section with download, delete and use-this-one. About gets a third-party notices entry. The delete confirmation and the in-use wording are not built.

## Tests

From the repository root:

- `./gradlew :android:ui:test`
- `python3 -m unittest discover -s tests/contract -t tests/contract -p test_ui_contract.py`

Every run must report more than 0 tests.

Full module card, with the invariants, the test list and the known gotchas (including what is not yet verified on a device): `AGENTS.md` in this folder.
