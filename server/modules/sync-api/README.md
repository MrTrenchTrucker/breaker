# sync-api — README

The server's main API: accounts and logins (users, tokens, roles), and syncing transcriptions. The route that changes a role and the update endpoint are both built. It keeps every user's data separate from everyone else's (N13). It stores each transcription as an opaque string with its key_version and never opens it; before any key exists the stored text is the development-only form (ADR-006).

## What is in the module today

- A health check at `GET /health`. It answers `{"status":"ok"}` and touches nothing else.
- `GET /v1/auth/setup`, without a sign-in: whether the server waits for its first account, and whether registration is open. Two booleans, nothing else.
- The first account needs no code: whoever registers first on an empty server becomes the admin. An `install_code` in the request is accepted and ignored.
- The account store (SQLite): register an account, look up its salt, and check a login verifier. The auth verifier is kept only as a salted hash, and registration refuses key-derivation settings outside the allowed bounds. First account ever registered = admin by default; subsequent accounts are `user`. **Once an account exists, registration is closed unless the `registration_open` admin switch is on**: the register route answers 403 `{"error":"registration_closed","message":"Registration is closed."}`. Default after upgrade on a server with accounts = CLOSED; the admin opens it with `GET/PUT /v1/admin/registration-open`.
- The token store (SQLite): user session tokens, issued at login, and agent tokens, minted for an owner account with a scope (`transcribe` or `admin`) and an optional expiry. The two agent routes are served by whisper-server, where an optional per-token request limit is built: off unless the admin sets it; over the cap that module answers 429 with a Retry-After header, and user sessions are not limited. A session token expires 30 days after its last use, and each use moves that date out, but never past 180 days from its creation (the slide is clamped at the cap; a session past the cap is refused; agent tokens are not capped) (ADR-031). Only a SHA-256 hash of each token is stored, never the token itself. A token never carries more than its owner's role. Revoking works three ways: one agent token, every other session token of an account, or every token of an account. The login, logout, change-password, agent-token create, list and revoke, and token-check routes use it. Session rows revoked or expired for 30 days are deleted by a daily sweep.
- The transcription store (SQLite): one row per account and client id, holding the stored
  text and its key_version as pushed. A push is idempotent on the pair (client_id,
  key_version), and a push body is at most 1 MiB.
- A versioned database schema, migrated to the current version when the server starts.
- Deleting an account (`POST /v1/admin/delete-account`, admin only): the account and what it holds on this server, in the
  speech queue and on the training server are removed. What is on the person's phone stays there.

The account HTTP routes (register, salt, login, logout), the admin routes that create, list and revoke an agent token, that end a session, that
change an account's admin role, that read and flip the wrong-password limit and the registration-open switch (`GET/PUT /v1/admin/registration-open`: read the live switch, flip it with exactly one member `enabled`, literal true or false, admin only, fixed 503 on a store failure), that read the admin-only server health (`GET /v1/admin/health`: the status and the configured git tag, "unknown" when unset; the unauthenticated `GET /health` is a different route), the two internal token-check routes and the three transcription routes
(POST /v1/sync, GET /v1/transcriptions, GET /v1/transcriptions/older, DELETE /v1/transcriptions/{client_id}) are installed. The older-rows read, `GET /v1/transcriptions/older`, takes an `older_than` bound instead of a cursor and returns one fixed page of at most 50 rows, newest first and strictly older than the bound, for the signed-in account only; it is limited to 30 reads a minute per account (that number is not measured). Also built: `GET /v1/status` (any signed-in user, a session or an agent token: which services are up, names and up or down, and one reason word for a speech service that is down; sync-api is listed because it answered, and whisper-server only when `BREAKER_WHISPER_HEALTH_URL` is set, by a probe of its own `/health` cached for about 10 seconds; not rate limited, on purpose: the cache and the shared probe bound it), `POST /v1/admin/reset-account` (an admin, with a session or an
admin-scoped agent token, resets one account in one transaction: the verifier is replaced with random bytes
and the account is marked reset-pending, the keys, tokens, sign-in codes and transcriptions are deleted,
`reset_at` is set, `key_version` is kept, every earlier incremental feed cursor gets 410 (a list cursor is never 410), and one one-time reset code is
returned; the code is 43 characters, valid for 24 hours, stored only as a hash, and a new reset replaces it),
`POST /v1/auth/complete-reset` (the person sets a new password with the code, no session needed; every failed
lookup is one fixed 401, and the answer is the keyless login body), the reset-pending account (login answers
the 401 of a wrong verifier and counts it like any wrong try; `POST /v1/auth/keys` and `POST
/v1/auth/change-password` answer 409), migration 9 (the `reset_pending` column and the `reset_codes` table),
the delete of expired reset codes by the same sweep as the sign-in codes, and `POST /v1/auth/keys` (first key
upload, status 200 with the new key_version), `POST /v1/auth/change-password` (the signed-in person changes
the password and re-keys the account in one transaction; it re-proves the old verifier, moves `key_version` up
by one, sets `rekeyed_at`, ends the other sessions and the account's unredeemed sign-in codes and clears the
wrong-password rows of the name), the previous-key rule (`prev_wrapped_dek` is set to NULL once no stored transcription
that is not deleted sits below the account's `key_version`; it runs in the password change, in a sync push
that replaces a row and in a sync delete), migration 8 (six nullable key columns on the accounts table) and a
login that answers the stored key columns, with `reset_at` and `rekeyed_at` always printed with three
fractional digits and a fixed 503 for a store failure.

Built on the server: the device list, `GET /v1/auth/devices`, and the two sign-out routes for the person's own
devices, `DELETE /v1/auth/devices/{id}` and `POST /v1/auth/devices/sign-out-all` (204 no body; an agent token
refused 403; one fixed 404 body for any id that is not the caller's live session; agent tokens never revoked).
The website device list calls them (`server/modules/web-fe/src/main/resources/web/js/devices-net.js`), and the app's device list signs devices out through the same routes. Built on the server: the
admin end-session route, `DELETE /v1/admin/sessions/{id}` (204 no body; admin only, an admin session or an
admin-scoped agent token; one fixed 404 body for any id that is not a live session of any account; agent
tokens never revoked; the account's hand-off codes left alone). The
wrong-password limit is built (its failure counting, the locked answer, 423 with no header, the fixed message Too many wrong tries. Try again later., the on/off
switch (migration 7, `server_settings`, `ServerSettingsStore`, read live on every attempt, default on, only a
stored integer 0 is off, off = no counting, no refusing, stored attempts kept), the admin route that flips it,
the drop of the name's wrong-password rows at registration, the hook `AccountStore.clearAttempts` and the sweep every five minutes). The lock is kept per name and address key: 5 wrong tries lock that pair for 15 minutes, and 20 wrong tries from any addresses lock the name for 15 minutes. Register and salt are also rate limited per source address (10 and 60 a minute, with a backstop for all addresses together; 429 with Retry-After; one admin switch, `GET` and `PUT /v1/admin/rate-limits`); login is limited per source address before the body is read (20 a minute per address, 240 in total; 429 with Retry-After; separate from the wrong-password lock); complete-reset limits FAILED codes (10 a minute per address and 120 in total; a right code is never counted or refused); the sync push is limited per account (600 a minute, no backstop). A switch that cannot be read counts as on, and an absent row reads on. If the counter check fails, register, login and complete-reset answer the fixed 503 and count nothing, while salt, sync push and older go on and count nothing.
The sign-in hand-off (migration 4, the code store, the sweep, the revoke rule and the start and exchange
routes) is built; the app wiring is built; the website page is built, and its derivation, box key and
sealing steps are implemented. The change number and the delete flag are built
in the store (migration 5); the DELETE route is built; the read side of the feed (the since parameter, the
page object, the 400 and the 410) is built; the pulled number and the purge of delete records are built. The
pending-sealed table is built (migration 10); the reset, the password change and the first key store after a reset clear the account's rows in it. `POST /internal/v1/pending-sealed` (service key, internal listener only) writes it, at most 100 rows per account and 786,368 decoded bytes per row; whisper-server's forward loop calls it with the sealed copies in its outbox, and `POST /v1/sync` deletes the account's pending row with that client id in the same transaction as the push that lands (not on a refused push), so the 100-row cap cannot strand a user whose rows get converted.

Built, unit-tested, not run on a real server (ADR-068 and its Amendment): two read-only routes that hand the server's own model copies to phones, `GET /v1/models/manifest.json` and `GET /v1/models/files/{sha256}`. They need no token (a fresh phone downloads its model before anyone signs in) and are rate limited per address: 30 manifest reads and 6 archive requests a minute per address, 600 and 60 from all addresses together, then 429 with Retry-After. A missing manifest answers 404, which tells the phone to take GitHub. The files come from the `breaker_models` volume, which server/modules/model-mirror fills and sync-api only reads. The card has the full answers.

## Run it

Set `BREAKER_SYNC_API_HOST` (default `127.0.0.1`), `BREAKER_SYNC_API_PORT` (default `8080`) and `BREAKER_SYNC_API_DB` (required: the path of the SQLite file), then start `main`. The entry point `main` is not covered by unit tests, because it needs a real socket; everything it calls is.

The internal listener is a second listener, set by BREAKER_SYNC_API_INTERNAL_HOST (default 127.0.0.1) and BREAKER_SYNC_API_INTERNAL_PORT (default 8081). It carries only the service-key routes: `POST /internal/v1/token/use`, `POST /internal/v1/token/peek`, `POST /internal/v1/pending-sealed` and `GET /internal/v1/transcription-service`. None of them is on the public listener. whisper-server and training call the token routes; only whisper-server calls the other two. Its service key is made on the first start in the file named by BREAKER_SYNC_API_SERVICE_KEY_FILE (default: service-key next to the database file); delete that file and start again to rotate the key. Transport: Breaker serves plain HTTP on both listeners; TLS is the admin's choice through a reverse proxy in front of it (ADR-034). A refused start names the variable or the path and never prints a key or a value. The card of this module has the full rules.

`BREAKER_TRUSTED_PROXIES` (optional) lists the reverse proxies whose `X-Forwarded-For` header the rate limits may believe: comma separated IP literals or CIDR blocks (no host names), at most 20, default empty (trust none: the key is the socket peer). Behind a proxy that is not listed, every client looks like the proxy. A bad value stops the start.

Full module card, including how to run its tests: `AGENTS.md` in this folder.
