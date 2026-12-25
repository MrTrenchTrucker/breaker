# Module: shared_info_pages

Decided in ADR-065 and ADR-069. Built: the How it works source and the About source, the About layout in Kotlin and in
JavaScript, the pictures, `InfoPages.animation()`, both readers and their tests. This module owns the WHOLE About page
for both sides: its order, its words, its buttons with their targets and the list of licenses. Both sides show the GIFs.

## Purpose
One source for the two information pages the website and the app both show, How it works and About, so both sides show
the same sections, words and pictures and can never drift apart again.

## Owns
- `how-it-works.txt`: the one source of the How it works tour. Every section the website or the app shows under How it
  works lives here, in the order shown.
- `about.txt`: the one source of the About page's written parts. Four sections, in this order: `what` (what
  Breaker is), `privacy`, `credits`, `convoy` (the closing line).
- The About layout: the order of the parts of the About page, the words of the "Your setup" box, the four
  buttons with their targets, the link in the first sentence and the list of licenses with their readable names. Both
  sides draw exactly this; they fill in only the live values (versions, address, connection state, update state).
  Kotlin `AboutLayout.kt`, JavaScript `about-layout.js` (see Public Interface).
- `pictures/`: every picture a section names, as PNG, plus an optional GIF of the same base name. BOTH sides
  show the GIF when one exists; the PNG stays as the still picture (the fallback when the GIF cannot be shown, and the
  picture for a person who turned animations off).
- The Kotlin reader (`InfoPages`) that turns a page's source into sections for one platform.
- The JavaScript reader (`info-pages.js`, `parseSections`) that does the same for the website.
- The parsing rules below, stated once here; both readers follow them and one shared set of golden files holds both to
  the same output.

## Does Not Own
- Drawing the screens: the app's How it works and About screens are `android_ui` (`screen/howitworks/`,
  `screen/about/`); the website's pages are `server_web_fe` (`js/how-page.js`, `js/about-page.js`).
- The live VALUES of About: the app version, the server version, the server address, whether the server answers,
  what Check for updates and Install update do and the sentences they show (`android_ui` with the app wiring;
  `server_web_fe` on the website). The rows, their order, their fixed words and the buttons are this
  module's (the About layout); the screens fill the values in.
- The license notice files themselves (the repo's `LICENSE`, `NOTICE`, `licenses/`, `tools/sherpa-asr/licenses/` and the `LICENSE` of each web library; the app's copies in
  `android/app/src/main/assets/notices/`). This module owns only the list that names them (`AboutLayout.LICENSES`).
- Opening a link: each side opens a button's target its own way (the app with an Android view intent, the website
  with a link).
- Serving files: `server_web_fe` copies `src/main/resources/info-pages/` into its served tree at assemble time (the way
  it copies `shared/modules/web-libs`) and keeps its own hash list for what it serves.
- The first-run permission pages (`android_ui` first-run flow): they are not the tour.
- Any network fetch: the app reads the copy inside its own jar; the website reads the copy it serves itself.

## Public Interface
Files (paths inside `src/main/resources/info-pages/`):
- `how-it-works.txt` and `about.txt`: UTF-8, LF line ends, no BOM. One grammar for both, line by line:
  - An optional first line starting `#!` is a comment and is skipped.
  - A section starts with a line `## <id>`; `<id>` is lower-case letters, digits and `-`, 1 to 40 characters, unique
    within its file.
  - Then exactly these four header lines, in this order: `title: <text>` (1 to 80 characters, a character outside the
    basic plane counts as one; empty after the colon means the section is drawn without a heading), `platforms: <list>`
    (`app`, `web`, or `app web`, separated by one space), `picture: <base name>` (letters, digits, `-`; empty after the
    colon means no picture), `alt: <text>` (what the still PNG shows, read aloud to a person who cannot see it; needed
    when `picture:` names a picture, and empty when it does not).
  - A header value stands after the colon and exactly one space, and neither starts nor ends with a space. An empty
    header ends at its colon.
  - Then one empty line with no space in it, then the body: one or more paragraphs, each one or more non-empty lines;
    paragraphs are
    separated by exactly one empty line; the lines of one paragraph are joined with one space.
  - A line that starts with `## ` always begins a section, and a body line may not start with `#!` (`BAD_HEADER`).
  - Two empty lines in a row inside a body are an empty paragraph (`EMPTY_BODY`). Inside a body a line of
    spaces or tabs is an empty line.
  - A file whose first line (after the optional comment) is not a section line is refused (`BAD_HEADER`, no section).
  - The body ends at the next `## ` line or at the end of the file. Trailing empty lines are ignored.
  - Text is plain Unicode (emoji allowed, for example the closing convoy line of About); no HTML, no Markdown markup.
- `pictures/<base name>.png`: required for every picture a section names. `pictures/<base name>.gif`: optional,
  shown on both sides. It holds at least two frames. Size budget: one GIF at most 2,000,000 bytes, all GIFs together at most 8,000,000
  bytes; a GIF has the same width and height as its PNG (432 x 828 for all ten). Measured: ten GIFs,
  5,724,034 bytes together, the largest `hiw-03-history.gif` 1,642,779 bytes, then `hiw-06-wake.gif` 1,396,918.
- `about.txt`: exactly the lines of the block below with the block's two-space indent taken off (UTF-8, LF,
  no BOM, one LF after the last line; each paragraph is one line):
  ```
  #! The About page of the app and of the website. The order of the page is the About layout's; this file holds the words.
  ## what
  title:
  platforms: app web
  picture:
  alt:

  Breaker is a self-hosted voice-to-text transcription service built by MrTrenchTrucker, a professional driver with 19 years on the road, to take the pain out of typing for traveling professionals and everyone else.

  ## privacy
  title: Privacy
  platforms: app web
  picture:
  alt:

  Your History on the server is sealed with your own key. The server cannot read it.

  ## credits
  title: Credits
  platforms: app web
  picture:
  alt:

  Speech to text: Parakeet TDT 0.6B v3 by NVIDIA and Zipformer by k2-fsa, run by sherpa-onnx; the speech service on your server; voice control by the sherpa-onnx keyword spotter.

  ## convoy
  title:
  platforms: app web
  picture:
  alt:

  🚛 🚛 🚛 🚛 🚛 🚛
  ```
  The first sentence, the privacy sentence and the credits line are the project owner's words
  (`docs/round2/RULINGS.md`). `tests/contract/test_info_pages_contract.py` holds the file to this block.

Kotlin (package `dev.breaker.shared.infopages`, file `src/main/kotlin/dev/breaker/shared/infopages/InfoPages.kt`):
- `enum class InfoPage(val fileName: String) { HOW_IT_WORKS("how-it-works.txt"), ABOUT("about.txt") }`
- `enum class InfoPlatform { APP, WEB }`
- `data class InfoSection(val id: String, val title: String?, val paragraphs: List<String>, val picture: String?, val alt: String?)`:
  fields in this order; `title` is null when the header is empty; `picture` is the base name or null; `alt` is the text of
  the picture, null exactly when `picture` is.
- `enum class InfoPagesError { MISSING_SOURCE, BAD_HEADER, BAD_ID, DUPLICATE_ID, UNKNOWN_PLATFORM, EMPTY_BODY, MISSING_PICTURE }`:
  the closed list of reasons.
- `class InfoPagesException(val reason: InfoPagesError, val sectionId: String?) : RuntimeException`: thrown by the
  reader; `message` is free text, `reason` is from the closed list.
- `object InfoPages`:
  - `fun sections(page: InfoPage, platform: InfoPlatform): List<InfoSection>`: reads `/info-pages/<page.fileName>` from
    the class path and returns `parse(text, platform, ::pictureExists)`. A missing source throws
    `InfoPagesException(MISSING_SOURCE, null)`.
  - `fun picture(baseName: String): ByteArray`: the PNG bytes of `/info-pages/pictures/<baseName>.png` from the class
    path; a missing file throws `InfoPagesException(MISSING_PICTURE, null)`.
  - `fun animation(baseName: String): ByteArray?`: the GIF bytes of `/info-pages/pictures/<baseName>.gif`
    from the class path, or `null` when there is no such file. It never throws for a missing GIF (a GIF is optional).
    It does not check that the bytes are a GIF; the screen falls back to the PNG when they cannot be decoded.
  - `fun parse(text: String, platform: InfoPlatform, pictureExists: (String) -> Boolean): List<InfoSection>`: the rules
    above on a given text; returns the sections whose `platforms` include `platform`, in file order. Checks run in this
    order per section and stop at the first broken rule: header lines (`BAD_HEADER`), id (`BAD_ID`, then
    `DUPLICATE_ID`), platforms (`UNKNOWN_PLATFORM`), body (`EMPTY_BODY`), picture present (`MISSING_PICTURE`). Every
    section is checked, also the ones the platform does not show.

JavaScript (file `src/main/resources/info-pages/info-pages.js`, an ES module with no imports):
- `export function parseSections(text, platform)`: `platform` is `'app'` or `'web'`, anything else throws a `TypeError`;
  returns a frozen array of frozen
  objects `{ id, title, paragraphs, picture, alt }` (`title`, `picture` and `alt` a string or `null`) in file order, the same
  sections the Kotlin reader returns for that text and platform. On a broken rule it throws an `Error` whose `reason`
  property is the reason name as a string (`'BAD_HEADER'`, ...) and whose `sectionId` is the id or `null`. It does not
  check picture files (the website checks them when it loads them), so `MISSING_PICTURE` never comes from it.

Kotlin, file `src/main/kotlin/dev/breaker/shared/infopages/AboutLayout.kt` (same package). Every name
public, every value exactly as written:
- `enum class AboutPart(val sectionId: String?)`, entries in this order: `INTRO("what")`, `PRIVACY("privacy")`,
  `SETUP(null)`, `CREDITS("credits")`, `BUTTONS(null)`, `CONVOY("convoy")`. A part with a `sectionId` draws that
  section of `about.txt` (its title as a short heading when not null, then its paragraphs). `SETUP` draws the "Your
  setup" box; `BUTTONS` draws the four buttons, and the license panel opens directly under the last of them.
- `data class AboutLink(val word: String, val url: String)`: fields in this order.
- `enum class AboutButton(val id: String, val label: String, val url: String?)`, entries in this order:
  - `SOURCE_CODE("source-code", "Source code on GitHub", "https://github.com/MrTrenchTrucker/breaker")`
  - `REPORT_PROBLEM("report-problem", "Report a problem", "https://github.com/MrTrenchTrucker/breaker/issues")`
  - `SHARE_AND_STAR("share-and-star", "Share and star on GitHub", "https://github.com/MrTrenchTrucker/breaker")`
  - `LICENSES("licenses", "Open source licenses", null)`: `url` null means it opens the license panel in place.
- `enum class SetupRow(val id: String, val platforms: Set<InfoPlatform>)`, entries in this order:
  `APP_VERSION("app-version", setOf(InfoPlatform.APP))`, `SERVER_VERSION("server-version", setOf(InfoPlatform.APP, InfoPlatform.WEB))`,
  `SERVER_ADDRESS("server-address", setOf(InfoPlatform.APP, InfoPlatform.WEB))`,
  `CHECK_FOR_UPDATES("check-for-updates", setOf(InfoPlatform.APP, InfoPlatform.WEB))`,
  `INSTALL_UPDATE("install-update", setOf(InfoPlatform.APP))`.
- `data class AboutLicense(val title: String, val file: String)`: `title` is the readable name drawn on the row;
  `file` is the path below the notices folder (the app's `assets/notices/`, the website's `js/info-pages/notices/`).
- `object AboutLayout`:
  - `const val REPO_URL: String = "https://github.com/MrTrenchTrucker/breaker"`
  - `const val ISSUES_URL: String = "https://github.com/MrTrenchTrucker/breaker/issues"`
  - `val INTRO_LINK: AboutLink = AboutLink("MrTrenchTrucker", REPO_URL)`: the word of the `what` paragraph that is a
    link to the repo.
  - `val PARTS: List<AboutPart>`: `AboutPart.entries`, in declaration order.
  - `val BUTTONS: List<AboutButton>`: `AboutButton.entries`, in declaration order.
  - The fixed words, exactly: `const val SETUP_TITLE = "Your setup"`, `const val APP_VERSION_LABEL = "App version"`,
    `const val SERVER_VERSION_LABEL = "Server version"`, `const val SERVER_ADDRESS_LABEL = "Server address"`,
    `const val CONNECTED = "Connected"`, `const val NOT_CONNECTED = "Not connected"`,
    `const val CHECKING_CONNECTION = "Checking the connection..."`, `const val CHECK_FOR_UPDATES = "Check for updates"`,
    `const val INSTALL_UPDATE = "Install update"`, `const val LICENSE_UNREADABLE = "This license could not be read."`.
    A value row is drawn as `<label>: <value>` (one colon, one space).
  - `val LICENSES: List<AboutLicense>`, exactly these, in this order (Breaker's license first, the Parakeet
    notice second, then NOTICE, then the rest by title; the very long notices of ONNX Runtime last, so that no row
    stands below them):
    1. `AboutLicense("Breaker: Apache License 2.0", "LICENSE")`
    2. `AboutLicense("Parakeet TDT 0.6B v3 by NVIDIA: CC BY 4.0", "licenses/parakeet-tdt-0.6b-v3.NOTICE.txt")`
    3. `AboutLicense("Notices for the parts Breaker uses", "NOTICE")`
    4. `AboutLicense("Apache Commons Codec", "licenses/commons-codec.NOTICE.txt")`
    5. `AboutLicense("Apache Commons Compress", "licenses/commons-compress.NOTICE.txt")`
    6. `AboutLicense("Apache Commons IO", "licenses/commons-io.NOTICE.txt")`
    7. `AboutLicense("Apache Commons Lang", "licenses/commons-lang.NOTICE.txt")`
    8. `AboutLicense("Bouncy Castle", "licenses/bouncycastle.LICENSE.md")`
    9. `AboutLicense("JSON for Modern C++: MIT License", "tools/sherpa-asr/licenses/nlohmann-json.LICENSE.txt")`
    10. `AboutLicense("kaldi-decoder: Apache License 2.0", "tools/sherpa-asr/licenses/kaldi-decoder.LICENSE.txt")`
    11. `AboutLicense("kaldi-native-fbank: Apache License 2.0", "tools/sherpa-asr/licenses/kaldi-native-fbank.LICENSE.txt")`
    12. `AboutLicense("kaldifst: Apache License 2.0", "tools/sherpa-asr/licenses/kaldifst.LICENSE.txt")`
    13. `AboutLicense("KISS FFT: BSD 3-Clause License", "tools/sherpa-asr/licenses/kissfft.LICENSE.txt")`
    14. `AboutLicense("noble-ciphers (website): MIT License", "shared/modules/web-libs/noble-ciphers/LICENSE")`
    15. `AboutLicense("noble-curves (website): MIT License", "shared/modules/web-libs/noble-curves/LICENSE")`
    16. `AboutLicense("noble-hashes (website): MIT License", "shared/modules/web-libs/noble-hashes/LICENSE")`
    17. `AboutLicense("ONNX Runtime: MIT License", "tools/sherpa-asr/licenses/onnxruntime.LICENSE.txt")`
    18. `AboutLicense("OpenFst: Apache License 2.0", "tools/sherpa-asr/licenses/openfst.LICENSE.txt")`
    19. `AboutLicense("sherpa-onnx: Apache License 2.0", "tools/sherpa-asr/licenses/sherpa-onnx.LICENSE.txt")`
    20. `AboutLicense("simple-sentencepiece: Apache License 2.0", "tools/sherpa-asr/licenses/simple-sentencepiece.LICENSE.txt")`
    21. `AboutLicense("SLF4J API", "licenses/slf4j-api.LICENSE.txt")`
    22. `AboutLicense("SQLite JDBC driver", "licenses/sqlite-jdbc.LICENSE.txt")`
    23. `AboutLicense("SQLite JDBC driver: Zentus license", "licenses/sqlite-jdbc.LICENSE.zentus.txt")`
    24. `AboutLicense("ONNX Runtime: third-party notices", "tools/sherpa-asr/licenses/onnxruntime.ThirdPartyNotices.txt")`
    Each names a file of the repo root (`LICENSE`, `NOTICE`, `licenses/*`, `tools/sherpa-asr/licenses/*` for what
    the speech engine in the app is built from, and `shared/modules/web-libs/<library>/LICENSE` for each library the
    website serves; libsodium is not served and has no row), byte-equal to its copy below the app's
    `assets/notices/`. The text of entry 2 is the `notice` of the registry's `parakeet` entry
    (`shared/modules/model-registry`, `ModelRegistry.kt`) followed by one LF.
  - `fun setupRows(platform: InfoPlatform): List<SetupRow>`: the entries of `SetupRow` whose `platforms` hold
    `platform`, in declaration order. APP: all five; WEB: `SERVER_VERSION`, `SERVER_ADDRESS`, `CHECK_FOR_UPDATES`.
  - `fun section(part: AboutPart, sections: List<InfoSection>): InfoSection?`: the first section whose `id` equals
    `part.sectionId`; `null` when `part.sectionId` is null or no section has that id.
  - `fun linkStart(text: String): Int`: the index of the first `INTRO_LINK.word` in `text`, or `-1` when it is not
    there. The link covers `INTRO_LINK.word.length` characters from that index.
- Errors: the About layout throws nothing. Its closed list of reasons is empty. A missing section draws nothing for
  that part, and a missing link word draws the paragraph as plain text; the contract test keeps both
  out of `about.txt`.

JavaScript, file `src/main/resources/info-pages/about-layout.js` (an ES module with no imports). Every
value equal to the Kotlin one of the same meaning; one golden file, `tests/fixtures/info-pages/about-layout.json`,
holds the values both test sets compare against:
- `export const ABOUT_PARTS`: frozen array of frozen `{ id, sectionId }` in this order: `{ id: 'intro', sectionId: 'what' }`,
  `{ id: 'privacy', sectionId: 'privacy' }`, `{ id: 'setup', sectionId: null }`, `{ id: 'credits', sectionId: 'credits' }`,
  `{ id: 'buttons', sectionId: null }`, `{ id: 'convoy', sectionId: 'convoy' }`. (`id` is the Kotlin entry name in lower case.)
- `export const REPO_URL`, `export const ISSUES_URL`: the two strings above.
- `export const INTRO_LINK`: frozen `{ word: 'MrTrenchTrucker', url: REPO_URL }`.
- `export const ABOUT_BUTTONS`: frozen array of frozen `{ id, label, url }`, the four `AboutButton` entries in order
  (`url` `null` for `licenses`).
- `export const SETUP_ROWS`: frozen array of frozen `{ id, platforms }` (`platforms` a frozen array of `'app'`/`'web'`),
  the five `SetupRow` entries in order.
- `export const ABOUT_WORDS`: frozen object with the keys `setupTitle`, `appVersionLabel`, `serverVersionLabel`,
  `serverAddressLabel`, `connected`, `notConnected`, `checkingConnection`, `checkForUpdates`, `installUpdate`,
  `licenseUnreadable`, holding the Kotlin constants of the same meaning, in that order.
- `export const ABOUT_LICENSES`: frozen array of frozen `{ title, file }`, the same entries in order.
- `export function setupRows(platform)`: `platform` is `'app'` or `'web'`, anything else throws a `TypeError`;
  returns a frozen array of the `SETUP_ROWS` entries whose `platforms` include it, in order.
- `export function aboutSection(partId, sections)`: the first section whose `id` equals the part's `sectionId`, or
  `null` (also for an unknown `partId` and for a part with no `sectionId`).
- `export function linkStart(text)`: `text.indexOf(INTRO_LINK.word)` (so `-1` when absent); a non-string throws a `TypeError`.

## Depends On
- shared (registered in modules.toml): the enclosing package only; no code is called.

## Invariants
- Exactly one source per page: `how-it-works.txt` and `about.txt`. No How it works or About
  sentence lives in the main sources of the two pages (the app's `HowItWorksTexts.kt` keeps only the
  title of the page, `AboutTexts.kt` only the title, the version line, the updater sentences and the sentence for a link that cannot be opened;
  the setup-box words, button labels and license names are in the About layout). The first-run pages keep their own words. Tests write the words out, the words of
  the pictures too, so a changed sentence turns them red.
- The Kotlin reader and the JavaScript reader return equal sections for the same text and platform: the golden files in
  `tests/fixtures/info-pages/` (inputs and one expected output per platform) are read by both test sets.
- Every picture a section names exists as PNG in `pictures/`.
- Every GIF in `pictures/` has a PNG of the same base name, the same width and height as it, at least two frames, and
  keeps to the size budget above (2,000,000 bytes each, 8,000,000 together).
- Both screens draw the About parts in `AboutLayout.PARTS` order, the buttons in `AboutLayout.BUTTONS` order,
  the setup rows of `setupRows(platform)` in order and the license rows of `AboutLayout.LICENSES` in order, with the
  words of this module. No license text, notice or license name stands on the page outside the panel that the
  "Open source licenses" button opens.
- `about.txt` holds exactly the sections `what`, `privacy`, `credits`, `convoy`, in that order, and the `what`
  paragraph holds `INTRO_LINK.word` exactly once. It holds no license sentence (no "Apache License", "CC BY", "NOTICE").
- Every `AboutLicense.file` exists below the repo root and below `android/app/src/main/assets/notices/`,
  byte-equal; every file of `licenses/` and `tools/sherpa-asr/licenses/`, there and below the app's folder, and the `LICENSE` of every library the website serves has an entry; and
  every registry model `notice` text equals the text of one listed file (without its final LF).
- The Kotlin layout and `about-layout.js` hold equal values: both test sets compare them to
  `tests/fixtures/info-pages/about-layout.json`.
- The module reads nothing outside its own jar resources and makes no network call.
- No Android, AndroidX or kotlinx import in the Kotlin sources; no import in the JavaScript files (`info-pages.js` and
  `about-layout.js`).
- Both screens insert titles and paragraphs as text, never as HTML.

## Test Locations
- Unit (Kotlin): `shared/modules/info-pages/src/test/kotlin/dev/breaker/shared/infopages/`. Run: `./gradlew :shared:modules:info-pages:test`
- Unit (JavaScript, node): `tests/unit/shared/info-pages/` (node test files that import `info-pages.js` and `about-layout.js`,
  each with a Python runner beside it).
- Golden files shared by both: `tests/fixtures/info-pages/`; `about-layout.json` there holds the values of the layout.
- The layout and `animation()`: `AboutLayoutTest.kt` and `InfoPagesAnimationTest.kt` in the Kotlin folder above,
  `tests/unit/shared/info-pages/about-layout.test.mjs`; the words of `about.txt`, the license list, the GIF budget and
  the public list of `modules.toml` are checked in `tests/contract/test_info_pages_contract.py`.
- Contract: `tests/contract/test_info_pages_contract.py`. Run: python3 -m unittest discover -s tests/contract -t tests/contract -p test_info_pages_contract.py

## Test Requirement
Every test added or touched for this module must be proven to fail loudly:
break the protected behavior on purpose, confirm the test fails and says why,
then restore the code. A test that only ever passes proves nothing. This
applies to every tier and invariant listed above, not only the ones that seem
fragile.

## Known Gotchas
- The website must insert titles and paragraphs with `textContent`, never `innerHTML` (plain text by rule; the site's
  hostile-text tests apply).
- `server_web_fe` serves this folder at `js/info-pages/`. The copied `info-pages.js` needs its entry in the import maps
  of `index.html` and `signin.html` (`tools/check_web_sri.py`) in the same commit, or the site refuses it. An import map
  holds scripts only: the `.txt` files and the pictures stand in the signed list of the served files
  (`write-web-manifest.py`).
- The app file keeps the `.gif` files and leaves out every `.js` file of the module (`packaging` in
  `android/app/build.gradle.kts`, `info-pages/*.js`); `tests/unit/tools/test_app_keeps_the_gifs.py` holds that rule. The
  ten GIFs are about 5.7 MB of the app file (ADR-069 names "about 3 MB" for the two largest only).
- Pictures inside a JVM library jar are read on Android through `InfoPages.picture()` and `InfoPages.animation()`
  (class-path resources), not from `res/drawable`; keep them within the size budget.
- `about-layout.js` is a second script the website serves from this folder: it needs its own entry in the import maps
  of `index.html` and `signin.html` (`tools/check_web_sri.py`) in the same commit, like `info-pages.js`.
- A byte order mark: both readers refuse it in the text they are given, but a browser takes it off a fetched text before the
  reader sees it. The contract test keeps it out of the two sources.
- The About closing line is a row of truck emoji: the app's font must draw them (check on the emulator screenshot).
