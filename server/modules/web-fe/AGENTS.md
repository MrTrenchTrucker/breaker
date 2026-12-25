# AGENTS.md — server/modules/web-fe/

## Purpose

Debian container website (client-side decrypt, Trucking UI), APK hosting, admin panel (models are served by sync-api, not here; ADR-068). Debian container website for Breaker: registration, login, and
view/search/copy of the user's transcriptions from any device on the VPN.
Also hosts the APK for download (F15, F17). No certificate handling in Breaker; TLS is the admin's choice through any reverse proxy (ADR-034).

**What is built today.** The website page (`index.html`, `css/site.css`, `js/site-page.js`; see Built: the website page below), the sign-in page (`signin.html`, `css/signin.css` and the scripts under `js/`), the AES-GCM layer, the sign-in page logic, the first-login key bootstrap, the device list, the pending-sealed conversion, the registration modules, the transcriptions modules, the admin panel clients and the microphone modules; see Built below. The admin view mounts the built views (users, agent tokens, store clear, settings, transcription service, app updates); see Built below. In `js/signin-crypto.js` the key derivation, the box public key and the sealing are all built, and `available` is `true` (`js/signin-crypto.js:4`), so the page enables its form once the link is read. Every other page, route and feature described in this card (Pages, Hosting, Security, Search, Responsive, Screens) is planned, not built, unless Built says otherwise.

**Built: the website page (`index.html`).** One page with one view per URL fragment (`js/web-router.js`): `#home` (signed out the Log In card; signed in the status card, the microphone and the Last transcript card), `#setup` (the register form; who finds it follows the server's answer, see Auth below), `#reset` (the complete-reset form), `#history` (the transcriptions view), `#devices` (the device list), `#settings` (the settings view, where the admin sections live), `#download` (the app download), `#how` (How it works) and `#about` (About); `#admin` is an alias that opens the settings view for an admin. `#how` and `#about` are open to everyone, reload and Back keep them, and an unknown address goes to Home. `js/site-page.js` is the only file of it that reads the location, registers window listeners, looks elements up by id in the document or sets the document title (the view modules only create and fill elements under the root they are given; `js/home-status.js` looks up the Home cards by id); it mounts the built views (`mountRegister`, `mountReset`, `mountTranscriptions`, `mountDevices`, `mountDownload`, `mountAdminPanel`, `mountSettings`, `mountSettingsSections`, `mountMic`, `mountHowPage` and `mountAboutPage`) into their roots, each mounted fresh when its view opens and emptied when another opens. History, devices and settings need a session; signed out they fall back to home. The sign-in is `js/web-session.js`: salt, the same Argon2id/HKDF stretch as the sign-in page, login, the stored-key unwrap (or the first-login bootstrap), the box-key tamper check and the pending-sealed conversion, then it keeps the session token, a copy of the data key, the `key_version` and the role in memory. With Keep me signed in ticked, `js/session-store.js` also keeps the session in IndexedDB, encrypted under a key that cannot be exported, and a reload or a new tab opens signed in; without it a reload or a new tab means signing in again. localStorage holds only the reset and key-change dates this browser has named (`js/seen-dates.js`: no name, no token, no key) and the mark of a wipe that did not finish; nothing goes to sessionStorage, a cookie or the URL. Sign out logs the session out (fire and forget), zero-fills the data key and wipes the kept session; `pagehide` zero-fills the data key and logs the session out unless it is kept; a view's own 401 drops the session with no logout call. When the login carries `prev_wrapped_dek` (an unfinished password change), the sign-in re-seals the older rows itself, after the box-key check and before the pending-sealed conversion (`createRekeyAtSignin` in `js/password-change-wrap.js`, over the row step that `createRowStep` in `js/session-deps.js` assembles), and then signs in; the status line counts the entries, and `pagehide` stops the step and the sign-in. A row that cannot be opened is counted, shows as 'cannot be read' in History and can be deleted; when the previous key itself does not open, every older row is counted this way and none is uploaded. A good row that the server refuses (a server error twice, or any other answer except 204, 401, 403 and 429) is counted, named by its History time and tried again at the next sign-in, and does not stop this one. A row that cannot be sent (no answer, 401, 403 or a used-up 429) or a list that cannot be read in full stops the sign-in with a set sentence. A keyless account that carries the previous key is refused. After a sign-in the banner says nothing when nothing is wrong. A reset date and a re-key date are each named once per browser, when the date is new to it (at every sign-in when the browser blocks its storage). The reset is a warning, and so are the lines about older entries that could not be opened, entries the server refused (named by time) and agent results that could not be saved; a warning stays on every page until the session ends. The re-key date is a quiet notice that goes with the next page change. Converted and skipped agent results get no line. The pure checks shared with the app hand-off (the salt answer, the key settings ranges, the login answer, the stored-key unwrap with the box purpose) live in `js/login-steps.js`, which `js/signin.js` and `js/web-session.js` import. The header, the menu head and the sign-in page show the logo (`img/*.svg`, one light and one dark image chosen by colour scheme) and the favicon; the brand logo has its height from `css/site.css`, in the unit `--u` of `css/screen-scale.css`, and the sign-in logo is clamp(11rem, 55vw, 16rem) wide; the download page also shows a Connect your phone panel (`js/connect-panel.js`) with this server's address. `js/download.js` makes the one public call `GET /v1/updates/latest.json`, only when Get the App opens and with a time limit (`js/fetch-timeout.js`), and reads it strictly (version, notes, a 64-hex SHA-256); `js/download-view.js` shows the version, the notes and the SHA-256, and a download link only when the manifest's `apk_url` resolves to this same origin under `/releases/` with no dot segment (the release scripts write `/releases/<name>-<code>/breaker.apk`); any other address shows the release with no link. Every call is a relative `/v1/...` path on the page's own origin, so the site needs the API on the same origin as the page (a path-routing proxy in front of sync-api and web-fe).

**Built: Home, How it works and About.** Signed in, Home shows the status card (`Breaker is on` and the Speech model, Server and Last dictation rows), the microphone, the Last transcript card with its Copy button, and one line for the microphone's sentences. `js/home-status.js` fills the cards and that line. It reads `GET /v1/status` when Home opens, for every signed-in person, and shows the Speech model row only when the answer names the service (ready only while whisper-server is up and `speech-service` is not down); Last dictation holds a placeholder word until the first dictation of the page. Sign out and `pagehide` empty the cards. `js/how-page.js` draws How it works from the sections of the shared source (`shared/modules/info-pages`, ADR-065): the sections about the phone app, many with an animation (a `.gif`, and its first frame as a `.png` for people who asked for less motion), then the steps for this website. It holds none of the words. The build copies the source, its reader and the pictures to `js/info-pages/` (the task `copyInfoPages`; `served_info_pages()` in `tools/assemble_weblibs_test_tree.py` lists the same files for the checks). `js/info-mounts.js` gives the page its loader: it reads the public text without a token and without cookies, and a text that cannot be read shows one failure line under the title. A picture file that is missing is left out. `js/about-page.js` draws About from the same shared module, in the order of its About layout (see "Built: About" below). The server's version comes from `GET /v1/admin/health` and is asked for a signed-in admin only; every other answer leaves the line out and signs nobody out. The two pages need no session and no storage. The looks are in `css/home-shell-look.css`, `css/mic-look.css`, `css/how-look.css` and `css/about-look.css`; `css/screen-scale.css` owns the size unit `--u`. `css/page-looks.css` holds only imports: it takes in `css/setup-look.css`, `css/how-look.css`, `css/about-look.css` and `css/mic-look.css` in this order, so `index.html` needs one link for the four.

**Built: About (ADR-069).**
The website's About draws the same shared About layout as the app, with the same buttons. The layout, its words, the
buttons and the license list are owned by `shared_info_pages` (its card, "About layout"; JavaScript
`about-layout.js`, served at `js/info-pages/about-layout.js`). This module draws them and fills in the live values.
Tested with a fake document and looked at in a browser at phone width; not opened on a phone.

What the page draws, top to bottom, in `ABOUT_PARTS` order (`js/about-page.js`, which imports
`./info-pages/about-layout.js`; every word with `textContent` or `createTextNode`, never `innerHTML`):
1. `h1.about-title` "About", then for each part:
2. intro: one `p.about-line` holding the text before the link word, `a.about-link` (`href` = `INTRO_LINK.url`,
   `target="_blank"`, `rel="noopener noreferrer"`, text `INTRO_LINK.word`) and the text after it, cut at
   `linkStart(text)`. When `linkStart` answers -1, the paragraph is plain text.
3. privacy and credits: `h2.about-heading` with the section title (none when the title is null), then each paragraph
   as `p.about-muted`.
4. setup: `section.about-card` with `h2.about-heading` "Your setup" (`ABOUT_WORDS.setupTitle`), then the rows of
   `setupRows('web')` in order:
   - server-version: `p.about-muted` "Server version: <tag>", asked for a signed-in admin only through
     `GET /v1/admin/health` (`versionOf` in `js/info-mounts.js`); every other answer leaves the line out.
   - server-address: `p.about-row` holding `span.about-muted` "Server address: <host>" and `span.about-chip` with
     `data-state` `checking`, `connected` or `not-connected` and the words `ABOUT_WORDS.checkingConnection`,
     `.connected` or `.notConnected`. The page asks `loadRelease()` once when it mounts: an answer of kind `release`
     or `none` (the server answered) -> connected; kind `failed` -> not connected; until then, checking. The chip also
     follows the answer of every press on Check for updates, by the same rule, and an answer to the mount that comes
     after the answer of a check is not drawn: `Not connected` never stands above a check that worked.
   - check-for-updates: `button.button.button-primary` (`type="button"`) "Check for updates", as wide as the card, the same
     look as the app's filled button, and under it one
     `p.about-muted` with `aria-live="polite"`. A press while a check runs does nothing. A press shows
     `MESSAGES.loading` (`js/download.js:6`), then asks `loadRelease()`: kind `release` -> the text
     "The newest app is <version>. " and `a` "Get the App" with `href="#download"`; kind `none` -> `MESSAGES.none`;
     kind `failed` -> `MESSAGES.failed`. The two new words live in `ABOUT_UPDATE` (below).
5. buttons: for each `ABOUT_BUTTONS` entry, in order: with a `url`, `a.button.button-outline` (`href` = url,
   `target="_blank"`, `rel="noopener noreferrer"`, text = label); the licenses entry is
   `button.button.button-outline` (`type="button"`, `aria-expanded="false"`, `aria-controls="about-licenses"`, text
   "Open source licenses"). The label never changes; `aria-expanded` follows the panel. The four stand in one column
   with `var(--space-m)` between them (the lip of a button hangs 4 px below its box, so about 8 px stay visible, as in
   the app), each as wide as the column, the same look as the app's outlined buttons.
6. the panel `div#about-licenses.about-licences`, `hidden` until the licenses button opens it, directly after that
   button: one `button.about-licence-row` (`type="button"`, `aria-expanded`) per `ABOUT_LICENSES` entry, in order, its
   text the entry's `title`. A press on a row reads the file once through `loadNotice(file)`, keeps the text, and shows
   it in `pre.about-notice` directly under the row; one file is open at a time; a second press hides it. A read that
   fails shows `p.about-muted` `ABOUT_WORDS.licenseUnreadable` under the row and is made again at the next press. A
   press while that row's read runs asks for nothing again, but makes it the row pressed last: the row pressed last is
   the one that opens. The pressed row is brought back into sight right after the press, and again with its text when
   the reader has not scrolled it away.
7. convoy: `p.about-line`.
Nothing else: no license text outside the panel, and no word on the connection outside the chip.

Names:
- `js/about-page.js`: `export const ABOUT_TEXTS = Object.freeze({ title: 'About' })` (every other word is one of
  `ABOUT_WORDS` of the layout); `export const ABOUT_UPDATE = Object.freeze({ newest: 'The newest app is ', getApp: 'Get the App' })`;
  `ABOUT_FAILED`, the line of a page whose text cannot be read.
  `export function mountAboutPage({ root, document, host, load, loadNotice, loadVersion = null, loadRelease })`:
  `loadNotice(file)` answers the text of one license file (a rejection is a failed read); `loadRelease()` answers the
  object of `loadRelease` in `js/download.js:71-77` and never rejects. `ready` settles when the page is drawn;
  `dispose()` empties the root, and the status, check and license answers that come after it or after a later mount
  draw nothing.
- `js/info-mounts.js`: `export function mountAboutPage({ root, document, fetchFn, host, origin, getToken = () => null, isAdmin = false })`
  (`js/site-page.js` passes `location.origin` as `origin`). It builds `loadNotice = (file) => textOf(fetchFn, NOTICES + servedNotice(file))`
  with `const NOTICES = 'js/info-pages/notices/'`, and `loadRelease = () => releaseOf(createDownloadNet({ baseUrl: '', fetchFn: (url, init) => fetchFn(url, withTimeout(init)) }), origin)`, where `releaseOf` is `loadRelease` of `js/download.js`.
  `export function servedNotice(file)`: `file + '.txt'` when the part after the last `/` holds no `.`, else `file`
  (so `LICENSE` -> `LICENSE.txt`, `NOTICE` -> `NOTICE.txt`, `licenses/bouncycastle.LICENSE.md` unchanged).
- Files the website serves for the panel (`build.gradle.kts`, task `copyInfoPages`): the repo's `LICENSE` as
  `js/info-pages/notices/LICENSE.txt`, `NOTICE` as `js/info-pages/notices/NOTICE.txt`, and every file of the repo's
  `licenses/` and `tools/sherpa-asr/licenses/` under the same path below `js/info-pages/notices/`, and the `LICENSE` of each
  library `copyWebLibs` serves as `js/info-pages/notices/shared/modules/web-libs/<library>/LICENSE.txt`; that is exactly one served file per `ABOUT_LICENSES` entry. `served_info_pages()` in `tools/assemble_weblibs_test_tree.py` and the signed list (`write-web-manifest.py`)
  hold the same files, and `about-layout.js` has its import-map entry in `index.html` and `signin.html`.
- `css/about-look.css` holds, with tokens only: `.about-heading` (the `about-title` face at the body size, 1.125rem),
  `.about-muted` (the text size in the muted colour), `.about-card` (background `var(--color-surface)`, a
  `var(--stroke)` border in `var(--color-trim)`, padding `var(--space-m)`, rows `var(--space-s)` apart, its button as
  wide as the card), `.about-row`
  (flex, wrap, `align-items: center`, gap `var(--space-s)`; the address takes at most half of the row, and from 600 px on
  all but 8.5rem of it, so Connected and Not connected stand beside it), `.about-chip` (a small outlined pill; `data-state`
  connected `var(--color-sent)`, not-connected `var(--color-danger)`, checking `var(--color-text-muted)`),
  `.about-link` (underlined, `var(--color-accent)`), `.about-licence-row` (full width, left aligned,
  `text-transform: none` and `letter-spacing: normal` to undo `controls.css:39`, `white-space: normal`,
  `overflow-wrap: anywhere`, `min-height: var(--touch-target-min)`, body face and size).

**Built: the admin sections, inside the settings view.** They show for a session whose login answered `role: "admin"`; the menu carries no admin link; `#admin` is an alias that opens the settings view for an admin, and anyone else who opens it lands on Home. The server checks the role on every admin route, so a role taken away since the login shows the views' own refusal sentences. `js/admin-panel.js` mounts the built admin views into their own roots (users: set or clear the admin role and reset an account, for a user picked from the list, the one-time code shown once with a Copy button; agent tokens; the transcription store clear, for one picked user or for all; the token and the store views share one call of the user list, with the time limit of `js/fetch-timeout.js`, and the users view has its own without one, so that a reset is never cut off; the settings switches; the transcription service: a configure form (`js/admin-service-view.js`) with the name, the base URL, the API key (write-only, never echoed) and the Enabled switch, plus the Save, Test connection and Use the server's own setting buttons, a note line that says which service is in use (`SERVICE_NOTES`) and one status line that shows `Transcription service: checking.` until the status answer is read, then reachable, not reachable, switched off or not configured; `mountAdminService(root)` draws it with its `SERVICE_TEXTS` sentences, Save sends `PUT /v1/admin/transcription-service` and Test connection sends `POST /v1/admin/test-service` through `js/admin-service-net.js`, the test answers `Save first: the test checks the saved settings.` while edits sit unsaved, and `js/admin-panel.js` reads the whisper-server and speech-service entries of the `/v1/status` call it makes; the app updates: check now, busy line, result or error message) and makes one `GET /v1/status` each time the view opens, drawing one line per down service through `status-banner.js` (or one all-up line, or one could-not-be-read line). The first-seen-down times live in the page for the session only and are dropped at sign-out. Not built in the admin view: server health detail. Built: the server's latest git tag, one line in the Services card, read with GET /v1/admin/health through js/admin-health-net.js, js/admin-health.js and js/admin-health-view.js, mounted by js/admin-panel.js into #admin-git-tag-root.

**Pages:**
- **Home** — built as the `#home` view of `index.html`: the Log In card when signed out, the parts of the app when signed in (see Built: Home, How it works and About). It has no hero card and no app card; the app download is the menu row Get the App.
- **Auth** — login form; **registration** (F22) is the `#setup` view. The page asks `GET /v1/auth/setup` and follows the
  answer: once at load, at each end of a session (the button, another tab, a 401) and after a registration that shows an
  account. While the last answer was "no account" it asks also at each change of the fragment and at a return from the
  browser's memory, so Log In is there soon after somebody made the account elsewhere; it never asks by a timer.
  With no account a signed-out visitor finds the setup of the **admin** account alone, in place of Home and of the reset.
  With registration open the Log In card has the line `New here? Sign up`, and the form is headed `Sign up`. With
  registration closed there is Log In alone, and `#setup` goes to Home. Without a usable answer (429, 503, an odd or no
  answer) the page keeps what it heard last, and while it has heard nothing it shows Log In with a link to the first
  sign-up, as `index.html` has it. A kept sign-in that comes back at `#setup`, an address the page may have written
  itself, opens Home. An answer never redraws a signed-in page, and it waits for the end of a restore. A setup form that
  runs or was just answered stays, so that its answer can be read.
  `createSignUp` in `js/register-net.js` keeps the answer, `resolve`, `titleOf` and `onAnswer` in `js/web-router.js`
  hold the rules, `paintSignUp` in `js/register-view.js` writes the words.
  **Complete reset** — built as the `#reset` view of `index.html`
  (`js/reset.js`, `js/reset-net.js`, `js/reset-view.js`); linked from the
  Log In card ('Have a reset code?'):
  username, the one-time code (out-of-band, from the admin) typed by hand, and a new
  password, posting to `POST /v1/auth/complete-reset` (ADR-018); this page
  then runs the exact same client-side key bootstrap as a first-ever login
  (below).
- **Dashboard** — user's transcriptions: list, search, copy; sync status. On
  login, a banner reads "this account was reset on \<date\>" when `reset_at`
  is new to this browser, and "keys last changed on \<date\>" when
  `rekeyed_at` is, each on its own (ADR-006/ADR-018) — these are the actual
  signals a reset happened, not "the old password stopped
  working," which fires on every reset, legitimate or not.
- **Admin panel** (admin only) — manage users (assign/revoke admin), app updates (check now, busy, result or error), latest GIT tag. **Reset account**
  action per user: calls `POST /v1/admin/reset-account` and shows the
  returned one-time code once, for the admin to relay out of band; the panel
  does not send it anywhere itself (ADR-018).
  **Delete account** action per user (ADR-066): under the button stands the question with `Delete` and `Cancel`, and
  nothing is sent before `Delete` is pressed; then one `POST /v1/admin/delete-account` with the body
  `{"username": name, "confirm": name}` (`js/admin-delete-account.js`, mounted by `js/admin-users-view.js`). The page
  picks its sentence by the status and the `error` word, never prints the server's message, and reads the user list
  again after 200, 202 and 404; the agent token rows and the two name lists (token owner, store) are read again with it.
  The button is off for the admin's own name. Tests:
  `src/test/js/admin-delete-account.test.mjs`.
- **Admin → Transcription Services** (F26): configure the transcription service
  endpoint — name, base URL (Docker network / IP / external), optional API key,
  enabled. After a Save with **Enabled** on, the page tests by itself; **Test
  connection** checks the service in use and reports reachable/unreachable. **Use
  the server's own setting** asks first and then deletes the saved service and its
  key. Admin-only (T20).
- **Admin → Agent Tokens** (F27): generate scoped tokens (name, optional
  last day, owner picked from the users), list, revoke. Agents use them against the API
  directly; results land in the owner's account.
- **Admin → Store** (F29): clear the transcription store per-user or for all
  users (with confirmation). Retention status shown (3-month TTL, F28).
- **Downloads → Models** (F30): not a web-fe page (ADR-068 and its Amendment): a phone with a server address downloads models from the owner's server, served by sync-api (see Hosting),
  and a phone without one, or whose server does not answer, downloads them from GitHub by archive name; the website has
  no model download view (see Parked).

**Built (ADR-036): sign-in hand-off page** (the page shell and the flow logic are built, see Built below; the derivation, the box public key and the sealing are built; `available` is `true` (`js/signin-crypto.js:4`), so the form is enabled). When the app opens the Auth page with a one-time challenge and the app's public key, the page signs the person in. It then derives the KEK in the browser, unwraps the account's keys and seals them to the app's public key, and sends the browser back to the app through the `breaker://` link with a one-time code. The honest limit below applies to that sealing step too: this container serves the page's JavaScript.

The planned address of the sign-in page is `<server>/signin.html#challenge=<43>&app_key=<43>`. The challenge and the app's public key sit in the URL fragment, never the query, so they are not sent to the server and stay out of access logs and the Referer header. `challenge` is 43 URL-safe characters (the base64url SHA-256 of the one-time secret). `app_key` is the app's X25519 public key as 32 bytes of base64url without padding, which is 43 characters. Both are shape-checked before the password field is enabled, and any other fragment gives one error and no form. The page clears the fragment with `history.replaceState` right after reading it. When sign-in is done the page opens `breaker://handoff?code=<43>` (the one-time code from the start route) with `location.replace`, so the return link is never left in the history.

**Built now: the AES-GCM layer and the sign-in page logic.** The AES-GCM layer (`src/main/resources/web/js/aesgcm.js`) wraps and unwraps the
account's data key (60 bytes: nonce 12, ciphertext 32, tag 16, AES-256-GCM under the 32-byte key,
empty associated data) and seals and opens records (nonce 12, tag 16, associated data given by the
caller as bytes). It uses the vendored copies of @noble/ciphers 2.4.0 in
`shared/modules/web-libs/noble-ciphers/` (seven files, never edited, pinned by hash).
The sign-in page logic is two ES modules: `signin-link.js` (pure helpers for the
link fragment, the base64 forms and the password bytes) and `signin.js` (the flow from the sign-in link to
the return link). In `signin.js` every crypto step is an injected function (`getSalt`, `derive`, `login`,
`boxPublicKey`, `seal`, `startHandoff`); only the two key unwraps use the real `aesgcm.js`, through `unwrapKeys` in `js/login-steps.js`. The page shell is built now too:
`signin.html`, `css/signin.css`, `js/signin-page.js` (the DOM glue, the only sign-in file that touches the document and the window), `js/signin-net.js` (the four calls to the server's own routes, the logout one fire and forget) and `js/signin-crypto.js` (`available` is true, at `js/signin-crypto.js:4`; `derive`, `boxPublicKey` and `seal` are built and never throw (`boxPublicKey` returns the 32-byte X25519 public key through the served noble-curves copy, or null for a bad key; `seal`, in `js/signin-seal.js`, returns the libsodium sealed-box bytes, or null for a bad input), so the form is enabled once the link is read). `js/signin-kdf.js` holds the Argon2id and HKDF-SHA256 steps that `derive` calls.
The page links `css/tokens.css`, which is not in this folder: the web-fe image copies it from `shared/modules/ui-tokens/src/main/resources/tokens.css` and nginx serves the static tree. The end-to-end test is built: `src/test/js/signin-e2e.test.mjs` runs the real page with the real crypto, including the keyless bootstrap (`:280`).
The `random` option of `createCipher` is a test hook: page code must never pass it.

**Built now: the device list module (ADR-035, ADR-036), mounted by the website page (`#devices`).**
Three ES modules with no page around them: `devices-net.js` (the four calls to the server's own
device routes: list, sign out one, sign out all, rename), `devices.js` (the flow, every dependency injected,
the fixed message per status, the name check before a rename call, no DOM access) and `devices-view.js` (`mountDevices(root, deps)`, the
DOM part, textContent only). The view builds its own list, message element, one sign-out button and one Rename button per
row (Rename opens an inline editor: the Device name field, Save name and Cancel) and a "Sign out all my devices" control behind an in-view confirm step. A device name from the
server is untrusted text and is written with textContent. `js/site-page.js` mounts it in the `#devices` view.

**Built now: the pending-sealed conversion module (ADR-018), wired into the sign-in page (`js/signin-page.js:74-84`) and used by the password change (`js/password-change-waiting.js`).**
Five ES modules: `pending-sealed-net.js` (the one call to the server's own
route, `GET /v1/sync/pending-sealed`, with the bearer token, no cookies, no cache and no body) and
`pending-sealed.js` (`createPendingSealed({ unseal, encrypt, upload, fetch })` and its `run(token,
boxPrivateKey, keyVersion, render)`: every dependency injected, no DOM, no network and no storage of
its own); `unseal.js` (the sealed-box opener, `unseal(box, recipientPrivate)`, null on any bad input); `conversion-encrypt.js` (`createRecordEncrypt`, strict server R1 body check then AES-256-GCM seal under the record AAD); and `conversion-upload.js` (`createRecordUpload`, `POST /v1/sync` with `{client_id, key_version, encrypted}`). For each listed row it decodes the sealed box as strict padded base64, unseals it with the
box private key it was given, encrypts the plaintext through the injected `encrypt` (told the record
id and the key version, so the caller can bind them as the AAD of ADR-006), wipes the plaintext as
soon as `encrypt` has answered, and uploads with the pending record's id as the client id at that
`key_version`. The answer is a summary of converted, skipped and failed rows. One bad row never
stops the others: a row that is malformed, that unseal or encrypt refuses, counts as skipped, and an
upload that is not confirmed or that throws counts as failed. A 401 or 403 on the list stops the run
as signed out, and any other answer that is not a list is a list failure, never an empty account.
The opening function is built (`js/unseal.js`), and `js/signin-page.js:74-84` calls the
conversion, and the wire encoding of the encrypted body is left to the injected `encrypt` and
`upload`.

**Built now: the first-login key bootstrap (ADR-006), wired into the sign-in page.** Two ES modules: `bootstrap-crypto.js` (`createBootstrapCrypto().bootstrap(kek)` draws a fresh 32-byte DEK and a fresh X25519 box key pair, wraps the DEK under the KEK and the box private key under the DEK, never under the KEK, and answers `{ dek, boxPrivkey, boxPubkey, wrappedDek, wrappedBoxPrivkey }`) and `bootstrap-net.js` (`createBootstrapNet().postKeys(token, members)` makes the one call, `POST /v1/auth/keys`, with the three padded-base64 members, the bearer token, no cookies and no cache). `js/signin-page.js:69,95-96` wires both into the sign-in flow, and `src/test/js/signin-e2e.test.mjs:280` runs the keyless account through the real page.

**Built: the registration modules, mounted by the website page (`#setup`).** ES modules: `register.js` (`createRegister(deps)`: policy check, a fresh 16-byte salt, the sign-in stretch, the register call, then the first login and, for a keyless new account, the same bootstrap), `register-net.js` (`createRegisterNet()`: `register(members)`, the call `POST /v1/auth/register`, and `setup()`, the question `GET /v1/auth/setup`; `createSignUp` keeps its answer), `register-policy.js` (`checkPassword`, the 12-code-point NFC floor) and `register-view.js` (`mountRegister(root, ...)`, the DOM part, and `paintSignUp`, the words for who may sign up; textContent only). `src/test/js/register*.test.mjs` cover them; `js/site-page.js` mounts the register form in the `#setup` view. After a registration that stored the new account's keys, `register.js` hands the token and a copy of the data key to the optional `adopt` dependency (`web-session.js` `adopt`), so the page signs the person in and shows one banner line, `Account created. You are signed in as <name>.`; a refused key upload adopts nothing. The registration's own first login leaves its server session alive when the keys were not stored (`register.js` does not log it out).

**Built now: the transcriptions modules, mounted by the website page (`#history`).** Three ES modules: `transcriptions-net.js` (`createTranscriptionsNet()`: `GET /v1/transcriptions`, `GET /v1/transcriptions/older`, `DELETE /v1/transcriptions/{client_id}`), `transcriptions.js` (`createTranscriptions`: list, client-side search, copy, delete one, every dependency injected) and `transcriptions-view.js` (`mountTranscriptions(root, ...)`, the DOM part, textContent only, delete behind an in-view confirm). `decryptRowText` in `transcriptions.js` reads the decrypted plaintext with the same strict R1 reader the writer uses: `isStrictBody`, shared from `conversion-encrypt.js` at the server's `decodeBody` level (either source, `local` or `server`, any key order; no second scanner). Rows whose plaintext is not a valid R1 body show as unreadable; the writers only produce R1 (the phone's `RecordKeyPush` builds `SyncBody` and calls `SyncBodyCodec.encodeBody`; the server stores the client's encrypted string verbatim). A refused plaintext shows the fixed 'cannot be read' and keeps its place. A row that the server refused to renew at this sign-in says instead that it could not be renewed, is a good entry and is not to be deleted; in a session that does not know which rows were refused (one restored after a reload), a row below the account's `key_version` shows 'cannot be read here', and its delete question adds 'A new sign-in may open it.' After a delete-all run reloads the list, `transcriptions-view.js` re-applies the current search term when the reload worked (the run answers `ok`, `partial` or `maybe_deleted`) and, for `partial` and `maybe_deleted`, keeps the run's own words on screen; a reload that fails clears the drawn rows and shows that the list could not be read, so no row that may be gone stays on screen. Delete all reloads the list once after every stop except a sign-out (401 or 403) and a refusal of the very first delete with a 4xx status, which means the delete did not happen. A server error (5xx), a dropped request or a timeout on the first delete may have come after the delete went through, so the run reloads and ends as `maybe_deleted`, which says the transcriptions may or may not have been deleted. A list page that says more without a usable next cursor is a list failure, not the end of the list, in both list walks (`transcriptions.js` and the row walk of the password change). The transcriptions net, the password change net and the record upload each pass their request through `js/fetch-timeout.js`, so a hung connection ends as a dropped request. The row step of the password change, which the website sign-in also runs, retries a row upload that the server rate-limits (429) through an injected timer (`js/password-change-backoff.js`: the Retry-After seconds, capped, within a bounded total wait; a spent budget stops the run and the rows left count as not re-encrypted), shows a waiting line while it waits, and never retries a timeout. `src/test/js/transcriptions*.test.mjs` cover them; `js/site-page.js` mounts the view in `#history` with the session's token and data key.

**Decided, to build (ADR-061): the website History shows the newest take first, by the time it was spoken.** `js/transcriptions.js` gets the one sort, a pure function over the decoded rows: key = the `created_at` stamp of the decrypted version 1 body, then the change number, both descending; a row whose body cannot be read has no stamp, sorts by `stored_at_ms` and keeps its fixed words; rows are never dropped. `js/transcriptions-view.js` draws the spoken time, not `stored_at_ms`. An older page from `GET /v1/transcriptions/older` is merged into the same sorted list and lands below the rows shown; a refreshed list puts a new take on top. The server routes keep change order (the sync pull cursor needs it) and get no sort parameter. Tests: newest on top; equal stamps ordered by change number; an unreadable row placed by its stored time; an older page merged below; a new take placed on top; search, copy and delete unchanged. Until it is built the list is oldest first.

**Built now: the admin status banner modules (ADR-044 point 4), drawn in the admin view (`#admin`) by `js/admin-panel.js`.** Two ES
modules with no page around them: `status-net.js` (the one call to the server's own
`GET /v1/status`, with the bearer token, no cookies, no cache and no body; a network
error rejects and is caught by the future page code, and the call never retries) and
`status-banner.js` (pure: `parseStatus` accepts only a 200 answer whose `services` is an
array of 1..20 objects with a plain-string name and a boolean `up`, and `nextBanner`
turns a known answer into one plain-text line per down service, remembering per service
the first time this browser saw it down; no DOM, no fetch, no clock of its own, and the
HH:MM formatter is injected so the module is testable). A `speech-service` that is down keeps its
`reason`, and its line says in words what is wrong instead of naming the service; an unknown reason reads as not reachable. `since` is counted from when
this browser first saw the service down, not from the server's own start of the outage.
`js/admin-panel.js` calls them once each time the admin view opens; the status memory is kept by the page for the session only.
Home uses the same call and `parseStatus` for its Speech model row (`js/home-status.js`).

**Built: the admin panel client modules, mounted in the admin view (`#admin`) by `js/admin-panel.js`.** Sets of ES modules, each set with no page around it. The users modules (`admin-users-net.js`, `admin-users.js`, `admin-users-view.js`) set or clear a person's admin role and reset an account, showing the returned one-time code once for the admin to hand over out of band. The agent token modules (`admin-tokens-net.js`, `admin-tokens.js`, `admin-tokens-view.js`) list, create and revoke scoped tokens, showing a new token once with a Copy button; the create form (`admin-tokens-form.js`) gives every box a visible label, and the expiry (`token-expiry.js`) is a day: the token works until the end of that day in UTC, and a day in the past is refused in the page. The store modules (`admin-store-net.js`, `admin-store.js`, `admin-store-view.js`) clear one user's transcription store or every user's, on the server and on their phones. Four parts are shared by these views: `select-field.js` is the only maker of a drop-down (its look, with the arrow, is `css/select-look.css`) and reads the user list; `user-pick.js` picks one user from that list and shows a typed field when the list is cut or cannot be read; `copy-part.js` is the Copy button of a value shown once, with its status line; `question-place.js` puts the confirm question under the row it is about and gives the focus back. The settings modules (`admin-settings-net.js`, `admin-settings.js`, `admin-settings-view.js`) read and set the on/off settings. The transcription-service modules (`admin-service-net.js`, `admin-service-view.js`) configure the transcription service with the form and its Save, Test connection and Use the server's own setting, described in the admin view above. Every call carries the bearer token passed in, with no cookies, no cache and no retry, and a rejected call is answered with a fixed network sentence rather than thrown into the page. The destructive actions carry an in-view confirm that names its target and sends nothing before it is used. A secret is written with `textContent` into one element and cleared by its dismiss control. Each set keeps every sentence on screen in one frozen exported table and has its own node tests. `js/admin-panel.js` mounts the views in the admin view of the website page.

**Built: the microphone modules and the Home microphone card.** The microphone modules under `js/` are `mic-capture.js`, `mic-wav.js`, `mic-worklet.js`, `mic-flow.js` and `mic-save.js`, pinned in the page head of `index.html` and `signin.html`, and `site-page.js` mounts the card on Home for a signed-in visitor. `mic-wav.js` packs a take into WAV bytes: `SAMPLE_RATE` is 16000 and `CHANNELS` is 1, and `encodeWav(samples)` takes an Int16Array and answers a Uint8Array holding a 44-byte RIFF header and the PCM data, or null for every refusal. `mic-capture.js` records the take in 16 kHz mono: `WORKLET_PATH` is `js/mic-worklet.js`, `PROCESSOR_NAME` is `mic-processor`, `REFUSALS` is a frozen table with `NO_STREAM`, `NO_AUDIO`, `REFUSED`, `NO_CONTEXT` and `NO_SOURCE`, `resample(input, fromRate)` interpolates onto the take rate, `toPcm16(input)` turns unit samples into sixteen-bit signed samples and `createCapture(deps)` answers a frozen `{ start, stop, level }`. `mic-worklet.js` runs in the worklet global scope: `MicProcessor` extends `AudioWorkletProcessor` and posts each render quantum as a Float32Array, and `registerProcessor('mic-processor', MicProcessor)` registers the processor. `mic-flow.js` is the state machine over the capture, the WAV encode and the transcription upload: it imports `encodeWav` from `mic-wav.js` and `createTranscriptionsUpload` from `transcriptions-upload.js`, and `createMicFlow(deps)` answers a frozen `{ start, stop, cancel, getState, getDetail }`. The flow owns the states `idle`, `recording`, `sending`, `result`, `error` and `refusal`, with `REASONS` and `SENTENCES` as frozen tables, the recording cap `DEFAULT_MAX_DURATION_MS`, the poll delay `POLL_DELAY_MS` of 1000 milliseconds and `MAX_ATTEMPTS` of 5. `mic-view.js` is the DOM view: `mountMic(root, deps)` builds the microphone, the cross and the check inside the root it is given and shows no words: `onResult` carries the text of a finished take with its length and the time it ended, and `onSentence` a sentence, and Home shows both; `mic-save.js` stands between the card and Home: it shows the text first, then seals the take with the data key in the browser and sends it through `POST /v1/sync` into the person's History (ADR-067), says `Saved to History` or `Not saved to History. Copy the text.` while the text is on the page, names a lost take again when a newer one replaces its text, leaves the words of a failed copy standing, repeats a failed send once with the same client id, and sends and says nothing once another session is there; it reads the token through the session getter and builds the flow, the capture and the upload on the first tap, so no permission request and no network call happens before that tap. `mic-wav.js` is imported by `mic-capture.js` and `mic-flow.js`; `mic-view.js` imports `mic-flow.js`, `mic-capture.js`, `transcriptions-upload.js`, `mic-level.js` (the level of a take, measured from its room), `mic-shapes.js` (the drawing), `mic-texts.js` (the words), `mic-cancel.js` and `mic-send.js`; `site-page.js` imports `mic-view.js`. A take that runs ends when another page opens.

**Built: the control hover states (`css/controls.css`).** Each hover rule carries the guard `:not(:disabled):not([aria-disabled="true"])`. `.button-primary` and `.toggle-on` take `var(--color-primary-hover)` on hover; `.button-outline` and `.toggle-off` take `color-mix(in srgb, var(--color-accent) 12%, var(--color-bg))`; `.button-danger` takes `color-mix(in srgb, var(--color-danger) 85%, black)`.

**Hosting:**
- `/releases/<name>-<code>/breaker.apk` — the signed APK of a release, under the path the update manifest's `apk_url` names (served read-only by the web-fe nginx `/releases/` location; the release scripts write it).
- Published SHA-256 for the APK on the download page (tamper check).
- Models are NOT served by web-fe (ADR-068). sync-api serves them
  (`GET /v1/models/manifest.json` and `GET /v1/models/files/{sha256}`) with no token and a per-address rate limit
  (ADR-068 Amendment A1), on the same origin through the path-routing proxy that already sends `/v1/...` to sync-api.
  The rate limit lives in sync-api's counter store, which web-fe's nginx does not have, so web-fe gets no models
  location and does not mount the models volume (the copies are kept by `server/modules/model-mirror`; the deploy card holds
  the volume).

**Security:** standard web hardening — plain HTTP on Local Server; CSP, input
escaping, no secrets in frontend. No certificate handling in Breaker; TLS is the admin's choice through any reverse proxy (ADR-034). All data fetched via `sync-api` with the
user's token; the FE itself never touches raw audio.
The device list sends the user's session token only as a bearer header on the three device calls; no
cookie, no cache, no storage, and no token in the URL. A hostile device name renders as literal text.

**Client-side derivation and decryption (F24, ADR-006):** transcriptions
arrive as ciphertext (once the account has bootstrapped — see below). The
browser derives one Argon2id output from the user's password and the
account's salt (64 MiB, 3 iterations, parallelism 1 — same parameters and
KDF version as the Android app, and this page refuses to derive against
weaker parameters if the server ever hands them back) and HKDF-splits it
into a KEK and an auth verifier; it sends only the verifier to log in,
unwraps the DEK locally with the KEK, and decrypts with AES-256-GCM **in the
browser**. The browser does exactly what Android does. It normalises the
password to Unicode NFC with `String.prototype.normalize('NFC')` and encodes it
as UTF-8, with no case folding, no trimming and nothing else, so a password
typed composed or decomposed still logs in. Before it derives anything it
checks the parameters: memory 64 to 256 MiB, iterations 3 to 10, parallelism 1
to 4, output length exactly 32 bytes, whatever `kdf_version` is claimed (login
hands the stored values back, and a buggy or hostile one must not make the page
try to allocate it); a `kdf_version` other than 1 is refused before the range checks, and both give the same `kdf_refused` result;
the output length is fixed at 32 bytes by kdf_version 1 and is not sent.
The HKDF step is HKDF-SHA256 Extract with an empty salt (RFC 5869
treats it as 32 zero bytes) over the 32-byte Argon2id output, then Expand with
`info` set to the ASCII bytes of the label (`breaker-kek-v1` or
`breaker-auth-verifier-v1`) and length 32. The KEK and the auth verifier are
each exactly 32 bytes, the page sends exactly 32 verifier bytes, and how they
are written on the wire (base64 or hex) is decided in api-contracts. The
registration form is built (`js/register.js`, `js/register-net.js`, `js/register-policy.js`, `js/register-view.js`; `src/test/js/register*.test.mjs`): it enforces a 12-character minimum password and
warns further on common/weak ones (ADR-006) — the sealed-box unseal (ADR-018) is
built: `js/unseal.js` opens the sealed box with the vendored noble files, and `js/signin-crypto.js` builds the box public key and the seal (in `js/signin-seal.js`) with `available` true (`js/signin-crypto.js:4`),
and the libsodium files `libsodium-sumo.mjs` and `libsodium-wrappers.mjs` are vendored and pinned but never served. The server never receives the
password or the KEK over the wire — but see the honest limit below, which is
not the same limit Android gets. Shared spec + test vectors in api-contracts
(R21).

**First-login key bootstrap (ADR-006, once per account, here or on
Android; built here (`js/bootstrap-crypto.js` and `js/bootstrap-net.js`): the page no longer stops at its
"keyless" sentence when login returns `wrapped_dek: null`; `js/bootstrap-net.js` is the call
to `POST /v1/auth/keys`:** when login returns
`wrapped_dek: null`, this page generates a
256-bit DEK, wraps it with the freshly derived KEK, generates an X25519 box
keypair, wraps the box private key with the (unwrapped) DEK — **not** the
KEK — and uploads all of it via `POST /v1/auth/keys`. This is the same
mechanism whether the account predates encryption (Phases 11–18), was just
registered, or was just reset. Not built: the migration of old plaintext rows (rows stored at key_version 0
are not re-encrypted by the sign-in). A web-FE-only user (no Android app)
has no other client that would ever do this.

**On login, the browser first checks the box key (ADR-018, T26):** it
recomputes the box public key from the just-unwrapped private key
(`crypto_scalarmult_base`) and compares it to the `box_pubkey` the login
response carried; a mismatch means the stored key was swapped, and the page
surfaces it as tampering rather than silently accepting it or re-bootstrapping
over it.

**On login, the browser also converts any pending sealed agent-token results
(ADR-018; the route is built in sync-api and the conversion module is built here, see Built now above, and the sign-in page calls it (`js/signin-page.js:74-84`), with the opening function built in `js/unseal.js`):** it lists `GET /v1/sync/pending-sealed`, unseals each with the
(just-unwrapped) box private key, re-encrypts the plaintext under the DEK,
and uploads it via the ordinary sync path with the pending record's id as the
client id, at the account's current `key_version` — a genuinely new record,
so the ordinary (client id, `key_version`) dedupe (N12) makes a second device
racing to convert the same one a no-op, not a duplicate. This is how an
agent's transcription first appears in the dashboard, automatically and with
no review step — which is also the honest limit: this page cannot tell a
sealed record `whisper-server` actually produced from one anyone with
database write access inserted directly into the pending-sealed store; it
converts either kind the same way (T26, ADR-018).

**Honest limit (ADR-006) — this is the one client where "offline guessing
only" is NOT the floor:** a passive reader of the server (a DB/backup
breach, a log line) only gets to guess the password offline at Argon2id
cost, same as Android. But this page's own Argon2id/HKDF/AES-GCM JavaScript
is **served by this same container, on every login** — there is no signed
build pinning it the way the Android APK is signed. A compromised server, or
anyone with write access to this module's own files, can serve a version of
this very page that reads the password (or the derived KEK, or the unwrapped
DEK) out of the DOM and sends it home, at the user's next login — directly,
with no Argon2id cost and no guessing (T27). That is a materially different
guarantee than Android's, and this card does not paper over the difference:
"the server never receives the password or the KEK" is true of the wire
protocol, not of the code this container hands the browser. This app ships
no rate limiting itself. The sign-in limit (5 wrong passwords, then a 15-minute wait) is built on
the server (ADR-036) and that wait is unchanged; this page shows only the one fixed locked sentence,
never a wait or a number (auth hardening is otherwise out of scope, docs/01/05 — see T25).
A raw, unhashed leaked `auth_verifier` is a separate,
worse case than offline guessing: it is a login credential outright.

**Search is client-side (consequence of F24):** because the server stores
ciphertext only, it **cannot search server-side**. The browser decrypts the
user's transcriptions locally, then searches in the browser. No server-side
search index; search terms never leave the browser. Fine for private-scale
data; do NOT build server-side search without breaking encryption.

**Theme (F25):** **Trucking** design language via CSS variables from
`shared/ui-tokens` — white/black/green, light + dark modes, hard edges (≤ 4 px
radius), stripe accents, condensed uppercase display type. One-file swap.

**Responsive (F35):** mobile-first, one menu at every width. The menu button sits in the header at the far left and stays visible (`js/menu-toggle.js`, `mountMenu`); it opens the main links as a drawer over the page from the left, a dim layer behind the panel (a tap on any bar inside the button toggles it, it never closes the drawer it just opened). Escape, a click on a link or a button in the drawer (Sign out included), a tap on the dim and a tap outside the panel close it, and focus returns to the menu button. Opening moves focus to the first row that is shown. The rows are Home, How it works, About and Get the App for everyone, and History, Settings, Devices and Sign out when signed in; the user name stands in the menu head, about 4.5 units under the drawn part of the logo: closer than the height of the capitals that the style guide asks for, by the project owner's choice of the larger logo, and the head keeps its height. The drawer is the one menu at every width, in portrait and landscape alike. A phone logging into the container gets the mobile layout
automatically; it looks like the Android app.

**Screens:**
- **Home (signed out)** — header: the menu button and the BREAKER logo + a thin accent rule under the bar, with no Log In button. The page is the
  Log In card, with a link to the reset form and a line that follows who may sign up; on a server with no account it is
  the setup form alone (see Auth above). **Get the App** is a menu row.
- **Home (signed in)** — the status card, the microphone, the Last transcript card with Copy and the line for the microphone's sentences, which also says whether the take was saved to History.
- **Auth** — the Log In card; the registration form (first account = admin) and the complete-reset
  form are views of their own, linked from it.
- **Sign-in (hand-off)** - the page at `<server>/signin.html#challenge=<43>&app_key=<43>` (placeholders only), opened by the app with a one-time challenge and the app key in the fragment. Elements: a username field, a password field (type password), a submit button that stays disabled until `signin-crypto.js` reports `available` as true, and one status line (role status, aria-live polite) that shows one message at a time: the not-available text, the bad link text, or the result of the run.
- **Dashboard** — transcriptions: list, search (client-side), copy, **delete
  single**, **delete all (own)** with confirmation (F34); reset notice banner
  (above) on the first login in this browser after a reset.
- **Settings** — profile, **password change** (old password + new password;
  if login returned `prev_wrapped_dek`, the sign-in finishes that earlier,
  unfinished re-key (the settings view does not); while a row stays behind, the
  server keeps the previous key and refuses a new change with 409, and the page
  says so. Right before the change request the page lists the agent results that wait on the server. When there are any, it
  signs in once more to read the keys, signs that extra session out, and saves each result as a history row
  (`js/password-change-waiting.js`; its uploads back off like the row upload). A copy that can never be saved is
  counted: a malformed entry, a copy that does not open with the current key, a body of the wrong form or over 524288
  bytes, or an upload refused with 400 or 413. When any is counted, no change request is sent: the page names the number
  and asks, with the buttons `Change the password anyway` and `Leave it`, and the extra session has ended by then.
  Changing anyway runs the change again with that number accepted, a larger number asks again, and the page says how
  many are lost after the change is done. `Leave it` sends no change request. A list that cannot be read, or any other
  failure of this step, stops the change: no change request is sent and the page says why. A page session
  that ends before the change request stops it too. With no waiting copy the only extra request is the list. A copy that arrives between the list and the change request is deleted by the change and is
  not counted. Every change generates and uploads a brand-new DEK and box keypair, together
  with the old DEK wrapped under the new one (`prev_wrapped_dek`), advances
  `key_version`, and then re-encrypts and replaces the account's own
  transcriptions still below it, finishing at the next login if it is
  interrupted — there is no lighter re-wrap path, and no
  special case for a change that happens to follow a reset, ADR-006/ADR-018),
  **logout**, **delete account** (hidden/blocked for the last remaining
  admin, F33; a user deleting their own account is not built), theme toggle (light/dark/system). **Built now:** mounted by
  `#settings` in `js/web-router.js`, implemented in `js/settings.js` and
  `js/settings-view.js`, wired through `js/site-page.js` and the nav link in
  `index.html`. Only the theme choice (System, Light, Dark) is built: it is kept in
  memory only, nothing is stored, and a reload returns to System.
- **Admin panel** — users/roles, transcription service config + test, agent
  tokens, store clear (per-user/all), app updates (check now, busy, result or error), latest GIT tag, reset
  account (shows the one-time code once).

**Build phase:** Phase 12 (APK hosting in Phase 14, roles polish in 17, client-side crypto in 19, admin config in 20, the theme in 22). Needs first: `sync-api` (Phase 11) and `ui-tokens` (on main).

## Invariants
- Who finds the setup follows the server's answer (see Auth above); first account = admin (F22).
- Home shows the login path without scrolling (F35); Get the App is in the menu for everyone.
- Login → dashboard shows only that user's transcriptions (N13).
- Admin panel visible only to admins; role changes take effect immediately.
- AES-GCM layer, guard one: every nonce comes from the CSPRNG (there is no nonce parameter on seal and no
  fallback entropy). Each cipher object remembers its nonces; a nonce already used is never used again
  (draw again, at most 3 draws, then refuse).
- AES-GCM layer, guard two: the running total of plaintext bytes sealed by one cipher object stays strictly
  below 64 GiB (2 to the power 36). A message that would make the total reach or pass it is refused and
  nothing is encrypted.
- Every failure of the layer is one refusal with one fixed message; no partial plaintext comes out.
- APK downloads work over plain HTTP on Local Server; no certificate warnings because no certificate authority is involved. No certificate handling in Breaker; TLS is the admin's choice through any reverse proxy (ADR-034).

## Owns
Debian container website (client-side decrypt, Trucking UI), APK hosting, admin panel. The copies of the
models are kept by server/modules/model-mirror and served by sync-api (ADR-068).

## Public Interface
The website page `index.html`, with its stylesheets `css/site.css` and, after it, `css/controls.css` (buttons, links styled as buttons and text fields take the app look from controls.css), and its entry script `js/site-page.js` (the views at `#home`, `#setup`, `#reset`, `#history`, `#devices`, `#settings`, `#download`, `#how`, `#about` and, for admins, `#admin`, an alias for the settings view that opens only for an admin session). The sign-in page `signin.html`, with its entry script `js/signin-page.js`. The page uses the browser modules `js/signin.js`, `js/signin-crypto.js`, `js/signin-kdf.js` (which `signin-crypto.js` calls for `derive`), `js/signin-net.js`, `js/signin-link.js` and `js/aesgcm.js`, all under `src/main/resources/web`.

## Depends On
- server (registered in modules.toml)
- server_sync_api (registered in modules.toml)
- shared_ui_tokens (registered in modules.toml)
- shared_web_libs (registered in modules.toml)
- shared_info_pages (registered in modules.toml): the How it works source, its pictures and its reader (ADR-065)

## Does Not Own
- API logic (sync-api)
- Design tokens (shared/ui-tokens)
- TLS and certificates: Breaker serves plain HTTP; an admin who wants https puts a reverse proxy in front (ADR-034).

## Test Locations
- Unit (Kotlin/Ktor, ADR-017): `server/modules/web-fe/src/test/kotlin/`, created with the module's first code. Run: `./gradlew :server:modules:web-fe:test` once this module's build file applies the Kotlin plugin (today it applies `base` only, so there is no test task yet).
- Contract: `tests/contract/test_web_fe_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_web_fe_contract.py`
- JavaScript (AES-GCM layer): `server/modules/web-fe/src/test/js/aesgcm.test.mjs`. Run: `python3 -m unittest discover -s tests/unit/web_fe` (the runner assembles the web-libs test tree first; `node --test` alone in the source tree fails to find the vendored libraries; needs node 20.19.0 or newer).
- JavaScript (pending-sealed conversion): `pending-sealed.test.mjs` and `pending-sealed-net.test.mjs` in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- JavaScript (the website page): `login-steps.test.mjs`, `web-session.test.mjs`, `web-router.test.mjs`, `download.test.mjs`, `download-view.test.mjs`, `settings.test.mjs`, `settings-view.test.mjs`, `site-page.test.mjs` and `admin-panel.test.mjs`, with the helpers `site-dom-fixtures.mjs` and `page-sheets.mjs` (not test files; a test that reads the sheets of the page takes them from `page-sheets.mjs`, which follows the imports and has its own test, `page-sheets.test.mjs`), in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- JavaScript (Home, How it works and About): `home-*.test.mjs`, `mic-*.test.mjs`, `how-page.test.mjs`, `how-spaces.test.mjs`, `info-mounts.test.mjs`, `about-page.test.mjs`, `about-layout-web.test.mjs`, `about-licences.test.mjs` and `info-routes.test.mjs` in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- Python (the website held to the app's sources and to the served files): `test_how_page.py`, `test_mic_art_parity.py`, `test_mic_level_parity.py`, `test_mic_texts_parity.py` and `test_screen_scale.py` in `tests/unit/web_fe`. Run: `python3 -m unittest discover -s tests/unit/web_fe`
- JavaScript (admin status banner): `status-net.test.mjs` and `status-banner.test.mjs` in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- JavaScript (sign-in page logic): `signin-link.test.mjs`, `signin.test.mjs`, `signin-kdf.test.mjs`, `signin-crypto.test.mjs`, `signin-flow.test.mjs`, `signin-edge.test.mjs`, `signin-net.test.mjs`, `signin-logout.test.mjs`, `signin-page.test.mjs` and `signin-wire.test.mjs` in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above. The fixtures for them are in `signin-fixtures.mjs`, `signin-page-fixtures.mjs` and `signin-vectors.mjs`, helpers and not test files. With the AES-GCM tests and the three devices test files (`devices-net.test.mjs`, `devices.test.mjs`, `devices-view.test.mjs`) the runner runs the whole set, and the count of passing tests it must report is pinned in `tests/unit/web_fe/test_aesgcm_js.py`, which is the one place the count lives.
- JavaScript (the newer modules): `bootstrap-crypto.test.mjs` and `bootstrap-net.test.mjs` (the first-login key bootstrap); `conversion-encrypt.test.mjs` and `conversion-upload.test.mjs` (the pending-sealed conversion); `register-net.test.mjs`, `register-policy.test.mjs`, `register-view.test.mjs` and `register.test.mjs` (registration); `transcriptions-net.test.mjs`, `transcriptions-view.test.mjs` and `transcriptions.test.mjs` (transcriptions); `unseal.test.mjs` (the sealed-box opener); `signin-box-aad.test.mjs`, `signin-box.test.mjs`, `signin-conversion.test.mjs`, `signin-e2e.test.mjs` and `signin-seal.test.mjs` (the sign-in crypto, seal, conversion and the end-to-end page run); `noble-curves-served.test.mjs` (the served noble-curves copy); `admin-settings-net.test.mjs`, `admin-settings-view.test.mjs`, `admin-settings.test.mjs`, `admin-store-net.test.mjs`, `admin-store-view.test.mjs`, `admin-store.test.mjs`, `admin-tokens-net.test.mjs`, `admin-tokens-view.test.mjs`, `admin-tokens.test.mjs`, `admin-users-net.test.mjs`, `admin-users-view.test.mjs` and `admin-users.test.mjs` (the admin client tests); `admin-store-list.test.mjs`, `admin-store-question.test.mjs`, `admin-tokens-copy.test.mjs`, `admin-tokens-expiry.test.mjs`, `admin-tokens-labels.test.mjs`, `admin-tokens-owner.test.mjs`, `admin-tokens-revoke.test.mjs`, `admin-users-copy.test.mjs`, `copy-part.test.mjs`, `question-place.test.mjs`, `select-field.test.mjs`, `select-look.test.mjs`, `token-expiry.test.mjs` and `user-pick.test.mjs` (the pickers, the labels, the last day, the Copy buttons and the place of the questions), in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- JavaScript (the microphone modules and the control hover): `mic-capture.test.mjs`, `mic-wav.test.mjs`, `mic-flow.test.mjs`, `mic-view.test.mjs`, `mic-save.test.mjs`, `mic-save-page.test.mjs`, `mic-save-line.test.mjs` (with the helper `mic-save-fixtures.mjs`, not a test file) and `controls-hover.test.mjs` in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- JavaScript (the waiting step of the password change): `password-change-waiting.test.mjs`, `password-change-waiting-mount.test.mjs`, `password-change-waiting-question.test.mjs` and `sealed-copy-convert.test.mjs`, with the helpers `password-change-waiting-fixtures.mjs` and `password-change-waiting-form.mjs` (not test files), in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- JavaScript (the re-seal at sign-in): `rekey-at-signin.test.mjs`, `rekey-at-signin-cut.test.mjs`, `rekey-at-signin-page.test.mjs` and `rekey-at-signin-refused.test.mjs`, with the helper `rekey-signin-fixtures.mjs` (not a test file), in the same test folder as `aesgcm.test.mjs`, run by the same command as the line above.
- Runner: `tests/unit/web_fe/test_aesgcm_js.py` runs those tests, fails (never skips) when node is missing or older than 20.19.0, and pins the number of passing tests. Run: `python3 -m unittest discover -s tests/unit/web_fe`
- Pins: `tests/contract/web_fe_aesgcm_pins.py` (collected by `test_web_fe_contract.py`) pins the hashes of the vendored files, the folder contents, the imports of `aesgcm.js` and the NOTICE entry. `tests/contract/web_fe_signin_pins.py` (collected by `test_web_fe_contract.py`) pins the sign-in source files: the imports of `signin.js` and of `signin-link.js`, the forbidden tokens, banned words, short code tags, digit and hex runs, ASCII only, long base64-looking literals, the line cap, the test file names and the sha256 of `aesgcm.js`. `tests/contract/web_fe_signin_kdf_pins.py` (collected by `test_web_fe_contract.py`) pins `signin-kdf.js`: its imports, its exports, its label lines and the join that builds the label text, the forbidden tokens and the line cap. `tests/contract/web_fe_site_pins.py` (collected by `test_web_fe_contract.py`) pins the website page: the exact head lines of `index.html` (the CSP meta, the stylesheets, the module script), no other script, no style element, no inline event or style attribute, no link to another site, every id `js/site-page.js` looks up is in `index.html` once, the forbidden tokens of the website scripts (markup writes, browser storage, `eval`, dynamic import; the modules with no page also never touch the document, the window, the location or fetch), no `url(`, `@import` or own color in `css/site.css`, ASCII, the banned words and the line cap; every rule has a firing control. `tests/contract/web_fe_signin_page_pins.py` (collected by `test_web_fe_contract.py`) pins the sign-in page files with `check_signin_page_sources`: the html rules, the css rules, the forbidden tokens of the page and network files, the crypto facade (`available` is true, its exports and the absence of `not available` throws), and the repo text scan of the new files; every rule has a firing control.
- No lookbehind: `tests/unit/web_fe/test_web_js_no_lookbehind.py` reads every file under the shipped web root (`src/main/resources/web`: the scripts, both pages, the styles) and refuses a regex lookbehind, `(?<=` or `(?<!`. Safari before 16.4 cannot parse one, and a script that does not parse stops the whole module graph of the page, so one lookbehind in one file breaks the website for those browsers. Its controls check that the scan flags both forms and an inline script, leaves a named group and a lookahead alone, and walks the two pages and `js/devices.js`. Run: `python3 -m unittest discover -s tests/unit/web_fe`
- Every run must report more than 0 tests. A mistyped path or pattern runs nothing and still prints OK.

## Test Requirement
Every test added or touched for this module must be proven to fail loudly:
break the protected behavior on purpose, confirm the test fails and says why,
then restore the code. A test that only ever passes proves nothing. This
applies to every tier and invariant listed above, not only the ones that seem
fragile.

## How This Module Is Built
One engineer owns this module and delivers it as one pull request, working on
one module at a time. The owner does not write the module's code. The owner:
- splits the work into sub-modules and has sub-agents write each one, code and
  tests;
- coordinates and orchestrates those sub-agents, checks every piece of their
  work, and sends back anything that is wrong until it is right;
- convenes a small council of sub-agents to advise on design, risks and tests
  before and during the build;
- hands the finished, checked module directly to the reviewer as a single pull
  request.
The owner's own work is orchestration, checking and correction, not writing
code.

This is how the project's own team builds modules. It is recommended for AI
agents, not required: an outside contributor may write the code themselves
(`.github/CONTRIBUTING.md`).

## Known Gotchas
- Search is client-side (ciphertext at rest) — never build server-side search.
- The register view (`js/register-view.js`) puts each box under a visible `<label for>` in a `field`
  block, with the fixed ids `register-username` and `register-password`:
  mount it once per page, or the ids repeat.
- The AES-GCM guards live inside one page load. The limit across page loads (2 to the power 32 random
  nonces per data key, ADR-006) is decided there and is NOT built here.
- Wipe limit (sign-in page): the password bytes, the derived KEK and verifier, the DEK, the box private key, the package and the app key copy are Uint8Arrays that are zero-filled after use and on pagehide (`wipeAll`). This is a limit, not a guarantee: the JavaScript garbage collector and copies made inside libraries cannot be wiped by the page, so a secret may outlive the zero-fill in memory. Nothing is stored in localStorage, sessionStorage, IndexedDB, a cookie or the URL; the one-time code and the sealed package are not secrets and are not wiped.
- Page limits (sign-in page): the typed password is a JavaScript string, so it cannot be zero-filled; the page clears the password field after each run and on pagehide. The session token is a string too, so the run drops it and does not wipe it. The form stays disabled until `signin-crypto.js` reports `available` as true; that flag is `true` (`js/signin-crypto.js:4`), so the form enables once the link is read (the box public key and the seal functions are built). The logout runs once per run, after a session token exists: on success just before the redirect, and on every later failure. Its request is fire and forget: it is not awaited and its answer is never read, so a slow or failed logout never holds up the redirect.
- Never edit the vendored noble-ciphers files under `shared/modules/web-libs/noble-ciphers/`;
  replace them only by a new exact copy of a newer
  release, with the hashes in the pins updated in the same change.
- The animations on How it works repeat without end and the page has no pause button; only the
  system setting for less motion shows the first frame instead (WCAG 2.2.2 asks for a control).
- The app plays the same GIFs (`android_ui`), with the phone's "Remove animations" setting as its
  twin of less motion.
- A license row is a `button`, and every `button` is upper case by `css/controls.css`; `.about-licence-row` undoes it.
  Without that the names of the licenses stand in capitals.
- Two devices racing to convert the same pending sealed record is harmless:
  sync dedupes on the (client id, `key_version`) pair, so the second upload
  is a no-op, not a duplicate (ADR-018).
- Never derive the KEK from anything but the password itself — a decoy, a
  server-chosen fallback, or any path that doesn't run the real Argon2id
  reintroduces exactly the overclaim ADR-006's amendment removed.
- Script integrity: both pages carry an import map with an `integrity` entry for every module
  they load (own `js/*.js` and vendored `js/vendor/**/*.js`), an
  `integrity` attribute on the one entry script tag, and the map's own sha256 in the CSP
  `script-src`. A browser that supports import map integrity checks every resolved URL,
  relative imports included, and refuses a module whose bytes do not match the entry; a
  browser too old for that feature skips the map check silently and enforces only the entry
  tag's `integrity`. `tools/check_web_sri.py` fails the build when a served `.js` is missing
  from the map or its hash does not match the file, and
  `tests/unit/tools/test_check_web_sri.py` proves each of those failures fires. What the
  browser does not cover is covered at install and update by the signed website manifest,
  which lists every served file with its sha256.

## Parked

- Delete all (own) and password change are built: `js/transcriptions-delete.js` (one DELETE per row, then a reload, except after a sign-out or a 4xx refusal of the first delete) and `js/password-change*.js` (mounted on the settings view by `js/password-change-mount.js`). The admin view's transcription service is a configure form (`js/admin-service-view.js`, mounted by `js/admin-panel.js`, over `js/admin-service-net.js`); its server version line (`js/admin-health*.js`) is a read-only line; its server health detail is not built, and neither are the model downloads: `ls src/main/resources/web/*.html` answers `index.html` and `signin.html`, and `js/web-router.js` names no view for them.
- `css/tokens.css` is not in this folder: `signin.html:8` and `index.html:8` link it; the web-fe image copies it from `shared/modules/ui-tokens/src/main/resources/tokens.css`.
- The libsodium pair is vendored and pinned but never served: `server/modules/web-fe/build.gradle.kts:19-21` ("libsodium pair vendored + pinned but NOT copied to serving").
