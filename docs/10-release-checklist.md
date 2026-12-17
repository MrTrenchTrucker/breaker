# 10 — Release checklist (Android app)

> How one app release is cut, from the version bump to the Phase 0 smoke test, in order.
> The decisions behind it: ADR-011 (tagged releases, the version order, the signed manifest, and the
> amendment of 2026-12-06, accepted 2026-12-10, on the CI check build). The scripts and their exact options are in
> `server/modules/deploy/AGENTS.md`, "Release runbook" and "Release keys". Issue #719.
>
> **Nothing is released until the gates are signed off** (`docs/04-build-order.md`, "Gates and
> releases"): Phase 0 (build + smoke test) and Phase 9 block any published APK. Sync stays off in
> release builds until Phase 19. Every step marked **owner** is the project owner's call.

Status: the CI check build and its checker are built (`.github/workflows/release-build.yml`,
`tools/release_check.py`). The five release scripts are built and tested with a stubbed docker
(the deploy card says what ran for real). No app has been released yet.

## What runs where

| Step | Where | Keys it touches |
|------|-------|-----------------|
| Bump, tag | the owner's git | none |
| CI check build | GitHub Actions, on the `app-v*` tag or by hand | a **throwaway** public key made at run time; no secret, no signing |
| Real build | the owner's builder (`build-apk.sh`, in the builder container) | the owner's **public** update-key list (read-only mount) |
| Sign APK, sign manifest | the owner's machine (`sign-apk.sh`, `sign-manifest.sh`) | the APK signing keystore and the Ed25519 manifest key, from the owner's vault, wiped after |
| Serve | the server host (`serve-release.sh`) | none |

The CI artifact is named `breaker-A.B.C.D-unsigned-CHECK-ONLY`. It pins a throwaway update key, so it
refuses every real update: **never sign it and never ship it.** The shippable APK is the one
`build-apk.sh` makes from the tagged checkout with the owner's real key list.

The owner's choice, not built: store the real public update key(s) as a public **repository
variable** and have the CI build pin them instead of a throwaway key. Public keys are not secret,
so this needs no GitHub secret; the CI APK would then match the real build's key list. It is still
not the APK that is signed and shipped.

## 1. Before the first release (once)

- [ ] **owner** Phase 0 and Phase 9 gate rows in `docs/04-build-order.md` are signed off, each with
      a link to its evidence (section 5 below is the Phase 0 smoke test).
- [ ] **owner** The two release keys exist, made out of band (deploy card, "Release keys"):
      (a) the APK signing keystore (PKCS12) and (b) the Ed25519 update-manifest key (PKCS#8 PEM).
      Neither is ever committed, put in CI, or given to a builder host. The manifest key pair can be made with `scripts/make-manifest-key.sh --out PATH` on the owner's machine only.
- [ ] **owner** The public update-key list (one base64 raw 32-byte public key per line) is written
      to a file kept with the release tools; it is public. The website key list is committed at `server/modules/deploy/web-update-keys.txt`. The app's pinned keys are a separate list that changes only with a new app. The private keys are never committed.
- [ ] The builder image `breaker-android-builder:jdk25-api36-1` exists on the builder
      (`build-apk.sh` and `sign-apk.sh` use it; the repo keeps no recipe for it).

## 2. Bump and tag

The version rule is ADR-011 (amendment 2026-11-05): tags `app-vA.B.C.D`, `versionName` is `A.B.C.D`,
`versionCode` is the order and goes up by 1 on every tag.

- [ ] **owner** One commit changes BOTH literals in `android/app/build.gradle.kts`, as plain literals
      (`BuildFileGateTest` pins the shape):
      - the first release: `versionCode = 2`, `versionName = "0.0.0.1"`;
      - every later release: `versionCode` + 1, the new `A.B.C.D`.
- [ ] Check it before tagging (exit 0, one `version ok` line):
      `python3 tools/release_check.py version --tag app-vA.B.C.D --build-file android/app/build.gradle.kts`
- [ ] **owner** Website manifest: make it, sign it and commit it with the release, before the tag.
      (a) Check out the bump commit above. The website tree is read from that checkout; nothing is built or copied first.
      (b) Make the manifest with `server/modules/deploy/scripts/write-web-manifest.py --version-name A.B.C.D --out server/modules/deploy/web-manifest.txt --sig-out server/modules/deploy/web-manifest.sig --key-file KEY`. It refuses to overwrite either file.
      (c) Sign it on the owner's machine with `sign-manifest.sh --key-file KEY --message-file web-manifest.txt`; the printed line is web-manifest.sig. The tool in (b) runs this same signer and writes that line to web-manifest.sig, so (b) and (c) are one command.
      (d) Commit `server/modules/deploy/web-manifest.txt` and `server/modules/deploy/web-manifest.sig` on top of the bump commit; that is the release commit.
      (e) Tag the release commit, as the tag step below says. The release refuses to install without both files; with web-update-keys.txt empty, install refuses (fail closed).
- [ ] **owner** Tag that commit `app-vA.B.C.D` and push the tag.
- [ ] The `release-build` workflow run for the tag is green. It checked: the tag against the
      literals; package `dev.breaker.dictation`; the APK's version is the build file's; not
      debuggable; arm64-v8a only; `assets/update_keys.txt` present and well formed; unsigned (no
      v1 signature file, no APK Signing Block, `apksigner verify` refuses it); aligned
      (`zipalign -c 4`). Note the run link for the evidence table.

## 3. Build, sign, write the manifest, serve (the owner's machines)

The deploy card's "Release runbook" has every option. In order:

- [ ] A fresh `git clone` and `git checkout app-vA.B.C.D` of the tagged commit (`git-pull.sh` accepts
      only plain release tags and does not make this checkout).
- [ ] `server/modules/deploy/scripts/build-apk.sh --src DIR --out-dir OUT --update-keys FILE`
      (a heavy job: the builder owner's go first). It refuses an untagged or dirty tree and a tag that
      differs from `versionName`, and prints `OUT/breaker-A.B.C.D-unsigned.apk`.
- [ ] `server/modules/deploy/scripts/sign-apk.sh --in OUT/breaker-A.B.C.D-unsigned.apk --keystore P12 --alias NAME --pass-file F --out-dir OUT`
      prints `OUT/breaker-A.B.C.D.apk`, verified by `apksigner` in a second container.
- [ ] `server/modules/deploy/scripts/write-manifest.sh --apk OUT/breaker-A.B.C.D.apk --version-name A.B.C.D --version-code N --apk-url URL --notes-file F --key-file KEY --out FILE`
      - `URL` ends in `/releases/A.B.C.D-N/breaker.apk` (the layout `serve-release.sh` makes);
      - every release after the first passes `--current-manifest` with the manifest now served,
        so a lower version code is refused; the first release has no served manifest.
- [ ] `server/modules/deploy/scripts/serve-release.sh --apk OUT/breaker-A.B.C.D.apk --manifest FILE --volume breaker_breaker_releases`
      (or `--root DIR`). It serves `releases/A.B.C.D-N/breaker.apk`, `latest.json` and
      `breaker.apk.sha256`, and moves `current` to it; the earlier release stays.
- [ ] Note the SHA-256 of the signed APK and the signing certificate
      (`apksigner verify --print-certs OUT/breaker-A.B.C.D.apk`) for the evidence table.

To undo a bad release, re-offer the older build under a higher version code
(`write-manifest.sh --rollback-offer`, from a bump commit on the older source, a new tag). The
phone has no rollback button (ADR-011, 2026-11-18).

## 4. Publish (owner)

- [ ] **owner** Only after the gates (section 1): a GitHub release for the tag, if wanted, carries
      the **signed** APK and its `.sha256` from the owner's machine, never the CI artifact.
- [ ] **owner** The gate rows in `docs/04-build-order.md` link this release's evidence.

## Rotating the manifest key

Scope: the server-side website update key list, `server/modules/deploy/web-update-keys.txt` in the release checkout, which `update.sh` and `rollback.sh` check the website manifest against. The app's own pinned keys are a separate list that changes only by a new app (deploy card, "Release keys"). Every step is the owner's call.

- [ ] **owner** Make the new Ed25519 key pair on the owner's machine, out of band: never in a checkout, in CI or on a builder host. Keep the private key as a PKCS#8 PEM file with mode 600, as `sign-manifest.sh` requires; check that the new public key verifies a test signature before publishing. The new pair can be made with `scripts/make-manifest-key.sh --out PATH` on the owner's machine only.
- [ ] **owner** Build the NEW key list as the old public keys plus the new public key, one canonical base64 raw 32-byte key per line, so that BOTH keys verify during the changeover, because `verify-web-manifest.sh` accepts a signature from any listed key.
- [ ] **owner** Sign the next release's `web-manifest.txt` with the NEW key: `sign-manifest.sh --key-file KEY --message-file web-manifest.txt`; the printed line is the `web-manifest.sig` content (check that the release tooling writes it in that form).
- [ ] **owner** Publish that release with the new key list in `server/modules/deploy/web-update-keys.txt`.
- [ ] **owner** On each server, run `update.sh --remote REMOTE --allow-web-key-change` ONCE. This is the one flag that accepts a key-list change. Before passing it, compare the sha256 of the incoming `web-update-keys.txt` with the fingerprint you published: `update.sh` does not check the new list against a fingerprint on that run. After a verified swap and a passing health check the server records the new list's sha256, so later updates do not need the flag for that same list.
- [ ] **owner** After every server runs the release signed with the new key, publish a release whose key list drops the old key, run `update.sh --remote REMOTE --allow-web-key-change` on each server once more (a second key-list change), then retire the old private key.
- [ ] **owner** Verify each release with `verify-web-manifest.sh --image IMAGE --manifest FILE --signature FILE --keys FILE`; a success prints one `N files verified` line.

**A rollback cannot cross a key change.** `rollback.sh` checks the release it rolls back to against the installed key list and has no flag to accept a change; it refuses that release and names `update.sh --allow-web-key-change` as the way to install it.

**A compromised key** takes the same two steps, done as soon as possible. Check the owner's process for the compromise first: the scripts have no revocation step. A server that has not yet run the second update keeps the old list and still accepts a manifest signed with the old key.

## 5. Phase 0 smoke test

The Phase 0 gate (`docs/04-build-order.md`) needs "the base app built and smoke-tested". Run it on
the **signed** APK from section 3, on a real arm64 phone with Android 11 or later (an emulator run
is useful but does not count for the gate), against a Local Server reached over the VPN or the
private network. Fill in every row; a row that cannot be run says why.

| # | Check | Expected | Result and evidence |
|---|-------|----------|---------------------|
| 1 | Download `releases/current/breaker.apk` from the server; `sha256sum` it | matches `breaker.apk.sha256` and the manifest's `sha256` | |
| 2 | `apksigner verify --print-certs` on the downloaded APK | Verifies; the certificate is the owner's release certificate, not a debug one | |
| 3 | Install on a phone that has never had Breaker (Install unknown apps allowed) | installs; the app id is `dev.breaker.dictation` (Settings → Apps), not the base app's | |
| 4 | Open it | the first-run view when no speech model is on the phone, then Home | |
| 5 | Permissions | microphone, display over other apps and notifications are asked one screen each; the accessibility service can be turned on (Android 13+: after Allow restricted settings) | |
| 6 | Speech model | the download button fetches the model; the app checks it (a refused model is reported, never used) | |
| 7 | Dictate on the phone, server unreachable (VPN off) | the take is transcribed on the phone; no request leaves for any host but the configured server (no cloud fallback) | |
| 8 | Dictate with the server reachable | the take goes to the server and the text comes back | |
| 9 | Text commit into another app's text field | the text lands in the focused field through the accessibility service; a password field is never filled | |
| 10 | The floating tile | shows while the microphone service is on, hides when it is off; tap starts and sends a take | |
| 11 | "Breaker Breaker" / "And I'm Gone" | the wake phrase starts a take, the end phrase sends it | |
| 12 | History | the take is in the app's history after the app is closed and opened again | |
| 13 | Sign in (first account takes the install code `install.sh` printed) | signed in; signed out shows the quiet notice on Home, the app still works | |
| 14 | No transcription text in logs | `adb logcat` during rows 7–9 shows events only, never the dictated text (F32) | |
| 15 | Update check (admin: About → Check for updates) | finds nothing newer for this release; after a later release is served it is offered | |
| 16 | A tampered manifest (a changed `sha256` or `signature` served on a test server) | the update is refused | |
| 17 | Update in place to the next release (when there is one) | installs over; history, settings and the model are kept (ADR-028) | |

Rows 11, 16 and 17 need parts or a second release that may not exist at the first release; mark
them "not run, because ..." rather than leaving them blank. The gate is the owner's to sign.

## Evidence (one per release)

| Release | Tag | CI run | Signed APK SHA-256 | Certificate SHA-256 | Smoke test | Signed off by |
|---------|-----|--------|--------------------|---------------------|------------|---------------|
| | | | | | | |
