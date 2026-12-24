# Commit — README

CommitService — get transcription text into the user's target field.

Full module card: `AGENTS.md` in this folder.

**Sub-modules:** accessibility, ime — each with its own AGENTS.md + README.md.
`accessibility` is the live text-insert mechanism (ADR-022); `ime` is dead
code, kept out of the build (see its `DEAD_CODE.md`).

## What is built

Rule: the committed text never appears in any message, log or detail.

Pure Kotlin (seven files), in `src/main/kotlin/dev/breaker/dictation/commit/`:

- `CommitService.kt` - the `core.TextCommitter`. `commit` blocks: one hop to the
  main thread, then the focused field (published by a text-insert mechanism),
  else the clipboard.
- `CommitTexts.kt` - the fixed strings and numbers (toast, details, SDK level 32).
- `FocusedField.kt`, `FocusedFieldRegistry.kt` - the focused field and the one
  registry that holds it.
- `PlatformSeams.kt` - the seams to the phone: clipboard, notice, main thread,
  the poster that hands a task to the main thread, and the deadline.
- `PostedMainThread.kt` - the wait for the main thread: post the block, then the
  main thread or the deadline claims it (exactly one wins). A started block is
  waited for and reports what it did; a block not started at the deadline is
  dropped and the call fails as not responding.
- `KeyboardProbeReadings.kt` - the holder of the keyboard readings. Its production seam
  (`publishLatest`, `readings`, `current`) feeds the keyboard tile in every build; its
  probe members (`setEnabled`, `isEnabled`, `publish`, `recent`) have callers only in tests:
  no release code calls them; nothing here promises their removal. Its public members, one line each:
  `setEnabled(on)` turns the probe on or off (off clears the readings);
  `isEnabled()`; `shouldProcessEvent(eventPackage, ownPackage)` skips the probe's own
  package; `publish(fieldFocus, imeWindow, lastEvent, time)` stores a reading while the
  probe is on; `publishLatest(...)` stores the latest reading in every build;
  `current()` returns the latest reading or null; `recent()` returns a copy of the last
  200 readings, oldest first; `readings()` is a live view of the latest reading;
  `ProbeReading` is the data class of one reading: two Booleans, an event name and a time.

Android adapters (five files, the only ones that name Android classes), in
`src/main/kotlin/dev/breaker/dictation/commit/adapter/`:

- `CommitServices.kt` - `CommitServices.create(context)`, the one place the app
  builds a `CommitService`.
- `AndroidClipboardWriter.kt` - copies the text, marked as sensitive.
- `ToastNotice.kt` - shows "Copied to clipboard."
- `HandlerMainThread.kt` - a thin wrapper over `PostedMainThread` for the main
  looper, with a 5 second safety deadline.
- `FocusedFieldHolder.kt` - the one process-wide holder, which a text-insert
  mechanism publishes into (the `commit/accessibility` sub-module, ADR-022) and the commit service reads.

A sub-module built as its own Gradle module hands over its focused field by
calling the public `adapter.FocusedFieldHolder.publish(field): AutoCloseable`
and holding onto the returned handle, closing it when the field loses focus.

## What the app adds

The library has no manifest entry; the app wires it in (`wiring/AndroidSwaps.kt`), and until the user enables the
accessibility service every commit goes to the clipboard. The card lists what the app adds.

## Tests

JVM tests: `./gradlew :android:modules:commit:test`. They use hand-written fakes
and scan the source text. No JVM test runs an adapter file. The text commit has
run on a phone in test builds. Files: `CommitServiceFocusedFieldTest` (was
`CommitServiceImeTest` before the ADR-022 restructure; test bodies unchanged),
`CommitServiceClipboardTest`, `CommitServiceFailureTest`,
`CommitServiceRedactionTest` with `Fakes.kt`; `CommitServiceThreadHopTest`,
`CommitServiceLateHopTest`, `CommitServiceInterruptTest`,
`CommitServiceExplicitSendTest`; `PostedMainThreadTest`,
`PostedMainThreadClaimTest`, `PostedMainThreadServiceTest` with `HopFakes.kt`;
`NoticeGatingTest`, `FocusedFieldRegistryTest`, `FocusedFieldHandleTest`, `KeyboardProbeReadingsTest`; the scans `PureFilesScanTest`, `FocusedFieldSeamScanTest`,
`AndroidConfinementTest`, `ConcurrencyRuleScanTest`, `TestRulesScanTest` with
`SourceFiles.kt`.
