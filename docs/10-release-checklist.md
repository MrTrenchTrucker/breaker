# 10 — Release checklist (Android app)

> How one app release is cut, from the version bump to the Phase 0 smoke test, in order.
> The decisions behind it: ADR-011 (tagged releases, the version order, the signed manifest) and
> ADR-063 (each server signs with its own keys). The scripts and their exact options are in
> `server/modules/deploy/AGENTS.md`, "Release runbook" and "Release keys". Issue #719.
>
> **Nothing is released until the gates are signed off** (`docs/04-build-order.md`, "Gates and
> releases"): Phase 0 (build + smoke test) and Phase 9 block any published APK. Sync is on in
> release builds: Phase 19 was signed off on 2026-12-24. Every step marked **owner** is the project owner's call; in a step
> about a server or its keys, **owner** is the owner of that server.

Status: the CI release build and its checker are built (`.github/workflows/release-build.yml`,
`tools/release_check.py`). The release scripts are built and tested with a stubbed docker
(the deploy card says what ran for real). No app release exists.

## What runs where

| Step | Where | Keys it touches |
|------|-------|-----------------|
| Bump, tag | the project owner's git | none |
| Release build | GitHub Actions, on the `app-v*` tag; a run by hand builds and checks, and publishes nothing | none: no update key in the APK, no signing, no secret of the project |
| Make the keys | each server (`server-keys.sh`, run by install and update) | makes the two keys of that server in `/etc/breaker/release-keys`; they stay there |
| Fetch and stamp | each server (`fetch-release-apk.sh`) | adds that server's **public** update key and its address to the APK |
| Sign APK, sign manifest | each server (`sign-apk.sh`, `write-manifest.sh` with `sign-manifest.sh`) | the APK signing keystore and the Ed25519 manifest key of that server |
| Serve | each server (`serve-release.sh`) | none |

The GitHub release of a tag holds `breaker-A.B.C.D-unsigned.apk` and `SHA256SUMS`. The APK has no
signature and no update key, so a phone cannot install it: each server completes it with its own
keys. The checksum proves an undamaged download, not who made the APK (ADR-063).

## 1. Before the first release (once)

- [ ] **owner** Phase 0 and Phase 9 gate rows in `docs/04-build-order.md` are signed off, each with
      a link to its evidence (section 5 below is the Phase 0 smoke test).
- [ ] **owner** The two release keys exist on the owner's server, in `/etc/breaker/release-keys`
      (the folder `release-keys` beside the service key file, when that file is elsewhere):
      (a) the APK signing keystore (PKCS12) and (b) the Ed25519 update-manifest key (PKCS#8 PEM).
      `install.sh` and `update.sh` make them when the folder is missing (`install.sh` over existing data
      only with `--new-app-keys`). By hand, as root, once the signer image `breaker-apk-signer:1` is built (below):
      `server/modules/deploy/scripts/server-keys.sh --dir /etc/breaker/release-keys --signer-image breaker-apk-signer:1`
      prints `made` or `present`.
      Neither is ever committed, put in CI, or given to a builder host. The manifest key pair can be made with `scripts/make-manifest-key.sh --out PATH` on the owner's machine only.
- [ ] **owner** A copy of `/etc/breaker/release-keys` is kept away from the server
      (`docs/06-sideload-and-install.md`, "The keys of your server"): without it, lost keys cost
      every phone of that server a new install.
- [ ] **owner** The public update-key list (one base64 raw 32-byte public key per line) is
      `update_keys.txt` in the same folder; a list for a build by hand is a file kept with the release tools; it is public. The website key list is committed at `server/modules/deploy/web-update-keys.txt`. The app's pinned keys are a separate list that changes only with a new app. The private keys are never committed.
- [ ] **owner** A tag rule at GitHub covers `app-v*`: only the project owner creates such a tag, and nobody moves or deletes one.
      The tag alone publishes, and the workflow comes from the tagged commit, so no line in it can
      stop a wrong tag.
- [ ] Only for a build by hand: the builder image `breaker-android-builder:jdk25-api36-1` exists on
      the builder (`build-apk.sh` uses it; the repo keeps no recipe for it). The signer image
      `breaker-apk-signer:1` is built once by hand, from the root of the checkout:
      `docker build --no-cache -t breaker-apk-signer:1 -f server/modules/deploy/images/apk-signer/Dockerfile .`
      Install and update do not use that name: they build an image of their own from the same recipe, named
      `breaker-apk-signer:` and the first 12 hex digits of the recipe's sha256.

## 2. Bump and tag

The version rule is ADR-011 (amendment 2026-11-05): tags `app-vA.B.C.D`, `versionName` is `A.B.C.D`,
`versionCode` is the order and goes up by 1 on every tag.

- [ ] **owner** One commit changes BOTH literals in `android/app/build.gradle.kts`, as plain literals
      (`BuildFileGateTest` pins the shape):
      - the first release: `versionCode = 100`, `versionName = "1.0.0.0"`;
      - every later release: `versionCode` + 1, the new `A.B.C.D`.
- [ ] Check it before tagging (exit 0, one `version ok` line):
      `python3 tools/release_check.py version --tag app-vA.B.C.D --build-file android/app/build.gradle.kts`
- [ ] **owner** Website manifest, only when `web-update-keys.txt` holds a key: make it, sign it and commit it with the release, before the tag.
      (a) Check out the bump commit above. The website tree is read from that checkout; nothing is built or copied first.
      (b) Make the manifest with `server/modules/deploy/scripts/write-web-manifest.py --version-name A.B.C.D --out server/modules/deploy/web-manifest.txt --sig-out server/modules/deploy/web-manifest.sig --key-file KEY`. It refuses to overwrite either file.
      (c) Sign it on the owner's machine with `sign-manifest.sh --key-file KEY --message-file web-manifest.txt`; the printed line is web-manifest.sig. The tool in (b) runs this same signer and writes that line to web-manifest.sig, so (b) and (c) are one command.
      (d) Commit `server/modules/deploy/web-manifest.txt` and `server/modules/deploy/web-manifest.sig` on top of the bump commit; that is the release commit.
      (e) Tag the release commit, as the tag step below says. The release refuses to install without both files when web-update-keys.txt holds a key, and on a signature that does not verify install refuses (fail closed). With no key in the installed list and none in the incoming list, install and update skip the website signature and log one line; a key on either side keeps the check.
- [ ] **owner** Tag that commit `app-vA.B.C.D` and push the tag.
      The push publishes the unsigned APK, so the gates of section 1 come first.
- [ ] The `release-build` workflow run for the tag is green. It checked: the tag against the
      literals; package `dev.breaker.dictation`; the APK's version is the build file's; not
      debuggable; arm64-v8a only; no `assets/update_keys.txt`; unsigned (no
      v1 signature file, no APK Signing Block, `apksigner verify` refuses it); aligned
      (`zipalign -c -p 4`); stored libraries sit on a 4096-byte page, and no name is twice in the APK. Note the run link for the evidence table.
- [ ] The GitHub release of the tag holds `breaker-A.B.C.D-unsigned.apk` and `SHA256SUMS`.
- [ ] When the publishing job is red, its message says what to do. A draft release of the tag: publish or
      delete the draft by hand, then run the job again. Only one of the two files in the release: remove
      that file, then run the job again. A published APK that does not match its checksum: remove both
      files by hand, then run the job again. A tag that points to another commit: this run publishes
      nothing, and a tag is not moved. Files of another build: they stay, because a published file is
      never replaced.
- [ ] **owner** Push the server's release tag only after that: a server that updates before the app release is there
      publishes no new app until its owner runs `update.sh` again.

## 3. Build, sign, write the manifest, serve (the owner's machines)

Every server does this by itself: `install.sh` and `update.sh`, run without `--apk`, make the keys
when they are missing, fetch the unsigned APK of the release, add the server's update key, sign,
write the manifest and serve. The app version is the one in the pulled release, and the release
address is `BREAKER_APP_RELEASE_BASE` in the env file, else the GitHub releases of `--remote`. When
the app that is served has the same version code, no key is touched and nothing is published, unless that
app is signed with the keys of this server and holds another server address, or none: then the changed address
(`--public-url`, or the bind address) is written into the served `latest.json`, and the same version is signed and served
again with it. When the app that is
served is newer than the one of the release, it stays, with one line and no failure. When an app is served, the
release has a newer one and the key folder is absent or belongs to another app, the run stops with exit 1; `--new-app-keys` goes on, at the cost of
a new install on every phone.

- [ ] **owner** After `update.sh --remote REMOTE`, the page "Get the App" shows the new version. When
      no release address is known, or the tag has no release, the run says in one line that no app is
      published and why, and ends well. A wrong checksum or a failure of the keys, the signing or the
      serving ends with exit 1; the stack runs on and the app that is served stays.

By hand, as root on the server, with the APK of the GitHub release (`URL` is
`https://github.com/OWNER/REPO/releases/download`; the signer image `breaker-apk-signer:1` must be
built first, see section 1):

- [ ] `server/modules/deploy/scripts/fetch-release-apk.sh --tag app-vA.B.C.D --release-base URL --keys /etc/breaker/release-keys/update_keys.txt --out-dir OUT --signer-image breaker-apk-signer:1`
      prints `OUT/breaker-A.B.C.D-unsigned.apk`; exit 4 means that the release or one of its two
      files is not there. Put `ENV_FILE=` and the path of the stack's env file before the command, so that the
      address of the server goes into the app. Then go on with `sign-apk.sh` below.

Or with an APK built from source, for an owner who does not want to trust the published one:

- [ ] A fresh `git clone` and `git checkout app-vA.B.C.D` of the tagged commit (`git-pull.sh` accepts
      only plain release tags and does not make this checkout).
- [ ] `server/modules/deploy/scripts/build-apk.sh --src DIR --out-dir OUT --update-keys FILE`
      (a heavy job: the builder owner's go first; `FILE` is a copy of the server's `update_keys.txt`).
      It refuses an untagged or dirty tree and a tag that
      differs from `versionName`, and prints `OUT/breaker-A.B.C.D-unsigned.apk`. That APK holds no
      server address: on a phone that has none saved it is entered by hand, and an install or update
      without `--apk` puts the published release of the same version in its place, unless
      `BREAKER_APP_RELEASE_BASE=none` is set.

Then, on the server, for either APK:

- [ ] `server/modules/deploy/scripts/sign-apk.sh --in OUT/breaker-A.B.C.D-unsigned.apk --keystore /etc/breaker/release-keys/keystore.p12 --alias breaker --pass-file /etc/breaker/release-keys/keystore.pass --out-dir OUT --builder-image breaker-apk-signer:1 --apksigner /usr/bin/apksigner`
      prints `OUT/breaker-A.B.C.D.apk`, verified by `apksigner` in a second container.
- [ ] `server/modules/deploy/scripts/write-manifest.sh --apk OUT/breaker-A.B.C.D.apk --version-name A.B.C.D --version-code N --apk-url URL --notes-file F --key-file /etc/breaker/release-keys/manifest.key --out FILE`
      - `URL` ends in `/releases/A.B.C.D-N/breaker.apk` (the layout `serve-release.sh` makes);
      - every release after the first passes `--current-manifest` with the manifest now served,
        so a lower version code is refused; the first release has no served manifest.
- [ ] `server/modules/deploy/scripts/serve-release.sh --apk OUT/breaker-A.B.C.D.apk --manifest FILE --volume breaker_breaker_releases`
      (or `--root DIR`). It serves `releases/A.B.C.D-N/breaker.apk`, `latest.json` and
      `breaker.apk.sha256`, and moves `current` to it; the earlier release stays.
- [ ] Note the SHA-256 of the signed APK and the signing certificate
      (`apksigner verify --print-certs OUT/breaker-A.B.C.D.apk`) for the evidence table. Both differ
      from server to server.

To undo a bad release, re-offer the older build under a higher version code
(`write-manifest.sh --rollback-offer`, from a bump commit on the older source, a new tag). The
phone has no rollback button (ADR-011, 2026-11-18).

## 4. Publish (owner)

- [ ] **owner** The GitHub release of the tag carries the unsigned APK and `SHA256SUMS`, put there by
      the workflow. Never add a signed APK, a keystore or an update key to it.
- [ ] **owner** Never give the release file, or a signed copy of it, to `--apk`: it holds no update key, so an app made from it refuses every update.
      `--apk` is for an APK that is complete: built with `--update-keys` and signed.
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
| 2 | `apksigner verify --print-certs` on the downloaded APK | Verifies; the certificate is the one of this server's `keystore.p12`, not a debug one | |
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
| 13 | Sign in: Settings → Sign in with the website (on a new server first open the address in the last line of `install.sh` and make the first account, which is the admin) | signed in; after a sign-out Settings says "You are signed out." and the app still works | |
| 14 | No transcription text in logs | `adb logcat` during rows 7–9 shows events only, never the dictated text (F32) | |
| 15 | Update check (admin: About → Check for updates) | finds nothing newer for this release; after a later release is served it is offered | |
| 16 | A tampered manifest (a changed `sha256` or `signature` served on a test server) | the update is refused | |
| 17 | Update in place to the next release (when there is one) | installs over; history, settings and the model are kept (ADR-028) | |
| 18 | An APK signed by another server's keys, installed over the app; and a manifest signed by another server's key | Android refuses the APK; the app refuses the update (ADR-063) | |

Rows 11, 16, 17 and 18 need parts or a second release or server that may not exist at the first release; mark
them "not run, because ..." rather than leaving them blank. The gate is the owner's to sign.

## Evidence (one per release)

| Release | Tag | CI run | Signed APK SHA-256 | Certificate SHA-256 | Smoke test | Signed off by |
|---------|-----|--------|--------------------|---------------------|------------|---------------|
| | | | | | | |
