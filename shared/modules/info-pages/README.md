# Info Pages

One source for the two information pages that the website and the Breaker app both show: **How it works** and
**About**. Both sides read the same words and pictures, so the two can not drift apart (ADR-065).

Full module card: `AGENTS.md` in this folder. The card is the rule; this file explains.

## Status

Built: both sources, the pictures, the two readers and their tests. The live rows of About (versions, server, update
buttons, licenses button) belong to the screens, not to this module.

## Files

| File | What it is |
|------|------------|
| `src/main/resources/info-pages/how-it-works.txt` | The tour: every section, its title, which platform shows it, its picture with the words that describe it, and its paragraphs. |
| `src/main/resources/info-pages/about.txt` | About's written parts: what Breaker is, privacy, the speech engines and the license, share and star, the closing line. |
| `src/main/resources/info-pages/pictures/*.png` | The pictures the sections name (PNG for both; an optional `.gif` of the same name animates on the website only). |
| `src/main/resources/info-pages/info-pages.js` | The website's reader: `parseSections(text, platform)`. |
| `src/main/kotlin/dev/breaker/shared/infopages/InfoPages.kt` | The app's reader: `InfoPages.sections(page, platform)` and `InfoPages.picture(name)`. |
| `src/main/kotlin/dev/breaker/shared/infopages/InfoPagesParser.kt` | The rules of the format in Kotlin, used by `InfoPages` only. |

Edit the text in the `.txt` files and nowhere else. The tests of the two pages write the words out, so a changed sentence
turns them red: change them together.

## How the two sides get it

- **App:** `android/ui` depends on this module and reads the sections and pictures from the jar on the phone, so both
  pages work offline.
- **Website:** `server/modules/web-fe` copies `src/main/resources/info-pages/` into its served tree when it assembles,
  the same way it copies the vendored web libraries, and its pages read the `.txt` files with `info-pages.js`.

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
python3 -m unittest discover -s tests/unit/shared/info-pages    # the node tests of info-pages.js
python3 -m unittest discover -s tests/contract -t tests/contract -p test_info_pages_contract.py
```

Both readers are held to the same golden files in `tests/fixtures/info-pages/`.
