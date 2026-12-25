# Info Pages

One source for the two information pages that the website and the Breaker app both show: **How it works** and
**About**. Both sides read the same words and pictures, so the two can not drift apart (ADR-065).

Full module card: `AGENTS.md` in this folder. The card is the rule; this file explains.

## Status

Built: both sources, the About layout for both sides, the pictures, the two readers and their tests. This module owns the
whole About page for the app and the website; the screens only fill in the live values (ADR-069).

## The About page

Top to bottom, the same on the app and the website (`AboutLayout.PARTS` / `ABOUT_PARTS`):

1. **What Breaker is** (section `what`, no heading). The word MrTrenchTrucker is a link to
   https://github.com/MrTrenchTrucker/breaker.
2. **Privacy** (section `privacy`, heading "Privacy").
3. **Your setup**: a card with these rows, in order. App: App version, Server version, Server address with a
   Connected / Not connected chip next to it, Check for updates, Install update. Website: Server version, Server
   address with its chip, Check for updates. Each side fills in its own values; a row with no value is left out.
4. **Credits** (section `credits`, heading "Credits"): the speech engines by name.
5. **Buttons**, in this order: "Source code on GitHub" (the repo), "Report a problem" (the repo's issues), "Share and
   star on GitHub" (the repo), "Open source licenses".
6. **Open source licenses** opens a panel in place, right under its button: one row per license with a readable name
   (for example "Apache Commons Compress"), never an upper-case file name, wrapped and never cut off. A tap on a row
   shows its text under it. Breaker's Apache License 2.0 is first, the Parakeet notice (CC BY 4.0) second. Nothing
   about licenses stands anywhere else on the page.
7. **The truck convoy line** (section `convoy`) last.

The words of parts 1, 2, 4 and 7 are in `about.txt`; the words of parts 3, 5 and 6 are in `AboutLayout.kt` and
`about-layout.js`, which hold equal values (one golden file holds both to it).

## Moving pictures

A section's picture is a PNG, plus a GIF of the same name when there is one. Both sides show the GIF; the PNG is the
still picture, shown when the GIF cannot be decoded and when the person turned animations off. Budget: 2,000,000 bytes
per GIF and 8,000,000 for all of them (ten GIFs, 5,724,034 bytes), and every GIF has at least two frames.

## Files

| File | What it is |
|------|------------|
| `src/main/resources/info-pages/how-it-works.txt` | The tour: every section, its title, which platform shows it, its picture with the words that describe it, and its paragraphs. |
| `src/main/resources/info-pages/about.txt` | About's written parts: what Breaker is, privacy, credits, the closing line. |
| `src/main/resources/info-pages/pictures/*.png` | The pictures the sections name (PNG for both; an optional `.gif` of the same name animates on both). |
| `src/main/resources/info-pages/about-layout.js` | The About layout for the website (`ABOUT_PARTS`, `ABOUT_BUTTONS`, `SETUP_ROWS`, `ABOUT_WORDS`, `ABOUT_LICENSES`). |
| `src/main/kotlin/dev/breaker/shared/infopages/AboutLayout.kt` | The About layout for the app (`AboutLayout`, `AboutPart`, `AboutButton`, `SetupRow`, `AboutLicense`, `AboutLink`). |
| `src/main/resources/info-pages/info-pages.js` | The website's reader: `parseSections(text, platform)`. |
| `src/main/kotlin/dev/breaker/shared/infopages/InfoPages.kt` | The app's reader: `InfoPages.sections(page, platform)`, `InfoPages.picture(name)` and `InfoPages.animation(name)`. |
| `src/main/kotlin/dev/breaker/shared/infopages/InfoPagesParser.kt` | The rules of the format in Kotlin, used by `InfoPages` only. |

Edit the text in the `.txt` files and nowhere else. The tests of the two pages write the words out, so a changed sentence
turns them red: change them together.

## How the two sides get it

- **App:** `android/ui` depends on this module and reads the sections and pictures from the jar on the phone, so both
  pages work offline. The app file keeps the GIFs and leaves the `.js` files out.
- **Website:** `server/modules/web-fe` copies `src/main/resources/info-pages/` into its served tree when it assembles,
  the same way it copies the vendored web libraries, and its pages read the `.txt` files with `info-pages.js`.
  It also serves the license files of `AboutLayout.LICENSES` under `js/info-pages/notices/`.

## The source format, in short

```
#! How it works. A line like this one is a comment.
## get-the-app
title: Get the app
platforms: web
picture:
alt:

To download the app from your own server, open Get the App in the menu of this website.

## talk
title: Talk and get your text
platforms: app web
picture: hiw-02-talk
alt: The start page of the app after a recording, with the spoken words under Last transcript.

Tap the microphone and talk, then tap it again when you are done.
```

The exact rules (ids, header order, paragraphs, empty titles, errors) are on the card.

## Tests

```
./gradlew :shared:modules:info-pages:test
python3 -m unittest discover -s tests/unit/shared/info-pages    # the node tests of info-pages.js and about-layout.js
python3 -m unittest discover -s tests/contract -t tests/contract -p test_info_pages_contract.py
```

Both readers are held to the same golden files in `tests/fixtures/info-pages/`.
