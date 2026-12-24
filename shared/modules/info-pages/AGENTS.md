# Module: shared_info_pages

Registered 2026-12-24 by the project leader on the owner's order of that day (ADR-065). At registration the
module holds only this card, its README and its build file; the files below are built by steps 18 and 21 of the 1.0 bug
list. Facts about other modules are measured at main 673b46fe.

## Purpose
One source for the two information pages the website and the app both show, How it works and About, so both sides show
the same sections, words and pictures and can never drift apart again.

## Owns
- `how-it-works.txt`: the one source of the How it works tour. Every section the website or the app shows under How it
  works lives here, in the order shown.
- `about.txt`: the one source of the About page's written parts (what Breaker is, privacy, credits, open source, share
  and star, the closing line).
- `pictures/`: every picture a section names, as PNG (both platforms), plus an optional GIF of the same base name that
  only the website uses.
- The Kotlin reader (`InfoPages`) that turns a page's source into sections for one platform.
- The JavaScript reader (`info-pages.js`, `parseSections`) that does the same for the website.
- The parsing rules below, stated once here; both readers follow them and one shared set of golden files holds both to
  the same output.

## Does Not Own
- Drawing the screens: the app's How it works and About screens are `android_ui` (`screen/howitworks/`,
  `screen/about/`); the website's pages are `server_web_fe` (`js/how-page.js`, `js/about-page.js`).
- The live rows of About: app version and server version, server address and connection state, Check for updates and
  Install update, the Open source licenses button (`android_ui` with the app wiring; `server_web_fe` on the website).
- The license notice files themselves (the app's `assets/notices/`, the repo's NOTICE files).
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
  - Then exactly these three header lines, in this order: `title: <text>` (1 to 80 characters; empty after the colon
    means the section is drawn without a heading), `platforms: <list>` (`app`, `web`, or `app web`, separated by one
    space), `picture: <base name>` (letters, digits, `-`; empty after the colon means no picture).
  - Then one empty line, then the body: one or more paragraphs, each one or more non-empty lines; paragraphs are
    separated by exactly one empty line; the lines of one paragraph are joined with one space.
  - A body line may not start with `## ` or `#!`.
  - The body ends at the next `## ` line or at the end of the file. Trailing empty lines are ignored.
  - Text is plain Unicode (emoji allowed, for example the closing convoy line of About); no HTML, no Markdown markup.
- `pictures/<base name>.png`: required for every picture a section names. `pictures/<base name>.gif`: optional, web only.

Kotlin (package `dev.breaker.shared.infopages`, file `src/main/kotlin/dev/breaker/shared/infopages/InfoPages.kt`):
- `enum class InfoPage(val fileName: String) { HOW_IT_WORKS("how-it-works.txt"), ABOUT("about.txt") }`
- `enum class InfoPlatform { APP, WEB }`
- `data class InfoSection(val id: String, val title: String?, val paragraphs: List<String>, val picture: String?)`:
  fields in this order; `title` is null when the header is empty; `picture` is the base name or null.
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
  - `fun parse(text: String, platform: InfoPlatform, pictureExists: (String) -> Boolean): List<InfoSection>`: the rules
    above on a given text; returns the sections whose `platforms` include `platform`, in file order. Checks run in this
    order per section and stop at the first broken rule: header lines (`BAD_HEADER`), id (`BAD_ID`, then
    `DUPLICATE_ID`), platforms (`UNKNOWN_PLATFORM`), body (`EMPTY_BODY`), picture present (`MISSING_PICTURE`). Every
    section is checked, also the ones the platform does not show.

JavaScript (file `src/main/resources/info-pages/info-pages.js`, an ES module with no imports):
- `export function parseSections(text, platform)`: `platform` is `'app'` or `'web'`; returns a frozen array of frozen
  objects `{ id, title, paragraphs, picture }` (`title` and `picture` a string or `null`) in file order, the same
  sections the Kotlin reader returns for that text and platform. On a broken rule it throws an `Error` whose `reason`
  property is the reason name as a string (`'BAD_HEADER'`, ...) and whose `sectionId` is the id or `null`. It does not
  check picture files (the website checks them when it loads them), so `MISSING_PICTURE` never comes from it.

## Depends On
- shared (registered in modules.toml): the enclosing package only; no code is called.

## Invariants
- Exactly one source per page: `how-it-works.txt` and `about.txt`. Once steps 18 and 21 land, no How it works or About
  sentence lives anywhere else in the repo (the app's `HowItWorksTexts.kt` and `AboutTexts.kt` keep only the live-row
  words; the text inside `how-page.js` and `about-page.js` gives way to this module).
- The Kotlin reader and the JavaScript reader return equal sections for the same text and platform: the golden files in
  `tests/fixtures/info-pages/` (inputs and one expected output per platform) are read by both test sets.
- Every picture a section names exists as PNG in `pictures/`.
- The module reads nothing outside its own jar resources and makes no network call.
- No Android, AndroidX or kotlinx import in the Kotlin sources; no import in the JavaScript file.
- Both screens insert titles and paragraphs as text, never as HTML.

## Test Locations
- Unit (Kotlin): `shared/modules/info-pages/src/test/kotlin/dev/breaker/shared/infopages/`. Run: `./gradlew :shared:modules:info-pages:test`
- Unit (JavaScript, node): `tests/unit/shared/info-pages/` (node test files that import `info-pages.js`).
- Golden files shared by both: `tests/fixtures/info-pages/`.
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
- `server_web_fe` serves its files under a hash list (index.html integrity entries, `tools/check_web_sri.py`): the copied
  `info-pages.js` and the two `.txt` files need entries there in the same commit, or the site refuses them.
- Pictures inside a JVM library jar are read on Android through `InfoPages.picture()` (class-path resource), not from
  `res/drawable`; keep them small (the website's current `img/hiw-*.png` are the starting set).
- The About closing line is a row of truck emoji: the app's font must draw them (check on the emulator screenshot).
