# Info Pages

One source for the two information pages that the website and the Breaker app both show: **How it works** and
**About**. The owner asked for it on 2026-12-24, after the app's How it works turned out to hold only the five permission
notes while the website's held the whole tour with pictures, and after both About pages turned out to be three lines
(ADR-065).

Full module card: `AGENTS.md` in this folder. The card is the rule; this file explains.

## Status

Registered 2026-12-24 with its card, this README and its build file. The sources, the pictures and the two readers are
built by steps 18 (How it works) and 21 (About) of the 1.0 bug list. Until then the app keeps
`android/ui/.../screen/howitworks/HowItWorksTexts.kt` and `.../screen/about/AboutTexts.kt`, and the website keeps the text
inside `server/modules/web-fe/.../js/how-page.js` and `.../js/about-page.js`. Those steps move the written text onto this
module and remove the old copies; the live rows of About (versions, server, update buttons, licenses button) stay where
they are.

## Files (after steps 18 and 21)

| File | What it is |
|------|------------|
| `src/main/resources/info-pages/how-it-works.txt` | The tour: every section, its title, which platform shows it, its picture and its paragraphs. |
| `src/main/resources/info-pages/about.txt` | About's written parts: what Breaker is, privacy, credits, open source, share and star, the closing line. |
| `src/main/resources/info-pages/pictures/*.png` | The pictures the sections name (PNG for both; an optional `.gif` of the same name animates on the website only). |
| `src/main/resources/info-pages/info-pages.js` | The website's reader: `parseSections(text, platform)`. |
| `src/main/kotlin/dev/breaker/shared/infopages/InfoPages.kt` | The app's reader: `InfoPages.sections(page, platform)` and `InfoPages.picture(name)`. |

Edit the text in the `.txt` files and nowhere else.

## How the two sides get it

- **App:** `android/ui` depends on this module and reads the sections and pictures from the jar on the phone, so both
  pages work offline.
- **Website:** `server/modules/web-fe` copies `src/main/resources/info-pages/` into its served tree when it assembles,
  the same way it copies the vendored web libraries, and its pages read the `.txt` files with `info-pages.js`.

## The source format, in short

```
#! How it works. Edit only through a work order.
## get-the-app
title: Get the app
platforms: web
picture:

To download the app from your own server, open Get the App in the menu of this website.

## talk
title: Talk and get your text
platforms: app web
picture: hiw-02-talk

Tap the microphone and talk, then tap it again when you are done.
```

The exact rules (ids, header order, paragraphs, empty titles, errors) are on the card.

## Tests

```
./gradlew :shared:modules:info-pages:test
node --test tests/unit/shared/info-pages/
python3 -m unittest discover -s tests/contract -t tests/contract -p test_info_pages_contract.py
```

Both readers are held to the same golden files in `tests/fixtures/info-pages/`.
