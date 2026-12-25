# App — README

**Status:** built, on `main`. Home level sink lifecycle: `SettingsLauncherActivity` keeps the sink that `addHomeLevelSink` returns and removes it in `onDestroy` through `TileHost.removeHomeLevelSink`, so a rotation does not leave a feed holding the old Activity; `CompositeLevelSink` is safe to add to and remove from while publish runs on the audio thread (CopyOnWriteArrayList).

Android entry point, dependency wiring, Gradle build.

Full module card: `AGENTS.md` in this folder.

## What the app is

The Android application. It owns the one place where the modules are put
together (`BreakerCompositionRoot`), the launcher activity that shows the home
screen, the settings screen and the history screen, the manifest, and the Gradle build.

## What it puts together

- **The home screen.** The launcher opens on the Home screen the ui module builds, after the first-run view on a phone with no speech model: an on/off card with the switch, the speech model row (Ready, or "Not downloaded"), the server row ("Not available") and the last dictation; a big mic; the last transcript with a Copy button, which is drawn only while there is a transcript; and a menu with History, Settings, How it works and About. History and Settings open their screens. How it works and About open their own screens. The big mic is the overlay module's `ScreenMic` (ADR-026), which ui places in its slot and the app composes (`wiring/HomeScreenMic.kt`, `HomeTakeWiring.createScreenMic`, `host/ActivityHelpers.createHomeMic`). A tap starts a take (or answers why it cannot); while it records, X cancels (nothing saved, the mic released) and the check or a second tap finishes it (saved to History, copied to the clipboard); begin, cancel and finish run on the one take worker the tile also uses, never the main thread. The take's line shows below the last transcript. While the take is in SENDING, a tap on the Home big mic is ignored silently. One level source feeds the tile and the Home mic (`TileHost`'s composite level sink). The APK 8 blocker (holding the X or check on a Home that did not fit one screen let the page scroll take the press) has its cause found and is fixed in code by PR #608 and PR #610 (2026-11-13). The Home mic now takes the tile's mic-busy face and sending look from the same signal, and the new transcript is set when the take settles (`homeMicFace` in `wiring/HomeTakeWiring.kt`, the take adapter in `wiring/HomeTakeAdapter.kt`); neither is confirmed on a phone yet (`AGENTS.md`, Known Gotchas). Apart from the first-run view, screens open only from this menu, and the two notification routes are the only other entries: the model route opens Settings and asks for its download button to be in focus (a device check is owed), and the history route opens History. On Home, Back closes an open menu first. Back from How it works, About or Settings returns to Home; Back from History returns to Settings when Settings is open, and to Home otherwise. `SettingsLauncherActivity.kt` is 291 lines, under the 300-line soft cap (the hard cap of 500 holds).
- **Sign in with the website (start).** Below the settings view, the Settings column holds a sign-in start view with the control "Sign in with the website". A tap makes a one-time secret and a key pair in memory, and opens the website's sign-in page in the browser; while that sign-in waits, a second tap for the same server address opens the page again with the same secret, and Cancel drops the secret and the key pair; the website sends the phone back to `breaker://handoff`, which the return activity takes. The secret and the key pair are never stored. The receiver is the auth client's hand-off finish, which the root builds on the first return and runs off the main thread.
- **The sign-in submit's refused line.** (No control opens the auth view; a person signs in on the website.) A failed submit that carries a line of its own (a locked name or a closed registration: `AuthFailure` NAME_LOCKED or REGISTRATION_CLOSED) reaches the auth view through `AuthControl.refused(register, text)`, which shows that line; every other failure keeps the old return to idle. The line is the failure's own fixed sentence; the phone ignores Retry-After on purpose so a misbehaving client cannot learn when to retry. The 423 decode is the auth client's; the mapping is `wiring/AuthFailureLine.kt`.
- **Closed registration (built).** The sign-in submit shows "Registration is closed." when the server is closed to new accounts.
- **Held previous key.** A held previous data key is finished through the sync module after a password change, a password sign-in, a hand-off sign-in and at app start, with sync on or off. One finish uses one session and one key set. A wait or a failure is silent and the key stays held. The finish stops starting new rounds after 30 seconds and the rest waits for the next start of the app or the next sign-in.
- **Change password.** The Settings row opens a change-password screen; the submit runs off the main thread, the answer maps to the fixed lines, and after a good change the re-key finish runs. Right before the change request the app saves the agent results that wait on the server as history rows, in debug and release builds. A fault that can pass stops the change with a plain sentence; when the server refuses the stored session the screen shows the sign-in line. When results can never be saved, the screen names the number and asks first: leaving it sends no change request, and changing anyway loses them. After such a change the screen says how many are lost. While one change runs, a second submit sends nothing and the screen says so.
- **Complete a reset.** (No control opens the sign-in screen; a person finishes a reset on the website.) The sign-in screen has a third face, opened by a switch on it, for a person whose account an admin reset: the username, the one-time reset code and the new password twice. `wiring/ResetHostWiring.kt` builds the reset view over the server service's reset call only (no switch is shown for another service); `wiring/ResetWiring.kt` maps the outcome, zeros the code and the password on every path, and sets the session live only after a reset the server accepted. The switch is attached to the sign-in view by `wiring/SignInHostWiring.kt`.
- **Devices.** Settings has a Devices row, shown while the phone is signed in to the server. It opens a screen that lists the devices on the account: each device's name (when it has one) and its last-seen date in the phone's own format. The phone's own row is marked "This phone" and has no sign-out button; every other device has a Sign out button, and "Sign out all other devices" appears only when another device exists. The list loads when the screen opens and again after each sign-out. The calls go through the auth service's device list, one-device sign-out and other-devices sign-out, run off the main side, and the control shows each answer. The mount is `wiring/DevicesHostWiring.kt`; the handler and the answer mapping are `wiring/DevicesWiring.kt`. Built and unit-tested.
- **The window colour.** `paintWindowBackground` (`wiring/AndroidInsets.kt`) paints the window from the palette: painted when the activity is created; a theme switched inside Settings repaints the window (`repaintOnThemeChange`, wired in `host/LauncherEntry.kt`); that is not confirmed on a phone yet. When the settings fail to load, the window falls back to the default theme instead of crashing the launch.
- **Settings and the credential reference.** The settings store is built over
  the app's files folder (`settings.properties`), together with a small file that holds the reference to
  the user's credential (never the secret itself).
- **History.** The history database (app-private, `breaker_history.db`) opens on its first use, which is the one
  start-up clean-up of old rows. That clean-up runs on the background (I/O)
  dispatcher, never on the main thread. The clean-up guards against a forward clock jump: it purges strictly when the phone keeps its clock automatically, and when automatic time is off and the last purge is more than 30 days old it skips the purge and reports clock skew for at most seven days, then purges as normal. It guards against a forward jump of more than 30 days while automatic time is off; a smaller jump can purge rows up to that many days early. The Home menu opens the history screen, and a tap
  on the notification opens the same screen.
- **Dictation.** A `DictationComponent` joins the microphone capture of the audio
  module, the on-device rule-based formatter of the format module, the
  connectivity probe of the transport module and the dictation use cases of the
  core module. `DictationRunner` drives one dictation at a time: begin, finish,
  send, cancel.
- **Server wait.** Auto mode waits on the server for `serverWaitSeconds` (3 to 60 seconds, default 10, set in the settings file only; there is no Settings screen row) plus the length of the recording, at most 5 minutes, before the phone takes over. The root reads it on every request and the attempt ends at the shorter of that wait and its budget.
- **First run.** A phone with no speech model sees a first-run view (a welcome, the permission pages and a download page with a bar) in place of the home screen and the settings column. The app keeps a small done marker in its files folder, written when the model is on the phone at the end of the first run, so the first run does not come back.
- **Speech engine and model.** The on-device speech engine reads its models from
  a model store in the app's files folder. Its download button sits in the settings view, in the settings column that the Settings item on Home opens.
  "Download the speech model", downloads the model the settings select; the
  registry names the file, and its address and size are looked up at each
  download, on your server or on GitHub. A tap on the tile's
  microphone with no model installed starts nothing and says so, in a
  notification and in a sentence beside the tile. The recognizer behind the
  engine is the real one, over the engine library the app packages; it has run on a
  phone in test builds.
- **Text commit.** Dictated text is committed through the commit module's
  accessibility service. The app creates that committer once per process, from
  the application context, and hands it to the composition root. The service
  entry comes from the library's manifest. It has run on a phone in test builds.
- **The floating tile.** While the microphone service is on, the app shows the
  floating tile of the overlay module and decides what each tap does and which
  state the tile shows. It hides the tile when the service goes off. Showing it
  needs the permission to draw over other apps; without it the app posts a
  notification that opens Breaker, and tries to show the tile again the next time
  Breaker comes to the front. After a send, the tile shows SENT when the text
  landed or only reached the clipboard, and FAILED with its sentence when the
  commit failed. It keeps that until the next action.
  The busy face (the microphone with a red circle and slash) shows while another
  app or a call holds the microphone. It clears on a tap, on the next
  take, when the switch goes off, and by itself once the microphone is free
  (ADR-037, built; the platform reading is not yet tried on a phone).
- **The keyboard tile.** While dictation is switched on, the tile comes up when a keyboard is on
  screen and a text field is in focus. It goes away when the keyboard goes away, but only if a
  keyboard show brought it up. A keyboard show follows the same check as a shake: nothing is shown
  while the switch is off or while a take is in flight. A keyboard-gone hide that comes during a
  take is held and applied once when the take ends, and only if the keyboard is still gone. A
  keyboard show, a switch-off or a user close drops a held hide. A user close also forgets that the
  keyboard raised the tile, so a keyboard that goes away later does not hide a tile the user closed or
  brought back with a shake, unless a keyboard show has raised it since. With the Wake gesture setting on
  Keyboard only the tile goes with the keyboard whoever put it up, and opening the app leaves no tile on the
  screen while no keyboard is up; a phone that has not reported its keyboard yet shows the tile as with
  Always, and a recording that waits to be sent again keeps the tile, because a tap on it sends it. If the user closes the tile
  while the keyboard is up, the tile stays down until the keyboard goes away and comes back; a close made
  while no keyboard is up does not stop the next keyboard show from bringing the tile back.
- **The user's switch-off.** When the user switches dictation off (the
  notification's "Switch off" button, or the switch on the Home card), the app keeps that in a small file in its
  files folder, and a start of the launcher from a notification or the tile no
  longer switches dictation on. Opening Breaker from its launcher icon switches
  it on again, once for each activity the icon opens; a tap on the icon while
  Breaker is still open does not switch it on.
- **History sync.** Sync is on in every build. Two steps run outside a sync run, whatever the switch says: right before its request a password change saves the waiting agent results as sealed history rows, and the re-key finish seals the account's older rows on the server again with the current key. The
  history store the app exposes is a sync decorator: a save commits
  to the history database first, and only then is the row queued for the server; a
  background worker drains the queue after every save, at app start, after a sign-in, when History is opened and on a backoff timer,
  and uploads the queued rows with the signed-in session's token. A save that fails never
  reaches the queue, and a refused enqueue never undoes the save.

**Debug builds only.** The debug source set (`android/app/src/debug/`) holds the Home mic probe: an exported broadcast receiver for the action `dev.breaker.debug.MIC` and a not-exported start provider, which push a mic state or trigger a Home redraw through the overlay's public `ScreenMicProbe` interface and log under `BreakerMicProbe`; they never start a take. The release build holds none of it, and the diagnostic parts in main (the `ScreenMicProbe` interface, the log sink and the touch-down and route log lines in `ScreenMicProbeKit`, the `HomeHostView` probe log lines) are removed before release. The probe log page (`ProbeLogActivity`, `ProbeRingBuffer`, `ProbeSink`, the `breaker_probe` shortcut) is debug-only and is removed before a release APK. The host click decision in `ScreenMicProbeKit` is production code and stays.

## The microphone service

Android 14 and later do not let an app start a microphone service from the
background, so the app switches the service on ("arms" it) while it is visible,
as described in ADR-022 as amended:

- The launcher activity arms the service every time it becomes visible, unless
  the user switched dictation off; opening it from the launcher icon switches
  dictation on even then, once for each activity the icon opens; a tap on the
  icon while Breaker is still open does not. The service can also be started
  from its own notification.
- While it is on, the service shows a quiet, ongoing notification with one
  "Switch off" button. Tapping the notification opens Breaker on the history of
  transcriptions. The launcher shows the history screen that the ui module
  builds.
- A tap on the floating tile only begins a recording inside the service that is
  already running. Sending, cancelling, an error or a second tap on the Home big mic (for a take the Home tap began) ends the recording; the service
  stays on. The app shows the tile while the service is on and hides it when the
  service ends or the user switches off.
- A shake of the phone, read from the accelerometer, never begins a recording. It goes to the tile: with the tile closed or hidden it brings the tile back, and with the tile on screen or during a recording it does nothing. The sensor runs only while the service is on. Whether a shake brings the tile back with no overlay permission is a device check, not a verified fact (see the Known Gotchas section of `AGENTS.md`).
- The service stops when the user switches dictation off, when the part that owns
  the dictation is closed, or when it is started with nothing switched on. If it
  ends on its own, the dictation under way is dropped.
- If the tile is tapped while the service is off, the app tries once to start it; a tap on the Home big mic does the same when a model is ready, unless the user switched dictation off, and then it shows the off sentence.
  If Android refuses, the answer is the sentence "Open Breaker once to switch
  dictation on."

## Network

An https address uses the phone's normal trust. Clear text is permitted in the
manifest and in `res/xml/network_security_config.xml`, which has no per-host exception and
trusts the certificate authorities of the system and the ones the user installed on the phone. The app accepts a plain http address only for the configured server and refuses plain http to every other host in its own code (the http module's address rule, and the server engine's own check). The Settings screen of the ui module stores the address and shows a line about an unencrypted connection (`SettingsServerRows.kt`, `ServerAddressRows.kt`). The manifest asks for exactly
these permissions: internet, record audio, foreground service, foreground service
of the microphone type, post notifications, and draw over other apps (six in all).
None of them is asked for while the app runs in app code: the user grants the
three that need it by hand in the system settings, or through the first-run flow
on a phone with no speech model.

## Settings and download status

The settings column, which the Settings entry on Home opens, holds the settings view
(`createSettingsView` in the ui module) and, below it, the sign-in start view. Its model row holds the download button while the model is not on the phone; under that row,
a status line (downloading or failed) uses ModelSentences
words, and is blank once the model is ready (there is no ready sentence). The app asks for no permission at run time in app code;
the requests live in ui's screen.

When there is no live session, the Settings tab shows a quiet notice with a way to sign in (ADR-033); nothing forces the user anywhere and the app keeps working offline.

## What is built, and what is missing

These are the larger parts of the app, with what is missing in them; the Known Gotchas section
of `AGENTS.md` lists the smaller open items.

- The sign-in start is built (the link, the browser and the return link); the exchange of the returned code for a session, and the sealed keys and the session it stores, are built; the website page that sends the return link is built with its derivation, box key and sealing steps, and the app sends its device name.
- The server engine is wired to the real engine, but it needs a signed-in session before it can reach a server: until sign-in plugs one in, the key is not set, the engine says so, and nothing is sent.
- The on-device engine with its recognizer, its model store and the download are
  built; the recognizer has run on a phone in test builds.
- The spoken phrases. The phrases module detects the wake and send phrases in
  heard words. The app wires it: `PhraseSendHandler` in the wiring owns the spoken Send (ADR-004),
  which is active only when a keyword model is installed and Voice control is on. No spoken off word is built.
  The keyword model is downloaded by the app itself while Voice control is on, and never on a metered network:
  there the Settings row under the switch asks, and its button is the yes for that one download
  (`wiring/PhraseState.kt`, `host/KeywordHost.kt`). The row says ready, downloading or missing.
  While the phrases download, the row also shows the same progress bar as the speech model; the keyword downloader's
  notice passes its byte reports on to the Settings view (see the card; built, not tried on a phone).
- The training client. The app implements the module's server port over its HTTP transport and the signed-in
  session (`HttpTrainingServer`, ADR-059); built and unit-tested against a scripted transport, and one
  phrase training ran end to end between a phone and a real server; the training screens call it. An upload is Ok only when a 200 carries the server's receipt for that very sample (`TrainingReplyJson.isReceipt`: the id, the kind, the size in bytes and the count), so a sign-in page that answers 200 never lets the phone's copy go. `TrainingMic` makes a training sample take-like for the microphone: idle listening lets go first and comes back after, as for a take. `TrainingWiring` builds the training parts for the signed-in account in a folder of its own, deletes everything in one call, goes back to the standard phrases, and joins the account-change clear through `TrainingClearHook`. The speech training screens (`TrainingScreens`, opened from the settings column's training row) build those parts on first open: the take runs on the take worker, the server calls on the speech model's worker (shared with model downloads, deletes and keyword-model downloads), and the page state lives in `TrainingFlow`, which is JVM-testable. `trainingRowFor` answers the row: hidden without a signed-in account and a stored server, trained when the user's own keyword model is installed, otherwise standard. Each client's server port is `wiring/AccountBoundServer.kt`, which answers NotSignedIn once the signed-in account has changed. If the account changes while a delete is owed, nothing is sent under the new account. The owed mark survives only when it was written after the change cleared the training folder; a mark written before the change is lost with that folder, and the server keeps those samples until that account deletes again.
- Speech training gaps: the recording page places its mic with `placeMicSlot` (render/MicSlot.kt in ui), a copy of Home's `attachMicSlot`; one shared function is a follow-up. The app sends the four notes NOTE_MIC_TAKEN (5, another app holds the microphone), NOTE_MIC_PERMISSION (6, permission missing), NOTE_MIC_TAKEN_MID_TAKE (7, taken while a take ran) and NOTE_MIC_FAILED (8, failed during a take): `TrainingOutcomes.kt` picks the note, and the capture end callback reaches the `TrainingMic` through `TakeEndHandoff`; the ui draws those lines.
- A device check of the sealed vaults. The session and credential vaults are sealed under an Android
  Keystore key in code, and that is not verified on a device. No secret sits behind the credential
  reference (`FileCredentialRefHolder`), by design: the phone holds no service API key (ADR-008).

The real microphone (`appMicSource(audioManager)` in `wiring/AndroidSwaps.kt`,
which returns `AndroidMicSource.create`), the first-run view (`createFirstRunView` in the ui module),
and the on/off switch on Home (with the switch in
`wiring/BreakerSwitchAdapter.kt`) and the text commit (`appTextCommitter` in
`wiring/AndroidSwaps.kt`) are built. All three have run on a phone in test builds;
the cases not yet checked on a device are in the "Not verified" section of this
README and the Known Gotchas section of `AGENTS.md`.

The server formatter slot holds the on-device rule-based formatter. The server engine sends nothing before a signed-in session is plugged in (see the sign-in bullet above).

- Built, unit-tested, not tried on a phone (ADR-068 and its Amendment): the speech and keyword models download from your own Breaker server when an address is set, and otherwise (or when the server does not answer) from GitHub (k2-fsa/sherpa-onnx), with no sign-in either way. An APK served by a Breaker server carries that server's address, and the app saves it once at its first start when no address is saved. The model screens say where the model came from ("From your server" or "From GitHub (k2-fsa/sherpa-onnx)"). A newer copy on the server is offered only through Check for updates in About; nothing updates by itself.
- Built, unit-tested, not tried on a phone: each offered speech model's name and maker (its registry `credit`, for example "Parakeet TDT 0.6B v3 by NVIDIA") is passed to the first-run model step and the Settings speech model section, which show it under the model's label.
- Built, unit-tested, not tried on a phone (ADR-050): a second speech model (Parakeet, labelled Better), the second first-run button, the Settings speech-model section with download, delete and use-this-one, and the truck ratings. Not built: the delete confirmation, the in-use wording, and any policy for two downloads that run at once.

## Running the tests

The tests run on a plain JVM, with no Android classes:

    ./gradlew :android:app:test

The contract test for the module:

    python3 -m unittest discover -s tests/contract -t tests/contract -p test_app_contract.py

Check that a run reports more than 0 tests; a mistyped path runs nothing and
still prints OK.

## Not verified

Test builds have run on one phone: the tile on screen, the model download, the
permission walk-through, the level bar and a take transcribed on the phone. Most
edge cases have not been checked on a device. Every change to layout, Views,
redraws or the activity lifecycle now runs on an Android 16 emulator (upgrade and
fresh install, five window sizes, rotation, background and dark mode) before an
APK goes out; three launch crashes found there are fixed in main.

NOT REPRODUCED: the project owner saw history and the speech model gone after an
update. Model, settings and history are all app-private, so an update keeps
them and an uninstall wipes them. An in-place 6 to 8 update keeps them (emulator
test); APKs 1-5 had different signing keys, so 5 to 6 needed an uninstall. The project owner ruled that an uninstall
removes everything (ADR-028); the manifest change that stops backup restoring data is BUILT: the manifest sets
`allowBackup="false"` and two rules files exclude every domain. The
list of what is not verified (the service in the background, the restart from the
notification, whether Android lets the tile start the service when it is off, and
more) is in the Known Gotchas section of `AGENTS.md`.

The first-run view has run on a phone in test builds; the device checklist in the ui module's `AGENTS.md` lists what is not checked.

Signing in through the website, with the sign-in start and the website's return link, ran on the emulator; the JVM tests and the source-text rules check the parts.

A shake has been seen on a phone in an earlier test build; the current rule (a shake only shows the tile) has not been checked on a device. Its device checks are the DEVICE CHECK LIST in the same section of `AGENTS.md`.
