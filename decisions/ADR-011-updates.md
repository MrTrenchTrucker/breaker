# ADR-011: Updates — daily check + signed APK + rollback

**Status:** accepted, amended 2026-11-05 (the version order and the release bump); amendment 2026-12-06 (the CI check build) accepted 2026-12-10
**Date:** 2026-09-29

## Context
The base repo's in-app updater pointed at the ORIGINAL AUTHOR's releases with a
plaintext signing key — Security Review said delete it; our certs fix the transport half
[1]. Off the Play Store, updates must be self-hosted.

## Decision
Rebuild the updater properly: the app polls `GET /v1/updates/latest.json`
**once a day** (plus an admin force-check button); the endpoint reads the
latest tagged release from the user's local GIT server. **(replaced 2026-11-10: see the amendment below.)** Updates are **signed
APKs** verified by signature + SHA-256 before install; install-over preserves
data. The previous APK is kept for one-tap rollback. **(replaced 2026-11-18: see the amendment below.)** The signing key lives in a
secrets store, never in git [1].

## Reasons
- Closes the delivery vector (our server, secured key) while keeping the
  convenience of pushed updates.

## Consequences
Rules in: `/v1/updates/latest.json`, APK signing pipeline, rollback button **(replaced 2026-11-18: see the amendment below.)**.
Rules out: the base repo's updater, unsigned updates, plaintext keys.

## Amendment 2026-11-05: the version order and the release bump

**Decided 2026-11-05.** The project owner decided, typed in the project chat on 2026-11-05 (15:53:56 UTC): "I think we should do tagged versions only since it is still under active development? app and container version numbers separately?" About six minutes later he refined the format, typed in the same chat on the same day (15:59:57 UTC): "ok so major tagged labeled versions only since active development get a version number that works. Format: 0.0.0.1 or something like that since we are pushing multiple commits per day at this point." The rules below follow from those two answers; the version order was set by the maintainers' manager under the owner's delegation and is part of this decision. ADR-011 and its Decision paragraph stay as they are.

**Tagged releases only.** Version numbers change only on a tagged release; between tags the two literals in android/app/build.gradle.kts do not change. The app and the server container are versioned separately. The app is tagged app-vA.B.C.D, four parts, and versionName is A.B.C.D. The last part goes up with each tagged build; the first three move when the project owner decides. The first app tag is app-v0.0.0.1 with versionCode 2, because every build so far has versionCode 1; each later app tag raises versionCode by 1. The server container gets its own tags later, in the same four-part form (server-vA.B.C.D); that belongs to the deploy side and is not decided here. Nothing is tagged until the project owner says so.

**The order.** versionCode, a whole number (Long), is the version order: an offered release is newer when its versionCode is strictly greater than the installed one. This is Android's own order. versionName is the human label: it is the A.B.C.D of the app tag app-vA.B.C.D.

**The release bump.** The commit of every app tag changes BOTH literals in android/app/build.gradle.kts (versionCode and versionName) as committed literals, no computed value. BuildFileGateTest.kt pins versionCode as a whole number of 1 or more assigned exactly once, and versionName as a plain non-blank text assigned exactly once; its failure messages are "versionCode is not assigned a whole number of 1 or more exactly once" and "versionName is not assigned a plain, non-blank text exactly once". A computed value would not be a literal line and would fail that pin.

**The manifest.** The update manifest gains version_code beside version; today it is { version, apk_url, sha256, signature, notes } (android/modules/updater/AGENTS.md line 32; server/modules/sync-api/AGENTS.md lines 256-257). The rest of the endpoint and manifest details stay open.

**What it means for the code.** The check "offered newer than installed" is one comparison of two whole numbers; no version-name parser is needed; it is written with the update checker, not before. The installed side comes from the running app's own version code; no port gives it today.

**Evidence from today's builds.** android/app/build.gradle.kts has versionCode = 1 at line 27 and versionName = "0.1.0-debug" at line 28. ADR-028 shows APKs 6, 7 and 8 share one signing certificate, certificate a8225bc3 (Context, lines 14-18), and an in-place update from APK 6 to APK 8 kept history and model on an emulator (Context, lines 11-13). ADR-028 also states android/app/build.gradle.kts sets versionCode = 1 for every build (line 39). A same-code install over the old app with install -r via adb has been done by hand; that is the adb path, not the app's own installer, to verify on a device.

**Still open.** The app-installer equal-code case: what Android does when the app itself installs an APK whose versionCode equals the installed one, to verify on a device. Rollback versus Android's refusal to install a lower version code over a higher one (moot since the 2026-11-18 amendment: a re-offer always carries a higher version code). The rest of the manifest and endpoint details. Nothing about these three is decided by this amendment.

## Amendment 2026-11-09: where the updater reads the manifest

The updater takes the update manifest type from the shared api-contracts module (the registry edge updater to shared_api_contracts, the same edge the stt-server, sync and auth-client modules already have) and keeps no copy, so the manifest and its client cannot drift apart. The core release type does not gain a version code: "offered newer than installed" is decided on the manifest, before a core release exists, and the port only ever carries a release that is already newer. A manifest that offers a newer code but has a blank field is an unusable answer, not "no update", so a server fault stays visible. The signature scheme and the key stay open. This was set by the maintainers' manager under the owner's delegation.

## Amendment 2026-11-10: the endpoint reads a release manifest file

**Decided 2026-11-10** by the maintainers' manager under the owner's delegation. This replaces the sentence of the Decision that says the endpoint reads the latest tagged release from the local git server: the server has no git access and no token, and the build file is not parsed. A release manifest FILE is the source: a JSON object with the six fields version, version_code, apk_url, sha256, signature and notes, written by the release process and read by the route from the path in the environment variable `BREAKER_SYNC_API_MANIFEST_FILE`. Writing the file is a later slice; the route only reads it. The manifest is pinned by the release process, and the phone still checks the APK against its SHA-256 and signature.

The route is a public GET with no session and no secret in the answer. With the variable unset, or with no file at the path, it answers 404 with the fixed body {"error":"not_found","message":"No release yet"}. A file that is there but unusable is a server fault and answers 503 with the fixed body {"error":"unavailable","message":"The service is unavailable, try again later"}, never 400: a folder, an unreadable file, a file over 65,536 bytes, text that is not UTF-8, JSON that is not one object, a missing or blank field, a field of the wrong type, or a version_code that is not a whole number of 1 or more written in at most 18 digits with no leading zero. Nothing from the file text reaches a body or a log. The 200 body is rebuilt from the six validated fields in the order of the contract, so extra members, white space and key order in the file are never echoed.

**Still open.** The signature scheme and the key, and the release tool that writes the file.

## Amendment 2026-11-18: the signature scheme and the release tool, as built

**Recorded 2026-11-18** by the maintainers' manager under the owner's delegation. This closes the two items the amendment of 2026-11-10 left open, as they are built on main.

The signature scheme is Ed25519. The manifest `signature` is the canonical base64 of a 64-byte Ed25519 signature over the ASCII message `breaker-update-v1`, a line feed, the version, a line feed, the SHA-256 as lowercase hex, and a line feed; nothing else is signed. The phone check (`android/modules/updater`, `SignatureCheck`) takes a list of raw 32-byte public keys, so a key rotation ships an app that carries two keys. The public key is built into the app and never served by the manifest.

The release tool that writes the file is built in the deploy module: `write-manifest.sh` writes the six-field manifest and calls `sign-manifest.sh`, which signs with a key file the owner supplies by path and checks the signature before printing it; `serve-release.sh` puts the APK and the manifest on the `breaker_releases` volume, which sync-api reads through `BREAKER_SYNC_API_MANIFEST_FILE`. It has not run on a real release build.

**Still open.** The real keys and their custody are the project owner's call. The app wiring that pins the key is built in android/app: a release build reads the owner's key list from the Gradle property `breakerUpdateKeysFile` (or the environment variable `BREAKER_UPDATE_KEYS_FILE`), fails when it names a bad file, and without one pins no key, so that app refuses every update. Not tried on a phone. A key-id field in the manifest for rotation is not built.

## Amendment 2026-11-18: no rollback on the phone

**Decided 2026-11-18** by the project owner, who typed: "Drop roll back button yes ... We don't need roll back especially on the app." This replaces the rollback sentences of the Decision and the Consequences above; they are marked where they stand.

**What changes.** The phone has no Roll back button and no rollback action. The About screen's admin rows are only "Check for updates" and "Install update". The Check row is wired to the updater for admins; "Install update" shows only while an update is offered and the install can run, and the About screen draws the Install row only while an update is offered and held, and a cancelled install returns it to offered; the row is wired in the app and UNVERIFIED ON A DEVICE. The phone does not hold a re-offered older build. A server re-offer of an older build under a higher version_code (written with `write-manifest.sh --rollback-offer`) is an ordinary update: the check offers it and "Install update" installs it, like any other. The server re-offer is the way to undo a bad release. The phone keeps no APK.

Server-side deploy rollback (`rollback.sh`, `git-pull.sh --previous`, the recovery in `update.sh`) is a different thing and stays as it is.

**Built.** The held-rollback code in `android/modules/updater` (`RollbackOffer`, `HeldRollback`, `RollbackAwareCheck`, `RollbackReasons`, and the rollback path of `UpdateCheckerImpl`) and the core port's `rollback()` are removed, because the project owner dropped the phone rollback button. The check is the plain `UpdateCheck`: a re-offered older build under a higher version code is Available and "Install update" installs it. The force check stays admin-gated. The code now matches this decision.

## Amendment 2026-12-06 (accepted 2026-12-10): the release build is checked in CI, signing stays off CI
**Status of this amendment:** accepted 2026-12-10, approved by the project owner on 2026-12-10 (issue #719). The rest of this ADR stands as it is.

## Amendment 2026-12-15: non-admin install from notice; notification to every user

**Decided 2026-12-15** by the project owner: "Update phone notifications approved."

**What changes.**
- The daily check posts a notification to EVERY user (not only admins) when an update is available. Title "Breaker update ready", text "Version {v} is available. Tap to install." where {v} is the release's version string.
- Tapping the notification opens the About screen, where ANY user may install (not only an admin). Every existing check stays: the downloaded file's SHA-256, the signature check, the configured-server-only rule.
- The notification permission (Android 13, POST_NOTIFICATIONS) is asked ONCE, at first run (the first-run flow already includes a notification permission page; the user taps to request it).
- The About screen's Install row is drawn for every signed-in user while an update is offered (was: only for admins). The Check row remains admin-only. The install path itself (UpdateInstallerAndroid.launch) has no role check and did not change.
- The "already told" state keys on the release VERSION STRING (ReleaseInfo.version), using string inequality.

**What does not change.**
- SHA-256 verification (ApkDownload computes on stream, compares to manifest digest)
- Signature verification (SignatureCheck.verify with pinned keys from UpdaterConfig.pinnedKeys)
- Configured server only (ApkDownload checks apkUrl host/port equals configured serverUrl)
- Force-check button remains admin-only
- The "NOT VERIFIED on a device" and "UNVERIFIED ON A DEVICE" lines in the updater card stay until a device run confirms them.

**Context.** No app has been released. The nightly `build` assembles the release APK through the lifecycle, without an update key, and nothing looks at it; the deploy card records that no real Gradle release build has run through `build-apk.sh` and that its unsigned-APK path is unverified. Nothing checks a tag against the two version literals before `build-apk.sh` runs on the owner's builder.

**Decision.** A workflow, `.github/workflows/release-build.yml`, runs on an `app-vA.B.C.D` tag and by hand. It builds the UNSIGNED release APK (`:android:app:assembleRelease`), and `tools/release_check.py` checks the tag against the literals and the APK (package id, version, not debuggable, arm64-v8a only, the update-key asset, unsigned, aligned); the SDK's `zipalign -c 4` and `apksigner verify` check it again. The APK is kept as a workflow artifact named `...-unsigned-CHECK-ONLY`.
- **No signing and no secret in CI.** The workflow has read-only permissions, names no secret, keystore or private key, and never runs a signer; `tests/unit/tools/test_release_workflow.py` pins this. Signing stays on the owner's machine with `sign-apk.sh` and `sign-manifest.sh`, as the deploy card's "Release keys" says.
- **A throwaway update key.** A release asked for by name needs an update-key list (the app build fails without one). The workflow makes an Ed25519 key at run time, keeps only its public half for the build and deletes the private half at once. The CHECK-ONLY APK therefore refuses every real update and is never signed or shipped; the shippable APK is still the one `build-apk.sh` builds with the owner's real key list. Pinning the owner's real public keys from a public repository variable instead is the owner's option, not built.
- **The release steps are written down** in `docs/10-release-checklist.md`, with the Phase 0 smoke test as a table of checks and an evidence row per release.

**What it does not change.** The version rule, the tag form, the manifest, the scripts and the gates. Nothing is tagged or released by this; the bump commit and the tag stay the owner's.

## Amendment 2026-12-23: the first release version code

**Decided 2026-12-23** by the project leader under the owner's delegation. The first release has versionCode 100 and versionName 1.0.0.0. This replaces the sentence of the amendment of 2026-11-05 that gives the first app tag as app-v0.0.0.1 with versionCode 2; the other rules of that amendment stand.

**Why 100.** A phone that holds a debug build with a versionCode of 28 or less sees the release as newer, because 100 is greater than every debug code. The order rule is unchanged: an offered release is newer when its versionCode is strictly greater than the installed one.

**Debug builds.** The debug build type adds its commit to the name: versionNameSuffix is set in the debug build type only, as "+<commit count>-<short hash>", or as "+" and the BREAKER_BUILD_ID environment variable, or "+nogit" when git gives no answer. The release build type has no suffix. The suffix never changes the version code.

**The literals.** Both literals in android/app/build.gradle.kts hold the release numbers and change only on an app tag, as the amendment of 2026-11-05 states. Until the first tag, debug builds carry the same version code as the release, so the equal-code case stays open as that amendment states.

**Tag form.** The first release is tagged app-v1.0.0.0, the four-part form of the amendment of 2026-11-05, and versionName is 1.0.0.0.
