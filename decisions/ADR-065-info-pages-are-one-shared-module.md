# ADR-065: How it works and About come from one shared module that the website and the app both read

**Status:** accepted
**Date:** 2026-12-24
**Approved by:** the owner (typed 2026-12-24: "The first pic is the how it works on the phone. Its mostly blank. The other 2 pics is the website and it is rich. I think that needs to be a shared module so it lands on both the website and the app."; later: "And did you get my shared modules for the "How it works" section between the website and the app?"). About added the same day (typed: "Oh and the About section is kinda thin. What do you suggest?", then on the suggestion: "I like it and I am thinking something like: Breaker is a Self hosted voice to text transcription service built by a trucker with 19 nears of driving experience to alleviate the pain for both traveling professionals and non professionals alike." and "We should also mention to people to share the repo on Github and leave a star and bottom line can be a convoy of truck emoji's or something."). Module boundary set by the project leader.

## Context

Measured at main 673b46fe:

- The app's How it works screen (`android/ui/.../screen/howitworks/`, words in `HowItWorksTexts.kt`) shows five permission notes as text only: Microphone, Display over other apps, Notifications (optional), Accessibility access, Floating tile with your keyboard.
- The website's How it works page (`server/modules/web-fe/.../js/how-page.js`, pictures `img/hiw-*.png` and `.gif`) shows the whole tour: an intro, Get the app, Permissions, the same permission notes, The start page, Talk and get your text and more, with pictures of the app.
- The two texts are written separately; nothing holds them together, so they drifted.
- About is three lines on both sides: what Breaker does, the license, and the version with Check for updates (`android/ui/.../screen/about/AboutTexts.kt`, `server/modules/web-fe/.../js/about-page.js`).

## Decision

1. A new registered module `shared_info_pages` (`shared/modules/info-pages`) holds the one source of the tour (`how-it-works.txt`) and of About's written parts (`about.txt`), their pictures, a Kotlin reader for the app and a JavaScript reader for the website. Its card gives the format and the interface.
2. `android_ui` reads the sections and pictures from the module's jar (offline on the phone). `server_web_fe` copies the module's resources into its served tree at assemble time, the way it copies `shared/modules/web-libs`, and reads the two `.txt` files with the module's reader.
3. Each section says which platform shows it (`app`, `web` or both), so a part that only fits one side (for example "Get the App in the menu of this website") is still written once.
4. Once the module is filled (steps 18 and 21 of the 1.0 bug list), the old texts in `HowItWorksTexts.kt`, `AboutTexts.kt`, `how-page.js` and `about-page.js` are removed; no How it works or About sentence lives anywhere else. The live rows of About (app and server versions, server address and state, Check for updates, the Open source licenses button) stay drawn by each screen.
5. About says, in this order: what Breaker is ("Breaker is a self-hosted voice-to-text transcription service built by a trucker with 19 years of driving experience, to take the pain out of typing for traveling professionals and everyone else."), privacy in one line, the live rows, open source and the licenses button, the speech engines it uses, an ask to share the repository on GitHub and leave a star, and a closing line of truck emoji.
   - 2026-12-24, the order as built: what Breaker is; privacy; the live rows with the Open source licenses button; the speech engines together with the open source license; the ask to share the repository and leave a star, with its address; the line of truck emoji.

## Consequences

- One edit changes both sides; a golden-file test holds the two readers to the same output.
- The app grows by the pictures it carries (kept small; the website's PNGs are the starting set).
- The website's hash list gains the copied files.

## Rules out

- A second copy of any How it works or About text in the app or the website.
- Fetching the tour from the server at run time (the app must show it offline).
