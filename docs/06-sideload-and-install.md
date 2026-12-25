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

> Built and tested with stand-ins. The server runs in containers; a first install
> by `install.sh` on a machine that never had Breaker is not confirmed. Run on the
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
   - `BREAKER_NETWORK_SUBNET` and one address in it for each service: the stack's own network; the example
     fits unless you use that range already. The service that keeps the speech models gets no address from
     you: Docker gives it a free one from `BREAKER_NETWORK_SUBNET`, usually one of the first. So do not
     give your own servers the first addresses of that network; the example uses .11 to .15.
   - `BREAKER_WHISPER_FORWARDER_URL`: the transcription service the server uses while
     none is saved on the admin page (see "For admins" below).
   - Optional settings are commented lines in `stack.env` (whisper-server's rate
     limits, result time, word timestamps, the model name). Uncomment one only to give it a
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
5. When the server runs, the installer checks that the port listens only on the VPN or
   private address, then prints a line with the address to open. **Open it in a browser at once
   and make the first account, which becomes the admin** (Step 4.1). Until that account
   exists, whoever opens the address first becomes the admin of your server. You see the
   line twice: as soon as the server answers, and again as the very last line, after the app
   is signed. That can take some minutes, so do not wait for the second one.
   The page opens with the form **Set up the admin account** by itself while the server has no
   account. If it shows Log In because it could not ask the server, press
   **First time on this server? Set up the admin account**.
   If the installer stops with an error after the line `install: swap`, the server can be up
   although you were given no address. Open the address of your server yourself and make the
   account, or put right what the message names and run the installer again.
   **If the server can be reached from the internet**, through a proxy, a port forward or a
   public address of your provider, anyone there can be first. Close that way until the
   account exists, also before a clean install. Make the account at
   `http://<server address>:<port>` (`BREAKER_BIND_ADDR` and `BREAKER_PROXY_PORT` in
   `stack.env`), even when the line names the address you gave with `--public-url`.
   After the first account, registration is closed until you open it. While it is open, the
   website shows **New here? Sign up** under Log In.
   - **Somebody else came first** when you have made no account and the website shows Log In
     with no way to sign up, or registration says it is closed. The same is true when the
     website shows you no **Admin** part under Settings after your first sign-up.
     First try to sign in with the name and password you chose: a sign-up that
     ended with a failed connection can have made the account all the same.
     The way out is a clean install. It deletes every account, every transcription, every
     agent token, the recordings and results that wait on the server, and all that was set in
     the **Admin** part, the transcription service too. With training on, the recorded phrases
     and the trained models go as well. Only a backup in `/var/backups/breaker`, if there is
     one, holds a copy, without the recordings that wait and without training, and Breaker
     has no command that puts it back.
     So do it only on a new server, where nobody has made an account you want to keep.
     Run these commands as root on the server, from `/`, so that no compose file plays a part:

         cd /
         docker compose -p breaker down
         docker volume rm breaker_breaker_sync_api_data breaker_breaker_whisper_data

     With training on, remove the volume `breaker_breaker_training_data` in the same way.
     Then go back to the checkout and run the installer again (Step 1.2).
     The file `stack.env` and your keys in `/etc/breaker` stay.
   - **An update makes no account.** A server that has none stays open to the first sign-up
     after an update too, and `update.sh` does not say so: make the account at once.
     Nothing reads a file `install-code` in the data volume of sync-api, which a version
     before 1.0 made. Nothing reads a line `BREAKER_SYNC_API_INSTALL_CODE_FILE` in
     `stack.env` either, if somebody put one there. You may delete both.
   - **The data is missing.** A server whose data volume is missing or empty, by mistake too,
     has no account and is open to the first sign-up again. So when nobody can sign in on a
     server that had accounts, or the website shows the form **Set up the admin account** there,
     or the installer asks there for the first account without the words
     `if this server has no account yet`, stop the server (`cd /`, then
     `docker compose -p breaker stop`) and look for the data before anybody signs up.
     The accounts lie in the Docker volume `breaker_breaker_sync_api_data`; copies made by an
     install, update or rollback over existing data lie in `/var/backups/breaker`.
6. Later: `update.sh --remote <git URL>` moves to the newest release, and
   `rollback.sh --remote <git URL>` goes back to the previous one. Both back up
   the databases first, unless you pass `--no-backup`.
   After a rollback to 1.0.0 the service that keeps the speech models goes on running beside it. It does
   no harm, and the next update brings it to the right version. Run that next update with the scripts of
   the new release. With the scripts of 1.0.0 it works as well, but when the new release does not start
   properly they do not go back to the old one by themselves.
   Always update sync-api and whisper-server together, never one alone; the two scripts do that. A newer
   whisper-server beside an older sync-api takes dictations but lets them wait in the queue, because that
   sync-api cannot tell it which transcription service to use.
   The first start on a database from an earlier release writes that database
   file anew once, before the server takes any request. It needs free space of
   about 2.4 times the size of the database in the database's folder. With too
   little space, with a database larger than 64 MiB, or on any failure, the
   server starts all the same and tries again at its next start. A database
   larger than 64 MiB is never cleaned; the server logs one line about it at
   each start. A clean-up that is stopped by its time limit is tried again at
   the next start. If the training service restarts at the very moment a delete
   arrives, recordings in a training job's temporary folder can stay for up to
   4 minutes before they are removed; if the training runner itself has stopped
   responding, until it is restarted. After going back to an earlier release
   and updating again, the clean-up does not run a second time, so what that
   release deleted in between can stay readable in the file.
7. Training (phrase training on the server, Step 4.4) is off:
   `BREAKER_TRAINING=off` in `stack.env`. Set it to `on` only for a release that
   includes the training service; the installer then also builds the two
   training images and starts them, and the proxy forwards `/v1/training/`.
8. The app: install and update make two signing keys for your server when it has none (`install.sh`
   over existing data only with `--new-app-keys`), fetch the
   unsigned app of the release, sign it with your keys and serve it on the page **Get the App**.
   Copy the keys to a safe place right after the first install (see "The keys of your server" below).
   The app comes from the GitHub releases of your `--remote`; for a remote that is not on GitHub set
   `BREAKER_APP_RELEASE_BASE` in `stack.env`; the address must be readable without a sign-in. With no address or the
   word `none` there (no key is made then), or with no app release for the
   version, the installer says in one line that no app is published and why. When the app you serve is
   newer than the one of the release, it stays, also with one line.
   An `http://` address in `BREAKER_APP_RELEASE_BASE` is taken too; a run that fetches the app then prints this line:
   "The app release is fetched over plain http; anyone on the network path could swap it before this server
   signs it. Use an https address to prevent that." This is about the server's own fetch of the release and
   not about the way the phones download the app, which can be http.
   When phones reach the server by a name or by `https://`, give that address once with `--public-url`
   (install or update); later runs keep it, and the app that is served gets the new address too when it is signed with your
   server's keys. Without it the app's address is the server's own
   address and port, and a phone that uses another address refuses the updates.
   Each new server address keeps one old release folder, `releases/.unfinished-<version>-<code>.<n>` in the Docker
   volume `breaker_breaker_releases`, about 55 MB, the size of the app. Nothing deletes these folders. You may, when the
   last install or update ended well. A run that was killed can leave one folder more, `releases/.tmp-again`, about as
   large. The next run that publishes the same version clears it, and you may delete it when no install or update runs.
   List the folder `releases` first, then delete one folder by its full name, never by a pattern.
   The app of a new version can be on GitHub up to two hours after the version itself. When the installer says that it
   is not at the release address, run `update.sh --remote <git URL>` again later. When it also says that the release keys
   are missing, and a phone has the app of your server, put them back first (see "Put the copy back" below).
   When the app cannot be fetched, signed or served, the run ends with exit 1, but the server is running and an app that
   is served stays. Put right what the message names and run `update.sh --remote <git URL>` again; only when the last
   line of `install.sh` speaks of the release keys, put them back and run `install.sh` again instead.
   A run works in a folder `breaker-publish.…` beside the pulled release and removes it when it ends well. After a failure the folder
   stays and the run names it; it holds copies of the app and no key, and may be deleted.

### The keys of your server

Your server signs the app with two keys of its own, in `/etc/breaker/release-keys` (the folder
`release-keys` beside your service key file, if you keep that file elsewhere). The project has
no copy, and no other server has the same ones (ADR-063). Phones that install the app from your
server accept updates only from your server.

**What you trust.** The project has no key that your phones accept, so it cannot send them an update directly.
But at an install or update, when your server serves no app or an older one, it fetches the app release of the project,
signs it with your keys and serves it, and nobody looks at it first. At the same version it does so too when the app
that is served is signed with your keys and holds no server address or an old one. So whoever can change that release
at GitHub reaches the phones of every server that takes its app from there. The checksum does not protect you from that:
it comes from the same place as the app and shows only that the download is undamaged. If you do not want this, set
`BREAKER_APP_RELEASE_BASE=none` in `stack.env`, and your server fetches no app. With that line in place you can build
the app from source and publish it by hand (`docs/10-release-checklist.md`, section 3). Without the line, an update that
brings a newer app fetches the release and serves it in place of yours. So does an update at the same version, when your
app is signed with your server's keys and holds no server address (an app built from source holds none) or an old one.
The line covers the app only: the server's own programs and the website come from your `--remote`, and the programs run
on the machine that holds the keys.
The website files are used without a signature check while neither the release nor your server names a website key.
Install and update then say so in one line:
`this release and the installed one name no key for the website, so the website files are used without a signature check`.

- **Back up, once, after the first install.** As root, with a medium you keep away from the server
  (`/MEDIUM` is where it is mounted):
  `(umask 077; tar -cpf /MEDIUM/release-keys.tar -C /etc/breaker release-keys)`.
  Whoever has this file can sign updates that your phones accept, so keep it like a password. The database backup of `update.sh` does not hold these keys.
- **Put the copy back** when the folder is gone, or on a new machine before the first install there.
  As root, with no `/etc/breaker/release-keys` in place: `mkdir -p /etc/breaker`, then
  `tar -xpf /MEDIUM/release-keys.tar -C /etc/breaker`. The phones notice nothing.
  `install.sh` over existing data makes no new keys by itself: with no key folder and no served app it stops with exit 1 once
  the stack runs, and says what to do. Put the copy back and run it again; when no phone has the app yet, give `--new-app-keys`.
  `update.sh` has no such stop, also after an install that published no app: it makes new keys, so put the folder back before
  the first update. `install.sh` sees only data that is there when it starts: on a new machine where the database comes back
  after the install, it has made new keys by then, so the key folder comes first.
- **A damaged folder.** When a file of the set is missing or empty, or `update_keys.txt` does not
  belong to `manifest.key`, the server refuses to publish an app and says why; it makes no new key
  beside the others. Move the folder aside (`mv`), never delete it, and put the copy back.
- **Lost, with no copy.** The keys cannot be made again. Without a copy of the lost keys, every phone must uninstall Breaker and install it again from your server.
  While an app is served, `update.sh` makes no new keys by itself: it stops with exit 1 and says what follows, and the stack and the served app stay.
  Look for a copy first. If there is none, tell your users, then run
  `update.sh --remote <git URL> --new-app-keys` with a release that brings a new app version.
  When `install.sh` stops because the server has data and no keys, run that same install again with `--new-app-keys`.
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
3. Open Breaker. The app from the other server has that server's address in it; when none is set,
   enter it. Then sign in with an account of that server. Accounts and transcriptions do not move
   between servers.

Changing only the server address in the app is not enough: the app refuses the other server's
updates, and Android does not install that server's APK over yours.

### The model copies on your server

The service `model-mirror` keeps checked copies of the speech models for the phones.

- **A stopped download.** Do not stop `model-mirror` alone while it downloads a model. The server then goes on telling
  phones that the model is coming, and a phone without that model waits. Start it again:
  `docker compose -p breaker start model-mirror`. At its start it takes the entry out. A full disk can leave the same
  entry: make room, then `docker compose -p breaker restart model-mirror`.
- **Room on the volume.** After a lost or unreadable `manifest.json` the server keeps every archive it finds. The ones it
  needs are used again; the others stay until you delete them. This lists the archives no manifest names:
  `docker compose -p breaker exec model-mirror sh -c 'cd /var/lib/breaker/models/archives && for f in *.tar.bz2; do grep -q "${f%.tar.bz2}" ../manifest.json || ls -l "$f"; done'`
  Delete a file from this list only when `manifest.json` is there and the log
  (`docker compose -p breaker logs -t model-mirror`) has said `ADDED`, `UPDATED` or `UNCHANGED` for every model since the
  server last started and since the manifest was lost or unreadable, and delete it by its name.
- **One processor core is busy while a phone downloads a model.** From the first byte to the last, about one core of the
  server works at full speed, and about one more for each further download that runs beside it. The busy service is
  `sync-api`, which hands the model to the phone. The website goes on answering, another phone can start its download,
  and the load ends when the download ends. Nothing is broken, and there is nothing for you to do. The cause is Ktor
  3.6.0, a network library built into the server, which tries again and again without a pause while the phone cannot
  take more. Ktor 3.6.1 waits instead.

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
3. Open Breaker. The app from your server has the server's address in it; when
   none is set, enter the address from the Prerequisites.

## Step 4 — First-run onboarding
1. **Make your account** (username + password), one time, **on the website**: open the
   server address in a browser. The app has no form for it. The **first** account on a new
   server becomes the admin (ADR-064). After the first account, registration is closed
   until the admin opens it (ADR-043), so ask the admin before you register.
   Then open **Settings** in the app and tap **Sign in with the website**: the browser opens
   your server's sign-in page, and the website sends you back to the app.
   You stay signed in while you use
   the app: after 30 days without using it the session ends and you sign in
   again (ADR-031). The app keeps working offline either way. While you are signed out,
   Settings says "You are signed out.", with **Sign in with the website** below (ADR-033).
2. **Grant permissions** (F11): after a short welcome, the app asks for the
   microphone, display over other apps, notifications and the accessibility
   service, one screen each — approve all.
3. **High-power mode** (F12): not built yet; skip this step.
4. **Train your phrases** (F16, optional but recommended): record the wake phrase
   ("Breaker Breaker") and end phrase ("And I'm Gone") 10–20 times each in your
   environment (car, home, etc.). The server trains your personal model; the phone
   downloads it.

> Planned, not built: high-power mode (nothing in the app checks power-saving). Phrase training is built: the server training service and the phone-side training client. It has run end to end between a phone and a real server.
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

> The web FE shows, searches and copies the user's transcriptions. The phone side of sync is wired into the app (`BreakerApp.kt`, `host/AppThreads.kt`, `wiring/SyncHttpUploader.kt`) and was tried in debug builds on an emulator, not yet on a real phone. The server-side sync routes are built.

## For admins: transcription service + agent tokens

> Built: the admin view in the web FE (shown to admins only), with the users, agent tokens, transcription store, settings, transcription service and app updates panels, and the server routes behind them. Not built in that view: the server health detail.

- **Transcription service** (Admin panel → Transcription Services): point
  Breaker at your transcription service of choice — a container on the same
  Docker network, a service by IP, or an external URL. Add an API key if the
  service needs one, turn **Enabled** on and press **Save**. The page then tests the
  service by itself, and **Test connection** tests it again; both ask the service the
  server uses at that moment.
  - **Which service counts.** The saved one, within about 10 seconds after Save and
    without a restart; a dictation that is being transcribed ends where it began. While
    nothing is saved, `BREAKER_WHISPER_FORWARDER_URL` in `stack.env` counts. **Use the
    server's own setting** deletes what is saved, the key too, and that line counts again.
    When whisper-server cannot read the setting, it goes on with the last one it read. With
    none read since its start, dictations wait in the queue, and the service status says why.
  - **Enabled off** does not bring the line in `stack.env` back. The server refuses new
    dictations, and those that wait stay in the queue with their audio until you turn it on
    or use the server's own setting. A phone in Auto mode with a model on the phone
    transcribes the dictation itself. In Server mode, and in Auto mode without a model, the
    phone shows that the server failed and keeps the recording, so that one more tap on the
    tile sends it again: for 5 minutes, and only up to 120 seconds of audio.
  - **After a failure** a phone in Auto mode with its own model leaves the server alone for 5
    minutes, and after three failures in a row until the app restarts, its server addresses
    change or a dictation is made in Server or Local mode. So it does not come back at once
    when the service is on again.
  - **How long a phone waits.** 10 seconds for its text, or up to 60 when it is set so, plus the
    length of the recording, and never more than 5 minutes. The text of a dictation that waited
    longer in the queue does not reach the phone.
  - **The API key** goes only to the address saved with it; no page, phone or log shows it.
    The database of sync-api and its backups hold it as readable text: keep the backups like a
    password.
    When you change `http` or `https`, the host or the port and type no key, the saved key is
    deleted, and the page says so before you save. Type the key of the new service. The line
    in `stack.env` takes no key. Over `http` the key can be read on the way, so use `https`
    for a service outside your network.
  - **The address.** Without `/v1` at the end. A host name with an underscore (`_`) does not
    work. Private addresses are allowed. `localhost` is the container of whisper-server, not
    your server: for a service on the same machine use the machine's own address or the name
    of its container. A link-local address (169.254.x.x) cannot be saved, and a saved name
    that leads to one is refused. The line in `stack.env` is not checked for that.
  - **A wrong address** is not repaired by the server. When the test after Save fails, the page
    says: "Saved, but the service did not pass the test. Dictations sent there can fail, and their
    audio is then deleted." At a mistyped address every dictation fails after four tries, and a
    corrected address does not bring it back. The test asks for `/health` and then for
    `/v1/models`: a service that has neither reads as down although it may work, so try one
    dictation.
  - **The model name** is not on the page. The server sends `whisper-1` to every service. When
    yours wants another name, set `BREAKER_WHISPER_FORWARDER_MODEL` in `stack.env` (add the
    line if it is not there) and run `update.sh --remote <git URL>` again (this also moves the
    server to the newest release).
  - **Saved by another version.** A service that was saved while the server ran a version that
    ignored this page, or whose address or key such a version changed after a rollback, is not
    used until you save it again; its key is not used either, so type it again. The page shows it with the line
    "Saved earlier and not in use. Press Save to use it, or remove it below." Look at the
    **Enabled** switch first: a Save with it off refuses every new dictation. Until you save,
    the line in `stack.env` counts. An older release itself uses only that line.
- **Agent tokens** (Admin panel → Agent Tokens): generate a scoped token and
  give it to an AI agent. The agent calls the Breaker API directly (no Android
  app) and its transcriptions flow through the same FIFO queue, landing in your
  account and showing up on this site. You can give a token a last day: it works
  until the end of that day (UTC time). Leave the day empty and the token does
  not expire. Tokens are revocable at any time.

## Updates

> Built: the daily check, the APK download and signature check, the install through the system installer and the daily timer are wired into the app, and an update over an older app from inside the app ran on the emulator. An admin sees the Check for updates row on About (not tried on a phone); the Install row appears once an update is available and held, and runs the install in the background. There is no phone rollback (project owner's decision 2026-11-18, ADR-011).

- Breaker checks for updates **once a day** automatically. The app posts one notification per new version to every user who allows notifications, with the title "Breaker update ready" and the text "Version X.Y.Z is available. Tap to install." Tapping it opens the About screen, where every signed-in user can install the update (**Install update**). Your data and settings are preserved.
- **Admins:** the first account to register is admin by default and has a
  **force-check** button (Home menu → About → Check for updates) for immediate checks.
  It also offers a newer copy of a model when your server has one, with the button **Update model**.
  After Update model the old copy is removed once the new one is whole and verified; if an upstream file passes the checks but the engine cannot open it, the model is gone until the next good upload.
- Updates are **signed APKs** verified against the published SHA-256 before
  install — if the signature or hash doesn't match, the update is refused.

## Troubleshooting
| Symptom | Fix |
|---------|-----|
| The page or the app cannot reach the server | Check that the phone is on the VPN or the same Wi-Fi, and that the address is `http://` with the right port. There is no certificate to install. |
| Settings says "You are signed out." | You have not signed in yet, or your session ended (30 days without use, or an admin ended it). Tap **Sign in with the website** on the same page; the app still works offline |
| Registration says it is closed | The first account exists and the admin has not opened registration (Step 4.1). On your own new server, where you have made no account, somebody else came first (Step 1.5) |
| APK won't install | Enable "Install unknown apps" for your browser (Step 2) |
| Android refuses the APK over the Breaker that is on the phone | The installed app is from another server, or the server has new keys. Uninstall and install again ("Moving a phone to another server") |
| Wake phrase not responding | Train your phrases (Step 4.4); check mic permission |
| Text goes to the clipboard instead of the field | The accessibility service is off or restricted (Step 4.5), or the field is a password field (never filled, by design) |
| Sync stuck | Confirm VPN connectivity; sync retries automatically while you are signed in. Sync is on in every build of the app, release builds included |
