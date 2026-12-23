# 06 — Sideload & Install How-To (Android)

> For the user and their friends/family. Everything happens over the local
> network or a VPN — no public internet exposure (ADR-042).

## Prerequisites
- Phone on the same VPN as the server, or on the same local Wi-Fi.
- The server's address from the admin: `http://<server address>:<port>`, the
  server's VPN or local address and the stack's one port (`BREAKER_PROXY_PORT`
  on the server, ADR-055). The phone and the browser use that one address for
  everything.
- Plain HTTP: Breaker sets up no certificate and asks you to install none
  (ADR-034). Keep it on the VPN or your own network. An admin who wants HTTPS
  puts a reverse proxy of their choice in front and gives you its `https://`
  address instead.

## Step 1 — For admins: install the server (one time)

> Built and tested with stand-ins; not yet run on a real server. Run on the
> home server as root (the service key file must belong to uid 10001).

1. Install git, Docker with Compose v2, curl, python3, openssl and Java 25 or newer (a JDK, for the build).
2. Run the installer from a checkout of the deploy scripts:
   `server/modules/deploy/scripts/install.sh --remote <git URL of the Breaker repo>`.
   It picks the newest release tag, pulls it, builds the images and starts the stack.
3. The first run creates `/etc/breaker/stack.env` (mode 0600) from
   `server/modules/deploy/.env.example` and the service key file
   `/etc/breaker/sync-api-service-key` (0600, owned by uid 10001). If a required
   setting is still empty it stops and names it: fill it in `stack.env` and run
   the installer again. The settings you choose:
   - `BREAKER_BIND_ADDR`: the server's VPN or private address; never a public
     address or `0.0.0.0` (the installer refuses both).
   - `BREAKER_PROXY_PORT`: the one port phones and browsers use; the
     containers' own ports are never published.
   - `BREAKER_WHISPER_FORWARDER_URL`: the transcription backend.
   - Optional settings are commented lines in `stack.env` (whisper-server's rate
     limits, result time, word timestamps). Uncomment one only to give it a
     value; an empty value stops the server.
   - `BREAKER_TRAINING_PORT`: training's port on the stack network; required
     even with training off, because the compose file names it.
4. The service key: sync-api and training read the same key file,
   read-only. Both containers run as uid 10001, so the file must be owned by
   uid 10001 with mode 0600, or the services refuse to start. whisper-server
   gets the same key in its environment: the installer writes it into
   `stack.env` once. The installer makes the file that way once. The file
   must be a path on the Docker host itself: Docker bind-mounts it from the
   host, and a path Docker cannot see (for example a file inside another
   container or in that container's /tmp) is mounted as an empty directory,
   so the services cannot read a key. Never copy the value anywhere else. To
   change it, run `rotate-service-key.sh` on the Docker host; it replaces the file by rename
   (see the sync-api card's Rotation section).
5. At the end the installer checks that the port listens only on the VPN or
   private address, then prints the **install code** once, for the first
   account (Step 4). Only to a terminal: if you missed it, the `install-code`
   file in the sync-api data volume holds it until the first account exists.
6. Later: `update.sh --remote <git URL>` moves to the newest release, and
   `rollback.sh --remote <git URL>` goes back to the previous one. Both back up
   the databases first, unless you pass `--no-backup`.
7. Training (phrase training on the server, Step 4.4) is off:
   `BREAKER_TRAINING=off` in `stack.env`. Set it to `on` only for a release that
   includes the training service; the installer then also builds the two
   training images and starts them, and the proxy forwards `/v1/training/`.
8. The app: install and update make two signing keys for your server when it has none, fetch the
   unsigned app of the release, sign it with your keys and serve it on the page **Get the App**.
   Copy the keys to a safe place right after the first install (see "The keys of your server" below).
   The app comes from the GitHub releases of your `--remote`; for a remote that is not on GitHub set
   `BREAKER_APP_RELEASE_BASE` in `stack.env`; the address must be readable without a sign-in. With no address or the
   word `none` there (no key is made then), or with no app release for the
   version, the installer says in one line that no app is published and why. When the app you serve is
   newer than the one of the release, it stays, also with one line.
   When phones reach the server by a name or by `https://`, give that address once with `--public-url`
   (install or update); later runs keep it, and the app that is served gets the new address too when it is signed with your
   server's keys. Without it the app's address is the server's own
   address and port, and a phone that uses another address refuses the updates.
   The app of a new version can be on GitHub up to two hours after the version itself. When the installer says that it
   is not at the release address, run `update.sh --remote <git URL>` again later.
   When the app cannot be fetched, signed or served, the run ends with exit 1, but the server is running and an app that
   is served stays. Put right what the message names and run `update.sh --remote <git URL>` again.
   Each run keeps its work in a folder `breaker-publish.…` beside the pulled release; it holds copies of the app and no key, and may be deleted.

### The keys of your server

Your server signs the app with two keys of its own, in `/etc/breaker/release-keys` (the folder
`release-keys` beside your service key file, if you keep that file elsewhere). The project has
no copy, and no other server has the same ones (ADR-063). Phones that install the app from your
server accept updates only from your server.

- **Back up, once, after the first install.** As root, with a medium you keep away from the server
  (`/MEDIUM` is where it is mounted):
  `(umask 077; tar -cpf /MEDIUM/release-keys.tar -C /etc/breaker release-keys)`.
  Whoever has this file can sign updates that your phones accept, so keep it like a password. The database backup of `update.sh` does not hold these keys.
- **Put the copy back** when the folder is gone, or on a new machine before the first install there.
  As root, with no `/etc/breaker/release-keys` in place: `mkdir -p /etc/breaker`, then
  `tar -xpf /MEDIUM/release-keys.tar -C /etc/breaker`. The phones notice nothing.
- **A damaged folder.** When a file of the set is missing or empty, or `update_keys.txt` does not
  belong to `manifest.key`, the server refuses to publish an app and says why; it makes no new key
  beside the others. Move the folder aside (`mv`), never delete it, and put the copy back.
- **Lost, with no copy.** The keys cannot be made again. Without a copy of the lost keys, every phone must uninstall Breaker and install it again from your server.
  While an app is served, `update.sh` makes no new keys by itself: it stops with exit 1 and says what follows, and the stack and the served app stay.
  Look for a copy first. If there is none, tell your users, then run
  `update.sh --remote <git URL> --new-app-keys` with a release that brings a new app version.
- **The app you serve is signed somewhere else** (you give install or update a finished APK with
  `--apk`), or the key folder is the one of another server. The same stop applies, also when a key folder is
  there: install and update compare it with the app that is served. Either go on with `--apk` and
  the same keys, or change to your server's own keys with `--new-app-keys`: every phone then
  uninstalls the app and installs it again, once.
- **`/etc` is under git** (etckeeper, for example). No key is made below a `.git`, so the run ends with exit 1. Keep the
  service key file in a folder outside it (`BREAKER_SYNC_API_SERVICE_KEY_HOST`; `release-keys` is always beside that
  file, so move both), or set `BREAKER_APP_RELEASE_BASE=none` to publish no app.
- **A run that is killed while it signs** can leave a folder `sign-apk.…` in `/tmp` with a copy of the keystore and its
  password. Only root can read it. Delete it.
- **"The manifest that is served cannot be read".** The message names the link `current`. Make it name a whole release
  folder again, as root in the folder that holds it: `ln -sfn releases/<version>-<version code> current`. Then run update again.
- **When someone else may have the keys,** treat them as lost: move the folder aside, use
  `--new-app-keys`, and have every phone uninstall the app and install it again after the next app release.

### Moving a phone to another server

Each server signs with its own keys, so a phone changes servers by one new install:

1. Uninstall Breaker. Uninstalling deletes what the app keeps on the phone: its settings, the speech model and every transcription that is not on the server.
2. Open the page **Get the App** of the other server and install from there (Steps 2 and 3).
3. Enter the other server's address and sign in with an account of that server. Accounts and
   transcriptions do not move between servers.

Changing only the server address in the app is not enough: the app refuses the other server's
updates, and Android does not install that server's APK over yours.

## Step 2 — Enable sideloading (one time)
1. Settings → Security & privacy → **Install unknown apps**.
2. Select your browser / file manager → **Allow from this source**.

> Honest note: Android still shows a standard "unknown app — are you sure?"
> prompt the first time you install a sideloaded APK. That is normal for
> self-hosted apps and is not a virus warning. Verify the APK's SHA-256 (the
> `breaker.apk.sha256` file beside the APK, Step 3) matches what you downloaded.

## Step 3 — Download & install the APK

> The release files are there once install or update has published the app on the
> server (Step 1.8). A Downloads page on the web FE is built (`#download`): it shows the latest release's version, notes and SHA-256, and a download link when the APK address is on the same origin as the page.

1. Ask the admin for the APK link and open it in the phone's browser. It has the form
   `http://<server address>:<port>/releases/<version>-<version code>/breaker.apk`
   (for example `/releases/1.0.0.0-1/breaker.apk`); the newest one is the
   `apk_url` in `http://<server address>:<port>/v1/updates/latest.json`. The
   SHA-256 is beside the APK, at the same path ending `breaker.apk.sha256`.
2. Tap the downloaded file → **Install** → confirm the unknown-app prompt.
3. Open Breaker and enter the server address from the Prerequisites.

## Step 4 — First-run onboarding
1. **Register** (username + password) — one time. The **first** account on a new
   server is the admin and needs the **install code** the admin was shown at the
   end of the server install (Step 1); type it in
   the **Install code** field. After the first account, registration is closed
   until the admin opens it (ADR-043), so ask the admin before you register.
   You stay signed in while you use
   the app: after 30 days without using it the session ends and you sign in
   again (ADR-031). The app keeps working offline either way, and the Settings
   tab shows a quiet notice with a way to sign in when you are signed out (ADR-033).
2. **Grant permissions** (F11): after a short welcome, the app asks for the
   microphone, display over other apps, notifications and the accessibility
   service, one screen each — approve all.
3. **High-power mode** (F12): not built yet; skip this step.
4. **Train your phrases** (F16, optional but recommended): record the wake phrase
   ("Breaker Breaker") and end phrase ("And I'm Gone") 10–20 times each in your
   environment (car, home, etc.). The server trains your personal model; the phone
   downloads it.

> Planned, not built: high-power mode (nothing in the app checks power-saving). Phrase training is built in the code: the server training service (tested in the Python tier, not run on a real server) and the phone-side training client.
5. **Enable Breaker's accessibility service** (one time): Settings →
   Accessibility → Installed apps → **Breaker** → turn it on. This is what
   lets Breaker put your dictated text into whatever app you're typing in; it
   never reads, stores, or sends anywhere any screen content beyond what one
   insert needs in the moment (ADR-022). On Android 13+, a sideloaded app's
   accessibility entry shows as a **restricted setting** at first: open
   Settings → Apps → Breaker → the three-dot menu → **Allow restricted
   settings**, then go back and turn the service on.
   Some phones are different: the names and menus on your own screen may not match these steps.

> **Privacy:** your transcriptions are encrypted with a key derived from your
> password — the server stores them as ciphertext, so a passive admin
> browsing the database sees ciphertext, not your notes. Don't forget your
> password: it's the only way to decrypt them on your own devices. This is
> not a claim that nothing can ever expose a note — an admin can force an
> account reset, and on the web login page specifically, the key-handling
> code is served by this server, so a compromised server is a different
> threat than a passive one; see ADR-006 and ADR-018 for the honest limits.
>
> **Retention:** transcriptions are kept for **3 months**, then auto-deleted.
> Audio files are deleted as soon as transcription finishes. Admins can clear
> the store per-user or for everyone.

## Step 5 — Go
- Say **"Breaker Breaker"** (or shake to bring up the tile, then tap it) → dictate → **"And I'm Gone"** (or tap send).
- Transcriptions appear in the focused field (or clipboard) AND in the app history.
- Everything syncs to the server; view/search/copy from the web FE on any device.

> The web FE shows, searches and copies the user's transcriptions. The phone side of sync is wired into the app (`BreakerApp.kt`, `host/AppThreads.kt`, `wiring/SyncHttpUploader.kt`) but is not verified on a device. The server-side sync routes are built.

## For admins: transcription service + agent tokens

> Built: the admin view in the web FE (shown to admins only), with the users, agent tokens, transcription store, settings and transcription service panels, and the server routes behind them. Not built in that view: the server health detail and the force update check.

- **Transcription service** (Admin panel → Transcription Services): point
  Breaker at your transcription service of choice — a container on the same
  Docker network, a service by IP, or an external URL. Add an API key if the
  service needs one, then hit **Test connection** — Breaker confirms it can
  reach the service before you rely on it.
- **Agent tokens** (Admin panel → Agent Tokens): generate a scoped token and
  give it to an AI agent. The agent calls the Breaker API directly (no Android
  app) and its transcriptions flow through the same FIFO queue, landing in your
  account and showing up on this site. Tokens are revocable at any time.

## Updates

> Built, not tried on a phone: the daily check, the APK download and signature check, the install through the system installer and the daily timer are wired into the app, but nothing has run on a phone yet. An admin sees the Check for updates row on About; the Install row appears once an update is available and held, and runs the install in the background (wired, not tried on a phone). There is no phone rollback (project owner's decision 2026-11-18, ADR-011).

- Breaker checks for updates **once a day** automatically. The app posts one notification per new version to every user who allows notifications, with the title "Breaker update ready" and the text "Version X.Y.Z is available. Tap to install." Tapping it opens the About screen, where every signed-in user can install the update (**Install update**). Your data and settings are preserved.
- **Admins:** the first account to register is admin by default and has a
  **force-check** button (Home menu → About → Check for updates) for immediate checks.
- Updates are **signed APKs** verified against the published SHA-256 before
  install — if the signature or hash doesn't match, the update is refused.

## Troubleshooting
| Symptom | Fix |
|---------|-----|
| The page or the app cannot reach the server | Check that the phone is on the VPN or the same Wi-Fi, and that the address is `http://` with the right port. There is no certificate to install. |
| Settings shows a quiet notice with a way to sign in | You have not signed in yet, or your session ended (30 days without use, or an admin ended it). Sign in again from the notice; the app still works offline |
| Registration says it is closed | The first account exists and the admin has not opened registration (Step 4.1) |
| APK won't install | Enable "Install unknown apps" for your browser (Step 2) |
| Android refuses the APK over the Breaker that is on the phone | The installed app is from another server, or the server has new keys. Uninstall and install again ("Moving a phone to another server") |
| Wake phrase not responding | Train your phrases (Step 4.4); check mic permission |
| Text goes to the clipboard instead of the field | The accessibility service is off or restricted (Step 4.5), or the field is a password field (never filled, by design) |
| Sync stuck | Confirm VPN connectivity; sync retries automatically when sync is on. Sync is on in debug builds and off in release builds until the sync release gate passes |
