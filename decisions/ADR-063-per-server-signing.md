# ADR-063: Each server signs its own app: the owner of a server holds both release keys (supersedes the publisher-key parts of ADR-011)

**Status:** proposed
**Date:** 2026-12-23

See ADR-011 for the update check, the manifest, the Ed25519 signature scheme and the version order, which this ADR keeps as they are.

## Context

Breaker is self-hosted: many people run a server, and each server serves the app to its own phones. ADR-011 gives the app two release keys, the Android APK signing key and the Ed25519 update-manifest key, and one project owner who holds both and builds, signs and ships the APK.

With one publisher key, every phone on every server trusts the same person, a leak of that key reaches all of them, and no owner of a server can publish an update without that person. Handing the key to each owner spreads the secret to every host.

The app reads the update keys it trusts from one file inside the APK, `assets/update_keys.txt`. An APK can therefore be completed for one server without a change to the app's code.

## Decision

1. **Who holds the keys.** The owner of each server holds the two release keys of that server, and nobody else does. The project holds no key that a server or a phone trusts.

2. **What the project publishes.** On a tag `app-vA.B.C.D` the workflow `.github/workflows/release-build.yml` publishes two files as assets of the GitHub release of the tag: `breaker-A.B.C.D-unsigned.apk`, which has no signature and no update key, and `SHA256SUMS`. The workflow uses the token of its own run and no secret of the project.

3. **The keys of a server.** `server/modules/deploy/scripts/server-keys.sh` makes them once, in `/etc/breaker/release-keys` (mode 0700): `keystore.p12` (the APK signing key, alias `breaker`), `keystore.pass` (its random password), `manifest.key` (the Ed25519 key) and `update_keys.txt` (its public line, the one file of the four that is not secret). It never overwrites a key, and refuses an incomplete set and one whose public line does not belong to `manifest.key`. While an app is served, install and update sign a newer one only with the keys of that app: when the folder is absent, or its keys did not sign the app that is served, they stop with exit 1 and say what follows, and go on only with `--new-app-keys`. Install stops in the same way when no app is served, the folder is absent and the run finds data of the server: that can be a restored server, whose keys are in the owner's copy.

4. **What a server does at install and at update,** when it is given no `--apk`: it asks whether the app release is there; then `server-keys.sh`; then `fetch-release-apk.sh`, which downloads the two files, checks the SHA-256, refuses an APK that has a signature or an update key, adds the server's own `update_keys.txt` and aligns the APK; then `sign-apk.sh`, `write-manifest.sh` and `serve-release.sh`. When the app that is served has the version code of the release or a higher one, none of this runs; a changed address of the server is written into the served manifest, whose signature does not cover the address, when the app is signed with the keys of this server. The tools run in an image built on the server from `server/modules/deploy/images/apk-signer/Dockerfile` and named `breaker-apk-signer:` with the first 12 hex digits of the sha256 of that file, so a changed recipe gets an image of its own.

5. **Where the release comes from.** The line `BREAKER_APP_RELEASE_BASE` of the env file, else the address made from `--remote` when that is a GitHub address, else nowhere. With no address, with the word `none` in that line, or with no release for the tag, install and update say so in one line, publish no app and succeed. A wrong checksum, or a failure of the keys, the signing or the serving, ends with exit 1; the stack keeps running and the app that is served stays.

6. **The website files.** They come from the git checkout of the release. When the website key list has no key in the installed state and none in the incoming release, install and update skip the website signature and log one line. A key on either side keeps the check of ADR-058, also when the incoming list is emptied.

7. **With `--apk`** the owner supplies a signed APK and its manifest signature, and none of the steps above runs.

## What protects a phone

- **From an APK of another server.** Android installs over an app only an APK signed with the same certificate, and each server has its own. The app also refuses an update whose manifest signature does not verify against the keys inside the installed app, and downloads only from the server it is configured for.
- **From a changed APK on its own server.** The app checks the SHA-256 that the signed manifest names.
- **Not at the first install.** The person who installs trusts the server the APK is downloaded from. Nothing on the phone knows that server's keys before that.
- **Not from the owner of its server, or from someone who took that server over.** The keys are on the server, so whoever is root there can sign an update.

## What the checksum proves

The checksum comes from the same place as the APK, so it proves an undamaged download and not who made the APK. Whoever can change the release can change both files. A server that takes the project's release trusts the project's GitHub account and its workflow. An owner who does not want that trust builds the APK from source with `build-apk.sh` and publishes it by hand (`docs/10-release-checklist.md`, section 3).

## When the keys are lost

Lost keys cannot be made again. With a copy of the folder, the owner puts it back and no phone notices. Without one, the owner asks for a new set with `--new-app-keys`, and every phone of that server must uninstall the app and install it again, because neither Android nor the installed app accepts the new keys. `docs/06-sideload-and-install.md`, "The keys of your server", has the steps.

## Reasons

- A leaked key reaches the phones of one server, not of all.
- The project holds no key that a phone accepts, so it cannot send a phone an update directly, and an owner does not depend on the project to publish one. But a server that serves no app or an older one fetches the app release of the project at its next install or update, signs it and serves it, and nobody looks at it first. Whoever can change that release at GitHub therefore reaches the phones of every server that takes its app from there. An owner who does not want that sets `BREAKER_APP_RELEASE_BASE=none`. An app built from source needs that line too: without it, an update that brings a newer app fetches the release and serves it in place of the owner's build. The line covers the app only: the server's own programs come from `--remote`, and they run on the machine that holds the keys.
- No signing secret is in CI, in git or on a host of somebody else.
- The app's code does not change: it trusts the keys in its own file.
- The keys stay on the server, because an update signs without the owner at hand. The cost is that a taken-over server can sign; ADR-011's vault, with a key only on a separate machine, asks for a manual step at every release of every owner.

## Consequences

Rules in: a key set per server, made on that server; an unsigned release without a key; a copy of the key folder as a duty of the owner; one uninstall and install when a phone moves to another server.

Rules out: a publisher key that every phone trusts; the throwaway update key and the CHECK-ONLY APK of ADR-011's amendment on the CI check build; a signed APK or a key among the release assets; a signing secret in CI; making a new key over an existing one, or in silence for a server that serves an app.

**Not decided here:** a signature by the project over `SHA256SUMS`; moving a phone between servers without an install; replacing a server's keys on purpose without an install.
