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

1. Install git, Docker with Compose v2, curl and python3.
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

## Step 2 — Enable sideloading (one time)
1. Settings → Security & privacy → **Install unknown apps**.
2. Select your browser / file manager → **Allow from this source**.

> Honest note: Android still shows a standard "unknown app — are you sure?"
> prompt the first time you install a sideloaded APK. That is normal for
> self-hosted apps and is not a virus warning. Verify the APK's SHA-256 (the
> `breaker.apk.sha256` file beside the APK, Step 3) matches what you downloaded.

## Step 3 — Download & install the APK

> The release files are served once the admin has published a release on the
> server (`serve-release.sh`). A Downloads page on the web FE is built (`#download`): it shows the latest release's version, notes and SHA-256, and a download link when the APK address is on the same origin as the page.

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
| Wake phrase not responding | Train your phrases (Step 4.4); check mic permission |
| Text goes to the clipboard instead of the field | The accessibility service is off or restricted (Step 4.5), or the field is a password field (never filled, by design) |
| Sync stuck | Confirm VPN connectivity; sync retries automatically when sync is on. Sync is on in debug builds and off in release builds until the sync release gate passes |
