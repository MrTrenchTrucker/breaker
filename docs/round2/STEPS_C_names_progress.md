# STEPS_C: build steps for bugs 3 and 4 (voice phrases progress bar; model names for credit)

Written 2026-12-24 against Breaker main 5beb3222. DOCS ONLY: these are the steps a
builder follows; nothing here is built yet.

Required reading before any code (the owner's rule: every doc edited for round 2 is required reading before code):
`docs/round2/RULINGS.md` (bugs 3 and 4), the model-registry card and the android/ui card (round 2 sections),
`android/modules/settings/AGENTS.md` section "Decided, not built: model credit", `android/app/AGENTS.md` section
"Decided, not built: round 2 bugs 3 and 4", `android/modules/phrases/AGENTS.md` (the round 2 line).

Rules for every step: every test is watched failing first (break the protected line, see the test fail and say why,
put the line back). Every Kotlin and Python test run reports more than 0 tests. Clean up scratch the same day.

## Facts at 5beb3222 (what the steps change)

| # | Fact | file:line |
|---|---|---|
| F1 | `ModelEntry` has `label`, `rating`, `offered`, `notice`; no name/credit field | shared/modules/model-registry/src/main/kotlin/dev/breaker/shared/models/ModelRegistry.kt:33-54 |
| F2 | `small` = label "Good", rating 1, offered; archive sherpa-onnx-streaming-zipformer-en-2023-06-21-mobile | ModelRegistry.kt:72, 76-78 |
| F3 | `parakeet` = label "Better", rating 2, offered; its notice names "Parakeet TDT 0.6B v3 ... by NVIDIA Corporation" | ModelRegistry.kt:149-151, 156 |
| F4 | `ModelRegistry.kt` is generated from models.yaml by tools/gen_model_registry.py | ModelRegistry.kt:1-3 |
| F5 | `ModelInfo` carries id, sizeMb, url, sha256, label, rating, offered, notice | android/modules/settings/src/main/kotlin/dev/breaker/dictation/settings/ModelCatalog.kt:28-37 |
| F6 | `ModelCatalog.toInfo` copies the registry fields one by one | ModelCatalog.kt:70-79 |
| F7 | The app builds `SpeechModelChoice(id, label, rating, sizeMb)` from `ModelCatalog.offered()` | android/app/src/main/kotlin/dev/breaker/dictation/wiring/ModelChoices.kt:7-12 |
| F8 | `SpeechModelChoice` has no name field | android/ui/src/main/kotlin/dev/breaker/dictation/ui/SpeechModelChoice.kt:12 |
| F9 | First-run model button text = spoken label + trucks + size, nothing else | android/ui/.../ui/screen/firstrun/FirstRunWords.kt:110-115 |
| F10 | Settings model block = name row (label + READY), trucks, size, buttons, line | android/ui/.../ui/screen/settings/SettingsModelRows.kt:47-72 |
| F11 | The speech download reports bytes: `ModelDownloader` posts each report to main and calls `notice.progress` | android/app/src/main/kotlin/dev/breaker/dictation/wiring/ModelSupport.kt:213, 232-251 |
| F12 | `ModelDownloadNotice.progress` has an empty default | ModelSupport.kt:75 |
| F13 | The speech reports reach the views through `SettingsLauncherActivity` (downloading -> `downloadProgress(0, 0)`, progress -> `downloadChecking()` or `downloadProgress`, done/failed -> `downloadStopped()`) | android/app/src/main/kotlin/dev/breaker/dictation/SettingsLauncherActivity.kt:274-295 |
| F14 | The keyword download uses the same `ModelDownloader` with `QuietDownloadNotice` | android/app/src/main/kotlin/dev/breaker/dictation/wiring/KeywordDownload.kt:72-113 |
| F15 | `QuietDownloadNotice` overrides `downloading`, `done`, `failed` only, so keyword byte reports are dropped (root cause of bug 3) | KeywordDownload.kt:30-42 (overrides at 31-33) |
| F16 | `KeywordHost` builds the keyword downloader; its change callback posts `phrases.redraw()` | android/app/src/main/kotlin/dev/breaker/dictation/host/KeywordHost.kt:45 |
| F17 | `VoicePhrases.showOn` gives the view the state reader, size and press; no progress | android/app/src/main/kotlin/dev/breaker/dictation/wiring/PhraseState.kt:72-77 |
| F18 | `HomeRedraw` holds the view weakly and can only redraw it | android/app/src/main/kotlin/dev/breaker/dictation/wiring/SessionEnd.kt:56-77 |
| F19 | `DownloadControl` has the three speech calls with empty defaults, plus `showPhrases` | android/ui/.../ui/DownloadControl.kt:37, 40, 43, 53 |
| F20 | The phrase row draws one line while downloading, "Downloading the voice phrases (about N MB).", no bar | android/ui/.../ui/screen/settings/SettingsPhraseRows.kt:64-79; SettingsTexts.kt:51 |
| F21 | The Settings host owns one `DownloadBarView` for the speech model and places it under the download button | android/ui/.../ui/render/SettingsHostView.kt:120, 153-154, 197-206, 270-288 |
| F22 | The ui public surface is twenty-nine declarations; the gate pins `SpeechModelChoice`'s exact shape and `DownloadControl` by name only | the android/ui card, section "Public Interface"; android/ui/src/test/kotlin/dev/breaker/dictation/ui/gate/PublicSurfaceGateTest.kt:59, 140, 229 |
| F23 | Keyword archive is 17,626,723 bytes | ModelRegistry.kt:168 |

## Build order

C1 (registry) -> C2 (settings) -> C3 (ui credit) and C5 (ui bar) in parallel -> C4 (app credit) after C2 and C3 ->
C6 (app bar) after C5 -> C7 (one check on a phone or emulator).

## C1. Registry: the `credit` field

- DO: add `credit` to `models.yaml` for `small` and `parakeet` with the exact values in the registry card section "`credit` (round 2, bug 4)"; add the
  five refusals to the generator; render `credit = "...",` into the generated entry; add `val credit: String? = null`
  as the last `ModelEntry` field; regenerate and commit `ModelRegistry.kt`. The card already holds the text.
- FILES: shared/modules/model-registry/models.yaml; tools/model_registry_engine.py (or the file where the `label`
  rules live: find with `grep -n label tools/model_registry_*.py`); tools/model_registry_render.py;
  shared/modules/model-registry/src/main/kotlin/dev/breaker/shared/models/ModelRegistry.kt (generated);
  tests/unit/shared/model-registry/test_credit_field_rules.py (new); (the registry card and README are already updated on this branch).
- NEEDS: nothing. STEPS_A M1 also edits models.yaml and the generator (`release`, `hosted`, keyword engine fields,
  limits): rebase on that change, do not overwrite its lines. `credit` and the STEPS_A M1 list are together the only
  registry changes of round 2.
- DONE-WHEN: `python3 -m unittest discover -s tests/unit/shared/model-registry` and the registry contract test pass
  with more than 0 tests; `ModelRegistry.SMALL.credit == "Zipformer (streaming, English) by k2-fsa"` and
  `ModelRegistry.PARAKEET.credit == "Parakeet TDT 0.6B v3 by NVIDIA"` in the generated file; each of the five refusals
  was seen failing the generator with its message.
- Red first: delete `credit` from `parakeet` in a scratch copy of models.yaml -> refusal 4 fires; put `credit` on the
  keyword entry -> refusal 5 fires; a 81-character credit -> refusal 2; a credit with a non-ASCII dash -> refusal 3.

## C2. Settings: `ModelInfo.credit`

- DO: as the settings card section "Decided, not built: model credit" says (last parameter, one line in `toInfo`,
  KDoc).
- FILES: android/modules/settings/src/main/kotlin/dev/breaker/dictation/settings/ModelCatalog.kt;
  android/modules/settings/src/test/kotlin/.../ModelCatalogCreditTest.kt (new).
- NEEDS: C1.
- DONE-WHEN: `./gradlew :android:modules:settings:test` passes with `ModelCatalogCreditTest` in the report; every
  existing ModelCatalog test still passes unchanged.
- Red first: leave out `credit = entry.credit` -> the offered-credit test fails naming `small`.

## C3. ui: the credit line (first run + Settings)

- DO: the android/ui card, section "Decided, not built: round 2 bugs 3 and 4", the part "Bug 4: the model's name
  under its label" and the bug 4 rows of its "Errors (closed list)" and "Tested by (new)".
- FILES: android/ui/src/main/kotlin/dev/breaker/dictation/ui/SpeechModelChoice.kt; android/ui/src/test/kotlin/dev/breaker/dictation/ui/gate/PublicSurfaceGateTest.kt (the one constant at :59); SettingsEntry.kt; FirstRunEntry.kt;
  screen/onboarding/FirstRunModel.kt; screen/settings/SettingsScreen.kt (ModelRowItem);
  screen/settings/SettingsModelRows.kt; render/FirstRunDownloadPage.kt; the tests that card section names (the ui card
  already holds the text).
- NEEDS: nothing (the ui does not depend on settings; `credit` arrives as a plain String).
- DONE-WHEN: `./gradlew :android:ui:test` passes; `PublicSurfaceGateTest` still counts twenty-nine, and its pinned
  `SpeechModelChoice` shape (PublicSurfaceGateTest.kt:59) was first seen FAILING with the new parameter, then changed
  to the one new shape written in that ui card section (the only constant changed in that file); `SpeechModelCreditMappingTest`, `SettingsModelCreditRowTest` and `FirstRunCreditRulesTest` each watched
  failing first.
- Red first: see that card section's "Tested by (new)".

## C4. App: pass the credit

- DO: `credit = model.credit` in `offeredSpeechModels()` (app card, bug 4 part).
- FILES: android/app/src/main/kotlin/dev/breaker/dictation/wiring/ModelChoices.kt;
  android/app/src/test/kotlin/.../OfferedSpeechModelsCreditTest.kt (new).
- NEEDS: C2 and C3.
- DONE-WHEN: `./gradlew :android:app:test` (the task named in the android/app card, section "Test Locations") passes with the new test in the report.
- Red first: leave the argument out -> the test fails on `small`.

## C5. ui: the phrase bar

- DO: the android/ui card, section "Decided, not built: round 2 bugs 3 and 4", the part "Bug 3: a progress bar in the
  voice phrases' row" and the bug 3 rows of its "Errors (closed list)" and "Tested by (new)" (three `DownloadControl` members with empty
  defaults; `phraseBar` and `phraseReading` in `SettingsHostView`; placement after `settings.phrases.line` while the
  row is Downloading; theme).
- FILES: android/ui/src/main/kotlin/dev/breaker/dictation/ui/DownloadControl.kt; render/SettingsHostView.kt; tests
  `SettingsPhraseBarRulesTest`, `DownloadControlDefaultsTest` (new).
- NEEDS: nothing.
- DONE-WHEN: `./gradlew :android:ui:test` passes; twenty-nine declarations still; each new rule seen failing with its
  control.
- Red first: remove the placement call -> `SettingsPhraseBarRulesTest` fails on the placement rule.

## C6. App: report keyword progress to the view

- DO: the app card, "Bug 3" steps 1 to 5 (`KeywordBar`, `QuietDownloadNotice` overrides, `keywordDownloaderFor`
  parameter, `VoicePhrases` as the bar with replay, `KeywordHost` passes `bar = phrases`).
- FILES: android/app/src/main/kotlin/dev/breaker/dictation/wiring/KeywordDownload.kt; wiring/PhraseState.kt;
  host/KeywordHost.kt; tests `KeywordBarNoticeTest`, `VoicePhrasesBarTest` (new) and one rule in
  `KeywordDownloadWiringGateTest` (exists).
- NEEDS: C5 (the `DownloadControl` members must exist).
- DONE-WHEN: the app unit tests pass; `KeywordBarNoticeTest` shows begin -> `progress(0, 0)`, 5,000,000 of 17,626,723
  bytes -> `progress(5, 18)`, all bytes -> `checking()`, Done and Failed -> `stopped()`; every existing keyword test
  (`KeywordAutoDownloadTest`, `KeywordNeverAsksOnMobileDataTest`, `KeywordDownloadCancelTest`, `PhraseStateTest`,
  `VoicePhrasesTest`, `PhraseRowPinsTest`) passes unchanged.
- Red first: remove the `progress` override from `QuietDownloadNotice` -> the 5-of-18 step fails (this is the bug as
  it is today).

## C7. One look on a device (owed, cannot be proven on the JVM)

- DO: on the emulator or the owner's phone with a fresh install: (a) the first-run model page shows
  "Zipformer (streaming, English) by k2-fsa" under the Good button and "Parakeet TDT 0.6B v3 by NVIDIA" under the
  Better button; (b) Settings shows the same two lines under each model's label; (c) Settings, Voice control on,
  phrases missing, press Download phrases: a bar appears under "Downloading the voice phrases (about 18 MB)." and
  fills, then the row reads ready and the bar is gone; (d) leave Settings and open it again mid-download: the bar shows
  the amount already done.
- FILES: none (a screenshot per check into the work order).
- NEEDS: C1 to C6 merged into one APK.
- DONE-WHEN: four screenshots, (a) to (d), in the work order. If (c) is too fast to catch on Wi-Fi (about 18 MB), say
  so and record the bar on a throttled emulator network instead; do not claim it from the unit tests.
