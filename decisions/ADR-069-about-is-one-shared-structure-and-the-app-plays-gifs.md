# ADR-069: About is one shared structure for the app and the website (licenses only under one button), and the app plays the How it works GIFs

**Status:** accepted, amended 2026-12-24 (who has Check for updates; the size of the GIFs)
**Date:** 2026-12-24
**Amends:** ADR-065 (How it works and About come from one shared module).
**Approved by:** the owner (typed 2026-12-24, after his live test of 1.0.0.0: "The about section does NOT have the same buttons as the app so that needs to be a shared module"; "all the licensing should be under that button and open up there. I think that's why its messy cause most of it js on the app but not all of it and the website none of it has a button like that..."; "In app the how it works .gif's are broken! They look like still pictures not animated!" and "I want .gif's. They are small files anyways."). Final About wording agreed with the owner 2026-12-24.

## Context

Measured 2026-12-24 at main 5beb3222 and on the owner's phone (pictures in briefs/breaker/LIVE_R2_about_app_1.png, _2.png):

- `shared_info_pages` owns only About's written parts (`about.txt`); each screen draws its own live rows between two sections. The app draws version, server address, Connected, server version, Check for updates and an inline license list (file names in capitals, cut off); the website draws none of these.
- The Parakeet license notice is printed loose on the app's About page.
- The credits line says "Whisper, Parakeet and sherpa-onnx", but the phone offers Zipformer (k2-fsa) and Parakeet (NVIDIA); Whisper runs only on the owner's server.
- The shared module's card makes GIFs web-only; the APK carries PNG stills.

## Decision

1. `shared_info_pages` owns the WHOLE About structure for both sides: section order, headings, the "Your setup" box (which values each side fills), the credits list, the button set and their targets, and the final words below.
2. About, top to bottom, the same on app and website: what Breaker is ("Breaker is a self-hosted voice-to-text transcription service built by MrTrenchTrucker, a professional driver with 19 years on the road, to take the pain out of typing for traveling professionals and everyone else.", MrTrenchTrucker linking to the repository); privacy ("Your History on the server is sealed with your own key. The server cannot read it."); Your setup (app version on the app, server version, server address with its connection status, Check for updates, Install update on the app); credits (names only: Parakeet TDT 0.6B v3 by NVIDIA and Zipformer by k2-fsa, run by sherpa-onnx; Whisper on your server; voice control by the sherpa-onnx keyword spotter); buttons Source code on GitHub, Report a problem, Share and star on GitHub, Open source licenses; the truck convoy line last.
   - 2026-12-25, amendment, approved by the project owner: the credits say "the speech service on your server" in place of "Whisper on your server", because the owner of a server chooses the service.
3. ALL licensing appears only under "Open source licenses", opening in place, on both sides: Breaker's Apache License 2.0, the Parakeet notice (CC BY 4.0) and every other notice, with readable names, wrapped, never cut off.
   - 2026-12-25, amendment: the license texts of the speech engine the app ships (sherpa-onnx, ONNX Runtime with its third-party notices, and what they are built from) are rows of this list too, in the app and on the website.
   - 2026-12-25, amendment: so are the license texts of the libraries the website serves for its encryption (noble-ciphers, noble-curves, noble-hashes). libsodium is in the source code only, served by nobody, and stays credited in NOTICE.
4. The app plays a section's GIF when one exists (the PNG stays as the still fallback and for reduced motion); GIFs are no longer web-only.

## Consequences

- The website gains the Your setup box and the four buttons; the app loses the loose notice and the inline capitals list.
- The APK grows by the GIFs (about 3 MB for the two largest).
- ADR-065's card text "GIF web only" and About's "written parts only" scope are replaced by this decision.

## Rules out

- Any license text outside the Open source licenses button.
- A different About on the app and on the website.

Amended 2026-12-24: Check for updates differs between the two sides on purpose. In the app only a signed-in admin has the
button, because the install follows it there. On the website everyone has it, because it only reads the public manifest.
The GIFs make the APK about 5.7 MB larger, not about 3 MB.
