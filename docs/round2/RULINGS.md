# Breaker 1.0 round 2: the owner's rulings (binding for every doc and every step)

Source: the owner, typed, 2026-12-24 (after his live test of server 1.0.0 and app 1.0.0.0).
v1.0 waits for these fixes, "but if it comes down to it we do not wait".

## Bug 1: Parakeet download (3rd failure)
Measured 18:4xZ: ModelRegistry pins GitHub asset 877710225 -> 404; upstream k2-fsa/sherpa-onnx re-uploaded
sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2 on 2026-12-24 15:10Z as asset 935169431 with different bytes
(488343609 B, GitHub digest sha256:daf34ca3...; pinned 488251891 B, a2bc5086...).
Owner, verbatim: "How do we fix that deterministic? If it has movement on their end and getting better then I want it
but we need to make this part painless." Then: "The server should not have to test the new parakeet model every time
thst is too much un expected overhead it should just assume it's better. That's up to the parakeet team to maintain
but it should check once a day and have it ready for the phone."
=> The owner's server keeps its own copy of each model. Once a day the server checks the upstream release BY ARCHIVE
NAME, downloads a new version and has it ready for phones by itself. Integrity only (GitHub's published sha256 digest +
it unpacks with the expected files within limits); NO quality test. (The first reading, "phones download ONLY from the
owner's server", is replaced by the owner's later answers below.)

Owner's later answers, same day. Verbatim: "Yes model downloads working without Sign in by design is how it currently
works just to get the user going with or without a server." Also: a fresh phone's first-time setup must stay painless
(he leans against adding a server-address step); a newer speech model on the server: no prompts and no automatic update
on the phone, the existing Check for updates covers it; the installed copy must keep working when the server moves on.
The project leader's rulings (ADR-068 Amendment, binding):
- R1. The two model routes on sync-api answer WITHOUT a token, rate limited per client address: `models-manifest` 30 per
  address and 600 together, `models-file` 6 per address and 60 together, fixed 60 s window; past it 429 with
  `Retry-After` (1 to 60 s) and `{"error":"rate_limited","message":"Too many requests."}`.
- R2. Two sources on the phone, one resolved pin (`ResolvedPin` url/sha256/sizeBytes/source SERVER|GITHUB). A server
  address set (saved, or seeded once from the APK) -> the server's manifest. No address -> GitHub: ONE call to
  `releases/tags/<release>` (new registry field `release`) read with a 2 MiB cap, the asset found BY ARCHIVE NAME, checked
  against GitHub's published digest; no digest -> only the known asset (same asset id AND size as the registry pin) with
  the registry sha256, else "GitHub gives no checksum for this file, so Breaker won't install it"; a ceiling of registry
  size x 5/4. Server unreachable, 404 (too old, or no copy and no download running) or 5xx -> GitHub the same way, with
  one line naming the source; server `fetching` (a download running now) -> wait, never fall back. Allowed hosts stay
  api.github.com + release-assets.githubusercontent.com plus the configured server. GitHub 403/429 with
  X-RateLimit-Remaining 0 -> "GitHub is busy. Try again in N minutes" (N from X-RateLimit-Reset), the partial kept.
- R3. The server stamps its own phone address into the APK it serves as a second stored asset `assets/server_address.txt`
  before signing (no stamp for a wildcard or loopback bind; stamped and signed again when BREAKER_PUBLIC_URL changes).
  The app seeds its address list from it ONCE at first start, only when the list is empty; a saved address always wins;
  no asset -> today's "Add your server in Settings" + Later.
- R4. The loader trusts the install stamp's own archive digest; the registry pin only when there is no stamp. A pin
  change never deletes an installed model.
- R5. No automatic model update and no prompt; Check for updates (About) offers a newer server copy; the keyword model
  takes the same path.
- R6. The keyword model's file names and limits move into the registry.
- R7. Unpack limits at least 20% above the measured archive: parakeet entry 805,306,368 (768 MiB), written and stream
  855,638,016 (816 MiB); small entry 335,544,320 (320 MiB); the rest unchanged.
- R8. An update never leaves no model: the old copy stays usable until the new one is unpacked, verified and stamped;
  two-rename swap, a crash between them healed at the next load or install.
- R9. The model page names the source: "From your server" or "From GitHub (k2-fsa/sherpa-onnx)"; after a fall back:
  "Your server didn't answer, so the model came from GitHub (k2-fsa/sherpa-onnx)."
- R10. Out of scope: manifest signing, an admin go-back button, a GitHub token for the server.
Also: the mirror tries again 1 h after a run while any model has no copy, else 24 h; it has no fixed address and no env
line. This round ships as app 1.0.0.1 (versionCode 101) and server 1.0.1.

## Bug 2: How it works in the app
Owner: "In app the how it works .gif's are broken! They look like still pictures not animated!" ... "I want .gif's.
They are small files anyways." => The app shows the animated GIFs too (PNG stays as the still fallback).

## Bug 3: voice phrase model download
Owner: "No download bar when downloading the voice control phrases." => a progress bar like the speech model's.

## Bug 4: model names for credit
Owner: "it does not say the names of the voice to text models we are using so we should prbally add that in the first
time install section on a fresh install and in the menu. We only say size of download. I would like to give credit
where credit is due." => Offered models (registry offered=true): "Good" = small = sherpa-onnx streaming Zipformer en
2023-06-21 mobile (k2-fsa); "Better" = parakeet = NVIDIA Parakeet TDT 0.6B v3 (CC BY 4.0). Voice control = sherpa-onnx
keyword spotter (Zipformer GigaSpeech 3.3M). Show the name on the first-run model screen and in the settings menu.

## Bugs 5 + 7: About (app + website), ONE shared module; bug 6 license list
Owner: "The about section is not quite what we talked about last night ... it looks messy." "The about section does NOT
have the same buttons as the app so that needs to be a shared module". "it looks better on the app because it does have
some buttons. I think that needs to be a shared module". "Should we put MrTrenchTrucker and give a click able Github link
as well to the repo?" "MrTrenchTrucker is implied I am a trucker allready so we can say a professional driver instead of
saying trucker again". "all the licensing should be under that button and open up there. I think that's why its messy
cause most of it js on the app but not all of it and the website none of it has a button like that..."
FINAL ABOUT (agreed with the owner 2026-12-24), top to bottom, the same on app and website, from shared_info_pages:
1. "Breaker is a self-hosted voice-to-text transcription service built by MrTrenchTrucker, a professional driver with
   19 years on the road, to take the pain out of typing for traveling professionals and everyone else."
   (the word MrTrenchTrucker is a link to https://github.com/MrTrenchTrucker/breaker)
2. Privacy: "Your History on the server is sealed with your own key. The server cannot read it."
3. "Your setup" box: app version (app only), server version, server address with a Connected/Not connected status next
   to it, Check for updates (and Install update on the app).
4. Credits (names only, short, the 'by' form): speech to text: Parakeet TDT 0.6B v3 by NVIDIA and Zipformer by k2-fsa, run by
   sherpa-onnx; Whisper on your server; voice control by the sherpa-onnx keyword spotter. (The old line "Breaker turns
   speech into text with Whisper, Parakeet and sherpa-onnx" is WRONG for the phone and goes.)
   Changed 2026-12-25, approved by the project owner: "the speech service on your server" in place of "Whisper on your
   server". This ships as app 1.0.0.2 (versionCode 102) and server 1.0.2.
5. Buttons: "Source code on GitHub" (the repo), "Report a problem" (GitHub issues), "Share and star on GitHub",
   "Open source licenses".
6. ALL licensing ONLY under "Open source licenses", opening in place, on app AND website: Breaker's Apache License 2.0,
   the Parakeet notice (CC BY 4.0), and every other notice. Nothing about licenses loose on the page.
   License names readable ("Apache Commons Compress"), not ALL CAPS file names, wrapped, never cut off (bug 6).
7. The truck convoy line last.
Look: short headings, spacing, the card look of the rest of the app; buttons styled the same on both sides.

## Parked (not in this work)
HTTPS "insecure" on the owner's phone browser: "we can figure out later".
