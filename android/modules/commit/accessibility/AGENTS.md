# AGENTS.md — android/modules/commit/accessibility/

> Scope: every statement in this card about what the service reads, requests or does holds in every build: the debug and release builds carry the same service config and the same service code. The keyboard reading is described under "Keyboard reading in every build" below.

## Purpose

The accessibility text-insert mechanism (ADR-022): an Android
`AccessibilityService` that finds the focused editable field and inserts
dictated text into it, so text commit works with whatever keyboard the user
already has on screen, with no window of ours ever opening. Supersedes the IME
approach (ADR-005, now dead code in `commit/ime`).

**First working piece built.** The service, the focused-field resolver that it
publishes into the parent, and the pure insert rule exist, with tests that read
this module's own files. **Decided not used:** `ACTION_PASTE` (ADR-049; a refused field keeps the
parent's clipboard fallback). **Not built yet:**
anything proven on a device: nothing here has been run on a device.

**Build phase:** Phase 7. Needs first: `commit` (this module's parent, for the
focused-field registry it publishes into).

## Owns

This module owns:
- The accessibility service itself (`AccessibilityService`), its service
  config (requesting the three event types, `flagRetrieveInteractiveWindows` and `canRetrieveWindowContent`,
  because finding the focused field and reading keyboard presence need them — nothing more).
- Finding the currently focused editable node, and reading its window id and
  package name through the same port, so the parent can check the field is still
  in the window the take started in.
- Inserting text: reading the field's current text and selection, building the
  new text, `AccessibilityNodeInfo.ACTION_SET_TEXT` to merge it in at the
  cursor (since `ACTION_SET_TEXT` replaces the node's whole text, the merge is
  this module's own job), then `ACTION_SET_SELECTION` to place the cursor after
  the inserted text. `ACTION_PASTE` is not used (ADR-049).
- The rules of the merge: hint text counts as empty text, also when the field hands it out as
  its text with the hint flag off (see Known Gotchas); a selection is
  replaced and a cursor is an insert point; a reported selection of -1 means
  the end of the text; selection values are clamped and a reversed selection is
  put in order; a surrogate pair is never split; a length limit refuses the
  insert and never cuts the text.
- Refusing, so the parent falls back to the clipboard: an empty text, a field
  of this app's own package, a field that is not editable or not enabled, and
  a node that is no longer valid.
- Answering `NO_FIELD` when no field has input focus, or when the focused window
  and package are not the ones the parent captured when the take started, so the
  parent copies the text to the clipboard. The window is read live at commit
  time, never cached, and only when a take was captured.
- Refusing to insert into password fields: a field is a password when the platform flag
  (`isPassword`) is set, or when its input type is a password type (see Invariants).
- Publishing the focused field into the parent's `FocusedFieldHolder` registry
  (`android_commit`, `adapter/FocusedFieldHolder`) so `CommitService` finds it
  the same way it will have found anything else published there.
- The limits ADR-022 states plainly: never storing, logging or sending screen
  content off the device; acting only on an explicit send, never passively.

## Public Interface

One public type: the final class `BreakerAccessibilityService`, the
`AccessibilityService` subclass that the framework creates and that the manifest
names (`.adapter.BreakerAccessibilityService`). Everything else is `internal`:
the pure insert rule, the pure password input-type rule, the node seam, the
focused-field resolver and the Android adapter. The service publishes its resolver through the parent's
`FocusedFieldHolder.publish` when it connects, and closes the returned handle
on unbind and on destroy.

## Depends On
- android_commit (registered in modules.toml)

## Does Not Own
- The mechanism-neutral commit decision between a focused field and the clipboard, plus the toast (commit)
- The dead keyboard (IME) adapter (commit/ime)
- Onboarding for the accessibility permission grant and the Android 13+
  restricted-setting step (ui)
- The floating tile that starts and stops dictation (overlay)

## Invariants

From ADR-022, enforced by tests that read this module's own files:
- Never inserts into a password field (`isPassword`).
  - Tested by: `NodeFocusedFieldRefusalTest`, `NodeFocusedFieldPrivacyTest`,
    `AdapterMappingGateTest`, `PasswordInputTypeTest`.
- Also refuses a field whose input type is a password type (text password, visible
  password, web password or number password), even when the platform flag is not set.
  This is this module's own stricter reading, not a rule ADR-022 states; it fails safe.
  - Tested by: `PasswordInputTypeTest`.
- Never stores, logs, or sends off the device any text or content read from
  the screen; it reads only what one insert needs, in the moment.
  - Tested by: `PrivacyScanTest`, `PureFilesScanTest`, `InsertPlanRedactionTest`,
    `NodeFocusedFieldPrivacyTest`, `NodeFocusedFieldErrorTest`, `AdapterGateTest`,
    `ManifestGateTest`.
- Acts only on an explicit send, never passively on whatever the service
  happens to see.
  - Tested by: `AdapterGateTest`, `NodeFocusedFieldRefusalTest`,
    `NodeFocusedFieldPrivacyTest`, `NodeFocusedFieldInsertTest`.
- The service config requests the three event types
  (`typeViewFocused`, `typeWindowsChanged`, `typeWindowStateChanged`) plus
  `flagRetrieveInteractiveWindows` and `canRetrieveWindowContent`. It now
  publishes a keyboard-presence reading (two booleans + the event name + time)
  on every window-relevant event via `publishLatest`, in every build. The probe
  switch (`KeyboardProbeReadings.setEnabled`) gates only the recent lines; no
  release code turns it on, so a release build keeps no recent lines.
  - Tested by: `ConfigGateTest`, `ManifestGateTest`, `ModuleFilesGateTest`.
- On every window-relevant event the service checks whether a keyboard window is open and whether the focused field is editable; it reads no text.
  - Tested by: `ProbeReadGateTest`.

## Keyboard reading in every build

Production code in every build, not a probe. On every window-relevant event the service checks whether a keyboard window is open and whether the focused field is editable, and publishes the two Booleans, the event name and a time to the commit module's `KeyboardProbeReadings` with `publishLatest`. It never reads any text or content.

- The service config is the one in this module's `src/main/res/xml/` in every build: the three event types, the interactive-windows flag and window-content access. No build overrides it.
- When it runs: on every event of the three types. `onAccessibilityEvent` returns at once when the event is null; an event from Breaker's own package is skipped; nothing else gates the reading.
- What it reads: whether the active window's input-focused node is editable (the node is released once), whether the window list holds an input-method window (each listed window is recycled once), the event's name, and the time. It publishes these with `publishLatest`; the recent lines are kept only while the probe switch is on, and no release code turns it on. It never reads text or content, and it changes nothing on the screen.
- The probe switch (`KeyboardProbeReadings.setEnabled`) has no caller outside the tests. The app's `ProbeReleaseGateTest` pins that no main source of the app or of any module calls it.
- The insert rule, the refusals and the password rule above are not touched by it.
- Tested by: `ProbeReadGateTest` (this module); `ProbeReleaseGateTest` (the app module: no main source turns the probe switch on) and `ProbeShowHideGateTest` (the show and hide paths of the tile name no probe symbol).

## Test Locations
- Unit (Kotlin): `android/modules/commit/accessibility/src/test/kotlin/`. Run: `./gradlew :android:modules:commit:accessibility:test`
  - Insert rule: `InsertPlanMergeTest`, `InsertPlanSelectionTest`, `InsertPlanSurrogateTest`,
    `InsertPlanRefusalTest`, `InsertPlanRedactionTest`.
  - Password rule: `PasswordInputTypeTest`.
  - Doubles and their tests: `FakeFieldNode` (with the fake finder), `FakeFieldNodeTest`,
    `FakeFieldNodeSwitchesTest`.
  - Focused-field resolver: `NodeFocusedFieldInsertTest`, `NodeFocusedFieldRefusalTest`,
    `NodeFocusedFieldSetTextRefusalTest`, `NodeFocusedFieldReleaseTest`,
    `NodeFocusedFieldPrivacyTest`, `NodeFocusedFieldErrorTest`.
  - Service config and hint text: `ConfigRequiredSetTest`, `ConfigUnionTest`, `HintTextNotReadTest`,
    `HintReturnedAsTextTest`.
  - Gates that read the module's own files: `PureFilesScanTest`, `PrivacyScanTest`,
    `TestRulesScanTest`, `ManifestGateTest`, `ConfigGateTest`, `AdapterGateTest`,
    `AdapterMappingGateTest`, `FieldStateFlagsGateTest`, `ProbeReadGateTest`, `ProbeClockGateTest`, `ModuleFilesGateTest` (with the helpers `SourceFiles.kt`,
    `XmlFiles.kt`, the shared base `ProbeGateTestBase.kt` and the sample files `AdapterGateSamples.kt`, `AdapterMappingSamples.kt`).
- Contract: `tests/contract/test_commit_accessibility_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_commit_accessibility_contract.py`
- Every run must report more than 0 tests. A mistyped path or pattern runs nothing and still prints OK.

## Test Requirement
Every test added or touched for this module must be proven to fail loudly:
break the protected behavior on purpose, confirm the test fails and says why,
then restore the code. A test that only ever passes proves nothing. This
applies to every tier and invariant listed above, not only the ones that seem
fragile.

## How This Module Is Built
One engineer owns this module and delivers it as one pull request, working on
one module at a time. The owner does not write the module's code. The owner:
- splits the work into sub-modules and has sub-agents write each one, code and
  tests;
- coordinates and orchestrates those sub-agents, checks every piece of their
  work, and sends back anything that is wrong until it is right;
- asks a small set of reviewers for advice on design, risks and tests
  before and during the build;
- hands the finished, checked module directly to the reviewer as a single pull
  request.
The owner's own work is orchestration, checking and correction, not writing
code.

This is how the project's own team builds modules. It is recommended for AI
agents, not required: an outside contributor may write the code themselves
(`.github/CONTRIBUTING.md`).

## Known Gotchas
- Terminology: text commit, never "injection" (repo-wide rule).
- `ACTION_SET_TEXT` replaces a node's whole text; the merge-at-cursor behavior
  is this module's own job, not something the platform does for it (ADR-022).
- An accessibility service is a powerful permission — Android lets it read
  what is on screen. The limits in Invariants above are what keep that honest;
  they are not optional hardening, they are the design.
- Android 13+ shows sideloaded accessibility services as "restricted" until
  the user allows them in the app's info screen; onboarding (owned by `ui`)
  has to walk that step, not just the permission grant.
- Own-package fields are refused: a field of this app is never a target, and the
  commit then goes to the clipboard.
- Hint text counts as empty text: the hint is dropped and the insert starts from nothing. With the
  platform's hint flag on, neither the text nor the hint is read.
- Some fields hand out their hint as text with the hint flag off. A text that equals the node's hint
  text exactly counts as the hint when the field reports no selection, a cursor at 0, or a start or
  an end greater than the length of the text. With any other cursor or selection, a cursor exactly
  at the end included, the words are the user's own and stay. The hint text is read once, after
  the refresh, and only when the text could be a hint; it is never logged, kept or put in a message.
  - Tested by: `HintReturnedAsTextTest`, `ProbeReadGateTest` (the keyboard reading never reads it).
- Accepted gap in that rule: in a field that gives no hint text, that words its hint differently from
  the text it hands out, or that reports a cursor inside or exactly at the end of its hint, the hint
  stays in the text. A user's own text that equals the hint,
  in a field that reports one of the three cases above, is taken for the hint and replaced.
- A selection of -1 (either value negative) means the end of the text.
- A length limit refuses the insert; the text is never truncated to fit.
- Surrogate pairs are never split by the cursor or by a selection.
- A failing `ACTION_SET_SELECTION` is still a successful insert: the text landed and
  the cursor is best effort.
- `ACTION_SET_TEXT` can return true without changing the text, and there is no
  read-back (a second read of the text is forbidden by design). Not verified on a device.
- The focused field is found at send time with `findFocus(FOCUS_INPUT)`; it is not
  tracked from events.
- The node is released exactly once on every path, and a password field's text is
  never read.
- The receiver names in the adapter (`node`, `root`, `service`, `found`) are pinned by
  `AdapterGateTest` and `AdapterMappingGateTest`; renaming one needs both gates updated.
  Both gates read the service with the probe path cut out (`ProbeView`, in
  `ProbeReadGateTest.kt`); `ProbeReadGateTest` pins the cut path.
- Web views that set neither the password flag nor a password input type are not
  covered: a password field in one of them is not refused. This is not claimed to work;
  a device check is owed with Chrome and one other web view.
- Not verified on a device (nothing in this module has been run on one):
  - `findFocus(FOCUS_INPUT)` at send time while the floating tile is showing.
  - The cases where the active window has no root.
  - The three event types and the interactive-windows flag in the service config.
  - WebView fields.
  - `ACTION_SET_SELECTION` right after `ACTION_SET_TEXT` (a stale selection).
  - Hint text handling, and the refusal of this app's own fields in practice.
  - Apps that return false for `ACTION_SET_TEXT`, or true without changing their text.
  - The Android 13+ restricted-setting flow (owned by `ui`).
  - Recycling a node on Android 11 and 12 compared with the no-op from Android 13.
  - Whether the service survives the system binding it again.
  - Whether real apps refuse `ACTION_SET_TEXT` or answer true without changing the text (the measurement that
    could reopen ADR-049), and whether the clipboard fallback write lands on each Android version.
