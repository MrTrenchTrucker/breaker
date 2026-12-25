# Build steps B: one shared About (app + website), licenses under one button, GIFs in the app's How it works

Bugs 2, 5, 6 and 7 of `docs/round2/RULINGS.md`. Base commit: Breaker main 5beb3222. Every
file:line below is measured at that commit. The rules are in three cards, which every builder reads first:
- `shared/modules/info-pages/AGENTS.md` (the About layout, `about.txt`, `animation()`, the GIF budget, the license list)
- `android/ui/AGENTS.md`, section "Round 2: About and How it works"
- `server/modules/web-fe/AGENTS.md`, paragraph "Round 2: About"
If a step and a card disagree, the card wins and the builder writes the disagreement under GUESSES.

Step numbers count in this file only (B1 to B8). No step needs a later step. After every step the repo builds and every
earlier test still passes. Every new or changed test is watched failing first (red first), then passing; the red run is
named in the hand-up. Tests that run here: the Kotlin unit tests, the node tests and the Python tests of the modules a
step touches, plus their callers (the owner's test scope rule). No load or stress test.

Defaults for every step: a function makes only the checks its step names; words are compared as whole strings; a test
that proves one rule supplies every other value it needs; a source-text rule test has a control that makes it fire.

---

Step B1: the Parakeet notice becomes a license file (repo root and the app's copy)
- DO: create `licenses/parakeet-tdt-0.6b-v3.NOTICE.txt` at the repo root. Its bytes: the registry's Parakeet `notice`
  string exactly (`shared/modules/model-registry/src/main/kotlin/dev/breaker/shared/models/ModelRegistry.kt:156`), then
  one LF. UTF-8, no BOM. Put a byte-equal copy at
  `android/app/src/main/assets/notices/licenses/parakeet-tdt-0.6b-v3.NOTICE.txt`. Add one line under NOTICE item 11
  (`NOTICE:114-124`): `   - Attribution text file: licenses/parakeet-tdt-0.6b-v3.NOTICE.txt`, and the same line in the app's
  copy `android/app/src/main/assets/notices/NOTICE` (the two NOTICE files are byte-equal today and stay so). In the
  same two files, item 11's line `     (sherpa-onnx packaging: k2-fsa/sherpa-onnx release asset).` becomes
  `     (sherpa-onnx packaging: the k2-fsa/sherpa-onnx GitHub release; the app downloads it from your Breaker server,`
  + `     or from that release, found by its file name, when no server is set).` (ADR-068 Amendment).
- FILES: `licenses/parakeet-tdt-0.6b-v3.NOTICE.txt` (new), `android/app/src/main/assets/notices/licenses/parakeet-tdt-0.6b-v3.NOTICE.txt` (new),
  `NOTICE`, `android/app/src/main/assets/notices/NOTICE`, `tests/contract/test_info_pages_contract.py` (one new test).
- NEEDS: nothing. (The registry module is only read by the test, never called.)
- DONE-WHEN: new contract test `test_every_registry_notice_is_a_license_file`: for each `notice = "..."` literal in
  `ModelRegistry.kt` (parsed as the Kotlin string literal on that line, raw text between the quotes), a file below the
  repo's `licenses/` holds exactly that text plus one LF; and the root `NOTICE`/`LICENSE`/`licenses/*` are byte-equal
  to the app's `assets/notices/` copies. RED FIRST: run it before the file exists, it fails naming the Parakeet notice.
  Control: change one character of the new file in a scratch copy, the test fails.

Step B2: `about.txt` gets the owner's final words
- DO: replace `shared/modules/info-pages/src/main/resources/info-pages/about.txt` with exactly the text in the
  info-pages card, Public Interface, "`about.txt` (Round 2)" (sections `what`, `privacy`, `credits`, `convoy`). Update only the
  word pins of tests that read the old sections, so they pin the new words: today's screens still draw every section in
  file order (`android/ui/.../screen/about/AboutParts.kt:74-86`, `server/modules/web-fe/src/main/resources/web/js/about-page.js:123-133`),
  so they keep working with the new text; B6 and B7 rewrite them.
- FILES: `about.txt`; `shared/modules/info-pages/src/test/kotlin/dev/breaker/shared/infopages/InfoPagesSourcesTest.kt`;
  `tests/contract/test_info_pages_contract.py` (new tests below); and, only where they pin the words `engines`, `share`
  or the old sentences: `android/ui/src/test/kotlin/dev/breaker/dictation/ui/screen/about/AboutSectionsTest.kt`,
  `server/modules/web-fe/src/test/js/about-page.test.mjs`, `server/modules/web-fe/src/test/js/info-mounts.test.mjs`,
  `tests/unit/shared/info-pages/info-pages.test.mjs`, `tests/unit/tools/test_served_info_pages.py` (the builder greps
  for `engines`, `Whisper, Parakeet`, `a trucker with 19 years`, `Share it` and lists every hit it changed).
- NEEDS: nothing.
- DONE-WHEN: contract tests: `test_about_has_the_four_sections_in_order` (ids exactly `what, privacy, credits, convoy`);
  `test_about_first_sentence_is_the_owners` (the `what` paragraph equals the RULINGS item 1 sentence, written out in the
  test); `test_about_privacy_is_the_owners` (RULINGS item 2, written out); `test_about_link_word_once` (`MrTrenchTrucker`
  occurs exactly once in the `what` paragraph); `test_about_has_no_license_words` (none of `Apache License`, `CC BY`,
  `NOTICE`, `license` (any case) in `about.txt`). RED FIRST: each runs against today's `about.txt` and fails (four
  sections are five, the sentence says "a trucker", the engines line holds "Apache License"), EXCEPT
  `test_about_privacy_is_the_owners`: it is a guard that passes today (the privacy sentence is already the owner's), so
  it is not on the red-first list; its control is a scratch copy with one word of the privacy sentence changed, which
  fails it. Edge: a copy with the link
  word twice fails `test_about_link_word_once`; a copy with it absent fails too.

Step B3: the About layout (Kotlin + JavaScript), `InfoPages.animation`, the GIF budget
- DO: write `shared/modules/info-pages/src/main/kotlin/dev/breaker/shared/infopages/AboutLayout.kt` and
  `shared/modules/info-pages/src/main/resources/info-pages/about-layout.js` exactly as the info-pages card's Public
  Interface says (every name, field order, value, the eleven licenses in order, `setupRows`, `section`/`aboutSection`,
  `linkStart`). Add `fun animation(baseName: String): ByteArray?` to `InfoPages` (`InfoPages.kt:37-65`): reads
  `/info-pages/pictures/<baseName>.gif` through the existing private `bytesOf`, `null` when absent. Write the golden file
  `tests/fixtures/info-pages/about-layout.json`: one object with keys `parts`, `buttons`, `setupRows`, `words`,
  `licenses`, `repoUrl`, `issuesUrl`, `introLink`, shaped like the JavaScript exports. Add `about-layout.js` to the import
  maps of `server/modules/web-fe/src/main/resources/web/index.html` and `signin.html` with its integrity hash
  (`tools/check_web_sri.py`), because `copyInfoPages` serves it from this step on.
- FILES: `AboutLayout.kt` (new), `about-layout.js` (new), `InfoPages.kt`, `tests/fixtures/info-pages/about-layout.json`
  (new), `shared/modules/info-pages/src/test/kotlin/dev/breaker/shared/infopages/AboutLayoutTest.kt` (new),
  `shared/modules/info-pages/src/test/kotlin/dev/breaker/shared/infopages/InfoPagesAnimationTest.kt` (new),
  `tests/unit/shared/info-pages/about-layout.test.mjs` (new), `tests/contract/test_info_pages_contract.py`,
  `server/modules/web-fe/src/main/resources/web/index.html`, `server/modules/web-fe/src/main/resources/web/signin.html`,
  `tools/assemble_weblibs_test_tree.py` (`served_info_pages()` lists the new file).
- NEEDS: B1 (the license-list contract test reads the Parakeet file); B2 (`section()` tests read the real `about.txt`).
- DONE-WHEN:
  - `AboutLayoutTest`: every value equals the golden file (parts with section ids in order; four buttons with id, label,
    url; five setup rows with platforms; the ten words; eleven licenses in order); `setupRows(APP)` is all five in
    order, `setupRows(WEB)` is `SERVER_VERSION, SERVER_ADDRESS, CHECK_FOR_UPDATES`; `section(SETUP, ...)` and
    `section(BUTTONS, ...)` are null; `section(CREDITS, real sections)` has id `credits`; `section(CREDITS, emptyList())`
    is null; `linkStart` on the real `what` paragraph is its index of `MrTrenchTrucker`, on `""` is -1, on
    `"mrtrenchtrucker"` is -1 (case counts).
  - `about-layout.test.mjs`: the same values against the same golden file; every export frozen (a write throws in strict
    mode); `setupRows('app')`, `setupRows('web')`; `setupRows('APP')`, `setupRows(null)`, `setupRows(undefined)` throw
    `TypeError`; `aboutSection('setup', s)` and `aboutSection('nope', s)` are null; `linkStart(42)` throws `TypeError`.
  - `InfoPagesAnimationTest`: `animation("hiw-03-history")` starts with the bytes `GIF89a` or `GIF87a`;
    `animation("no-such-picture")` is null and throws nothing; `animation("")` is null.
  - contract: `test_gif_budget` (each GIF at most 2,000,000 bytes, all at most 8,000,000; each GIF has a PNG of the same
    base name with equal width and height, read from the GIF logical screen bytes 6-9 and the PNG IHDR bytes 16-23);
    `test_license_list_matches_the_files` (the eleven `file`s parsed from the golden file are exactly, by name:
    `LICENSE`, `NOTICE`, `licenses/bouncycastle.LICENSE.md`, `licenses/commons-codec.NOTICE.txt`,
    `licenses/commons-compress.NOTICE.txt`, `licenses/commons-io.NOTICE.txt`, `licenses/commons-lang.NOTICE.txt`,
    `licenses/slf4j-api.LICENSE.txt`, `licenses/sqlite-jdbc.LICENSE.txt`, `licenses/sqlite-jdbc.LICENSE.zentus.txt` and
    `licenses/parakeet-tdt-0.6b-v3.NOTICE.txt` (from B1); each exists at that path and under
    `android/app/src/main/assets/notices/`, byte-equal; and the files in `licenses/` and in the app's
    `assets/notices/licenses/` are exactly the nine named, no more. The test lists these paths; it does not scan the
    repo root);
    `test_kotlin_and_js_layouts_are_held_to_one_golden` (both test files name `about-layout.json`).
  - RED FIRST: each test runs before its code exists and fails (missing class / missing export / missing file). Budget
    control: a scratch copy with a 2,000,001-byte GIF fails `test_gif_budget`.

Step B4: How it works in the app plays the GIFs
- DO: as the android/ui card says under "How it works, Round 2": new `screen/howitworks/PictureChoice.kt` with
  `internal enum class PictureKind { GIF, PNG }` and `internal fun pictureKind(hasGif: Boolean, animationsOn: Boolean): PictureKind`;
  `placePictures(root, sections, id, bytesOf, animationOf: (String) -> ByteArray?, animationsOn: Boolean)` in
  `render/InfoPictures.kt` decodes the GIF with `ImageDecoder.createSource(ByteBuffer.wrap(bytes))` and
  `ImageDecoder.decodeDrawable(source)`, sets an `AnimatedImageDrawable` and calls `start()`, falls back to today's
  `BitmapFactory` path on an exception or another drawable type; `PictureView` stops the animation in
  `onDetachedFromWindow` and starts it in `onAttachedToWindow`; `HowItWorksHostView.draw()` (`:36-41`) passes
  `{ InfoPages.animation(it) }` and `ValueAnimator.areAnimatorsEnabled()`. No SDK version check (minSdk 30,
  `gradle/libs.versions.toml:12`; both classes are API 28).
- FILES: `android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/howitworks/PictureChoice.kt` (new),
  `android/ui/src/main/kotlin/dev/breaker/dictation/ui/render/InfoPictures.kt`,
  `android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/howitworks/HowItWorksHostView.kt`,
  `android/ui/src/test/kotlin/dev/breaker/dictation/ui/screen/howitworks/PictureChoiceTest.kt` (new),
  `android/ui/src/test/kotlin/dev/breaker/dictation/ui/screen/howitworks/InfoPicturesRulesTest.kt` (new).
- NEEDS: B3 (`InfoPages.animation`, called).
- DONE-WHEN: `PictureChoiceTest`: the four cases (true,true) -> GIF; (true,false), (false,true), (false,false) -> PNG.
  `InfoPicturesRulesTest` (source text of `InfoPictures.kt` and `HowItWorksHostView.kt`, raw text with comments taken
  out): holds `ImageDecoder.decodeDrawable`, `AnimatedImageDrawable`, `.start()`, `BitmapFactory.decodeByteArray` (the
  fallback), `onDetachedFromWindow`, `pictureKind(`; the host holds `InfoPages.animation` and
  `ValueAnimator.areAnimatorsEnabled()`; no `Build.VERSION.SDK_INT` in either file. Each rule has a control: the rule
  run on a text with that token removed must fail. RED FIRST: `PictureChoiceTest` fails before `PictureChoice.kt`
  exists; the rules test fails on today's `InfoPictures.kt` (no `ImageDecoder`). Emulator check (owed, by the gate, not a
  unit test): the app's How it works shows section `history` (`hiw-03-history`) moving: two screenshots one second
  apart differ inside the picture; with "Remove animations" on, they are equal.

Step B5: the app file keeps the GIFs (owned by `android_app`)
- DO: in `android/app/build.gradle.kts:83` change the packaging rule to
  `resources { excludes += listOf("info-pages/*.js") }` (the GIFs stay in; every script of the module, `info-pages.js`
  and `about-layout.js`, stays out). Turn `tests/unit/tools/test_app_leaves_the_gifs_out.py` round: rename it
  `test_app_keeps_the_gifs.py`; `LEFT_OUT = ("info-pages/*.js",)`; in `problems_of`, a GIF is now REQUIRED for every
  picture that has one in the source (`"<name> is missing from the app"`), and any `.js` below `info-pages/` is a
  problem; the module docstring says so.
- FILES: `android/app/build.gradle.kts`, `tests/unit/tools/test_app_leaves_the_gifs_out.py` (removed by `git mv` to
  the new name; no recursive delete), `tests/unit/tools/test_app_keeps_the_gifs.py`.
- NEEDS: nothing (the GIFs are in the source already).
- DONE-WHEN: `test_the_build_file_keeps_the_gifs_and_leaves_the_scripts_out` reads the build file: `info-pages/*.js` is
  excluded and no exclude pattern matches `info-pages/pictures/hiw-01-home.gif`. `TheReadingFiresTest` cases: a made-up
  name list with no GIF reports each missing GIF; one with `info-pages/about-layout.js` reports it. RED FIRST: the new
  build-file test runs against today's line 83 and fails ("the GIFs are left out"). With `BREAKER_APK` set to a built
  app file, the ten GIFs are inside it (run by the gate on the release build, named in its verdict).

Step B6: the app's About draws the shared layout
- DO: everything in the android/ui card, "About, Round 2: what the screen draws" and "names and behaviour": the new
  `LinkedText` node and its drawing in `render/ScreenRenderer.kt`; `AboutScreen.render` builds the parts in
  `AboutLayout.PARTS` order with the ids written there; the "Your setup" card with the status chip; the four outlined
  buttons; the license panel from `AboutLayout.LICENSES` with `Box(onClick)` rows holding a wrapping `Label`;
  `AboutActions.open(url)`; `AboutLicences` without `names`; `AboutHostView` opens only `REPO_URL` and `ISSUES_URL` and
  shows `AboutTexts.LINK_FAILED` on `ActivityNotFoundException`; `modelNotices` is no longer drawn; `AboutTexts` keeps
  only what the card lists.
- FILES: `android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/Screen.kt`,
  `android/ui/src/main/kotlin/dev/breaker/dictation/ui/render/ScreenRenderer.kt`, every file in
  `android/ui/src/main/kotlin/dev/breaker/dictation/ui/screen/about/`, `android/ui/src/main/kotlin/dev/breaker/dictation/ui/SettingsEntry.kt`
  (KDoc of `createAboutView` only: `modelNotices` not drawn), and the tests in
  `android/ui/src/test/kotlin/dev/breaker/dictation/ui/screen/about/` (today twelve files; `AboutNoticesTest.kt` and
  `AboutNoticeLabelsTest.kt` change to assert NO notice line; the rest follow the new ids), plus new
  `AboutLayoutDrawTest.kt`, `AboutLinkTest.kt`, `AboutLicencePanelTest.kt` in that folder and
  `android/ui/src/test/kotlin/dev/breaker/dictation/ui/render/LinkedTextRulesTest.kt`.
- NEEDS: B2 (the words), B3 (`AboutLayout`, called).
- DONE-WHEN:
  - `AboutLayoutDrawTest`: the top-level node ids after the title bar are, in order, `about.part.intro`, privacy heading
    and paragraph, `about.part.setup`, credits heading and paragraph, the four `about.button.*` in `BUTTONS` order,
    `about.part.convoy` (with the `about.gap.*` spacers between parts); the setup card's children for full facts are
    title, app version, server version, the address row (Label + TagPill), the check row; with address null the
    address row is absent; with `connected` true/false/null the chip words and colours are the three of the card;
    the version name blank -> no app-version row. No node anywhere has text containing `Apache`, `CC BY`, `NOTICE` or a
    `modelNotices` entry while the panel is closed (screen built WITH a notice given, to prove it is ignored).
  - `AboutLicencePanelTest`: closed -> no licence rows; after `LICENCES` -> eleven rows, titles equal `AboutLayout.LICENSES`
    titles in order, every row a `Box` with `onClick` and a `Label` with `caps == false`; a tap on row 2 shows the read
    text under row 2; a second tap hides it; a tap on another row moves the text; `read` answering null shows
    `AboutLayout.LICENSE_UNREADABLE`; the panel sits directly after `about.button.licenses`.
  - `AboutLinkTest`: the intro is a `LinkedText` with `linkStart` = index of `MrTrenchTrucker` and `linkLength` 15, intent
    `About("OPEN:https://github.com/MrTrenchTrucker/breaker")`; the three link buttons carry `OPEN:<their url>`; the
    host's url check accepts the two known urls and refuses `OPEN:https://example.com`, `OPEN:` and
    `OPEN:javascript:alert(1)` (a plain-Kotlin `isKnownLink(url)` in `AboutActions`, so it is testable).
  - `LinkedTextRulesTest` (source text of `ScreenRenderer.kt`, with a firing control): `LinkedText` is drawn with
    `ClickableSpan` and `LinkMovementMethod`; a bad range falls back to plain text (pinned as text, no JVM view).
  - `AboutLookTest` keeps: one raised button at most, and it is in the setup card.
  - RED FIRST: `AboutLayoutDrawTest` and `AboutLicencePanelTest` run on today's screen and fail (today the notice line is
    drawn, rows are file names drawn in the TEXT kit). Emulator check (owed): a screenshot of About, top and bottom,
    shows the order, the chip next to the address, readable wrapped license names; a tap on "Report a problem" opens
    the browser at the issues page.

Step B7: the website's About draws the shared layout
- DO: everything in the web-fe card, "Round 2: About": `js/about-page.js` (new `mountAboutPage` arguments, the parts,
  the setup card with the status chip and Check for updates, the four buttons, the license panel); `js/info-mounts.js`
  (`servedNotice`, `loadNotice(file)`, `loadRelease`, `origin`); `js/site-page.js:165` passes `origin: location.origin`;
  `build.gradle.kts` `copyInfoPages` serves `notices/LICENSE.txt`, `notices/NOTICE.txt`, `notices/licenses/*` and no
  longer `NOTICE.txt`; `css/about-look.css` adds the classes the card lists. Update the import map hashes of the
  changed modules in `index.html` and `signin.html`.
- FILES: `server/modules/web-fe/src/main/resources/web/js/about-page.js`, `.../js/info-mounts.js`, `.../js/site-page.js`,
  `.../css/about-look.css`, `.../index.html`, `.../signin.html`, `server/modules/web-fe/build.gradle.kts`,
  `tools/assemble_weblibs_test_tree.py`, `tests/unit/tools/test_served_info_pages.py`, and the tests
  `server/modules/web-fe/src/test/js/about-page.test.mjs`, `about-licences.test.mjs`, `info-mounts.test.mjs`,
  `info-routes.test.mjs`, `site-page.test.mjs` (only the About mount line), plus new `about-layout-web.test.mjs` in the
  same folder.
- NEEDS: B1 (the eleventh served file), B2 (the words), B3 (`about-layout.js`, imported).
- DONE-WHEN:
  - `about-layout-web.test.mjs` (a fake document, as the existing About tests use): after `ready`, the children of the
    root in order are `h1`, the intro `p` (holding an `a.about-link` with `href` the repo url, `target="_blank"`,
    `rel="noopener noreferrer"`, text `MrTrenchTrucker`), the Privacy `h2` and `p`, `section.about-card`, the Credits
    `h2` and `p`, three `a.button` with the labels and urls of `ABOUT_BUTTONS` in order, the licenses `button`, the
    hidden panel, the convoy `p`. The setup card holds "Your setup", the address row and Check for updates; the
    server version row only when `loadVersion` answers a tag.
  - Status chip: `loadRelease` answering `{kind:'release',...}` -> `data-state="connected"` and `Connected`;
    `{kind:'none'}` -> connected; `{kind:'failed'}` -> `not-connected`, `Not connected`; before it answers ->
    `checking`. An answer after `dispose()` changes nothing.
  - Check for updates: one press while a check runs calls `loadRelease` once; the three answers give the three texts; a
    `release` answer adds an `a` with `href="#download"` and text `Get the App`.
  - Panel: the licenses button toggles `hidden` and `aria-expanded`; eleven `button.about-licence-row` with the titles
    of `ABOUT_LICENSES` in order; a row press calls `loadNotice` with that row's `file`; the text shows in
    `pre.about-notice` right under the row; a second press hides it; a rejected read shows
    `This license could not be read.` and the next press reads again; no text of any license is in the page before a
    press. No element anywhere uses `innerHTML` (the existing hostile-text test pattern: a title `<b>x</b>` stays text).
  - `info-mounts.test.mjs`: `servedNotice('LICENSE') === 'LICENSE.txt'`, `servedNotice('NOTICE') === 'NOTICE.txt'`,
    `servedNotice('licenses/bouncycastle.LICENSE.md')` unchanged, `servedNotice('licenses/x')` -> `licenses/x.txt`;
    `loadNotice('LICENSE')` fetches `js/info-pages/notices/LICENSE.txt` with `credentials: 'omit'`.
  - Python `test_served_info_pages.py`: the served tree holds one file per `ABOUT_LICENSES` entry under
    `js/info-pages/notices/` and no `js/info-pages/NOTICE.txt`.
  - CSS rule test (in `about-layout-web.test.mjs`, through `page-sheets.mjs`): `.about-licence-row` sets
    `text-transform: none` and `overflow-wrap: anywhere`. Control: a sheet without the rule fails it.
  - RED FIRST: the new test file runs against today's page and fails (no Source code button, `(connected)` text, one
    NOTICE `pre`). KASM check (owed, by the gate): one screenshot of About on a phone-width window.

Step B8: the whole contract, both sides together
- DO: run the tests of B1 to B7 together, then the scoped callers: `./gradlew :shared:modules:info-pages:test
  :android:ui:test`, `python3 -m unittest discover -s tests/unit/web_fe`, `python3 -m unittest discover -s tests/contract
  -t tests/contract -p test_info_pages_contract.py`, `python3 -m unittest discover -s tests/contract -t tests/contract -p
  test_web_fe_contract.py`, `python3 -m unittest discover -s tests/unit/tools -p "test_app_keeps_the_gifs.py"`,
  `python3 -m unittest discover -s tests/unit/tools -p "test_served_info_pages.py"`. The docs are ALREADY updated on
  this branch: `modules.toml` for `shared_info_pages` (`owns`, `does_not_own` and `public`, which names `AboutLayout,
  AboutPart, AboutLink, AboutButton, SetupRow, AboutLicense, about-layout.js`) and the info-pages paragraph of
  `ARCHITECTURE.md` (both pages read the shared source, About included; the app plays the GIFs). B8 does not edit
  them; it pins them. Then the gate's owed device checks (B4, B6 emulator; B7 KASM).
- FILES: `tests/contract/test_info_pages_contract.py` (one new test, `test_modules_toml_public_matches_the_code`: the
  Kotlin names in the `public` line of `shared_info_pages` in `modules.toml` equal, as a set, the public top-level
  declarations (`class`, `data class`, `enum class`, `object`, `interface`, `fun`, `val` without `internal` or
  `private`) of the files under `shared/modules/info-pages/src/main/kotlin/`, and `about-layout.js` is named; a name
  in one and not the other fails, naming it).
- NEEDS: B1 to B7.
- DONE-WHEN: every run above reports more than 0 tests and 0 failures; the new `modules.toml` test is shown red in a
  MUTANT, not on main: in a scratch copy, revert the `public` line of `shared_info_pages` to its base text at
  5beb3222 (which lacks the About names) and see the test fail naming `AboutLayout`; and a second mutant that removes
  `AboutPart` from the code's declarations (or adds a public name the line lacks) fails it too; the emulator and KASM screenshots are attached to the hand-up. Then clean up: every scratch
  tree, build copy and test container of these steps is deleted with the targeted delete tool, the same day.
