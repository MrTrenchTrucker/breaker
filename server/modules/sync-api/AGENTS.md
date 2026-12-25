# AGENTS.md — server/modules/sync-api/

## Purpose

Auth (users, roles, agent tokens), sync, updates, retention, store clear, log policy. The server API surface for Breaker: auth (users, tokens, **roles**) and
transcription sync. The route that changes a role and the update endpoint are both built.
Multi-user isolation is enforced here (N13).
A route or job marked Planned, not built below is not installed on main yet.

**Endpoints (see shared/api-contracts):**
- `POST /v1/auth/register` — `{username, salt, kdf_params, kdf_version,
  auth_verifier, install_code?}` (ADR-006 — never a password, never a DEK; registration
  creates no DEK and no box keypair). `install_code` is optional, accepted
  and ignored: an app that sends it can register, and no answer depends on it. The values taken are a text, a whole
  number, true, false, null or an object; an array or a fraction is malformed JSON to the reader of this route and
  answers 400. **First account ever registered =
  admin by default** (F22). Subsequent = `user`. Rejects `kdf_params` below
  the 64 MiB / 3 iterations / parallelism 1 floor (ADR-006) — a weaker
  request is refused, not silently stored. It refuses `kdf_params` outside
  the same bounds in both directions (memory 64 to 256 MiB, iterations 3 to
  10, parallelism 1 to 4), a `kdf_version` other than 1, and an
  `auth_verifier` that is not exactly 32 bytes, before it hashes it (the wire
  encoding, base64 or hex, is decided in api-contracts). **Once an account
  exists, registration is closed unless the `registration_open` admin switch
  is on**: the register route answers 403
  `{"error":"registration_closed","message":"Registration is closed."}`
  (the 403 comes before the username-taken 409, and no PBKDF2 hash runs on a
  closed server). Default after upgrade on a server that has accounts =
  CLOSED; the admin opens it with `PUT /v1/admin/registration-open`. The
  closed check runs in the same insert transaction as the account insert, so
  it cannot race with the first-admin rule; `AccountStore.register` itself is
  unchanged (store-level tests that register more than one account keep
  passing) and the rule lives in the route path through
  `AccountStore.registerIfOpen`.
- The first account needs no code: while no account exists the first registration is taken and becomes the admin, so
  whoever opens the address first is the admin. Two registrations at the same moment give one admin and one 403,
  because the count and the insert are one transaction. The limits of the route hold on an empty server too. A file
  named `install-code` beside the database and the setting `BREAKER_SYNC_API_INSTALL_CODE_FILE` are not read, not
  deleted and not refused.
- `GET /v1/auth/setup` (ADR-064), no sign-in: exactly `{"needs_first_account":<bool>,"registration_open":<bool>}`, both
  read in one transaction (`AccountStore.setupState`). It never tells how many accounts there are or who has one. Limited
  under its own name `setup` (60 per address, 1200 together); a limit that cannot be checked and a store that fails
  answer the fixed 503. The website follows the answer; the register route decides.
- `GET/PUT /v1/admin/registration-open` - **admin-only**: read and flip the
  `registration_open` switch (server_settings key, integer 0/1). GET answers
  `{"enabled":true}` or `{"enabled":false}`; PUT accepts exactly one member,
  `enabled`, the literal `true` or `false`, anything else answers 400
  `bad_request` "enabled must be true or false"; both answer 200 with the
  read-back stored state. Mirror of `admin/AdminWrongPwLimitRoute.kt`:
  bearer 401 -> admin 403 -> body cap 413 -> body shape 400 -> fixed 503 on a
  store failure -> read-back state. Admin scope only: 401 no session, 403
  non-admin and agent tokens.
- `POST /v1/auth/salt` — `{username} -> {salt, kdf_params, kdf_version}`.
  **No decoy**: an unknown username gets an honest "no such account" (ADR-006
  — account discovery sits inside the VPN perimeter, docs/01/05).
- `POST /v1/auth/login` — `{username, auth_verifier, device_name (optional)} -> {token, role,
  wrapped_dek, wrapped_box_privkey, box_pubkey, key_version, prev_wrapped_dek,
  reset_at, rekeyed_at}` (the three key fields (one of them, `box_pubkey`,
  plain rather than wrapped) are `null` together for a keyless account;
  `key_version` is the account's current DEK generation, `0` before its first
  bootstrap and never lowered, a reset included; `prev_wrapped_dek` is the
  previous DEK wrapped with the current one, present only while a re-key is
  unfinished, else `null`; `reset_at` is the timestamp of the account's most
  recent completed reset, or `null` if it has never been reset, and
  `rekeyed_at` is the timestamp of its most recent re-key, or `null`. Each is
  written as UTC with exactly three fractional digits, so a whole second prints `.000`
  (`2026-11-04T08:47:41.000Z`). The
  client shows "this account was reset on \<date\>" when `reset_at` is new to
  that device and "keys last changed on \<date\>" when `rekeyed_at` is new,
  each on its own, ADR-006/ADR-018). Token required on all APIs. The optional `device_name` is checked as sent: a string of at most 64 code points with no ISO control and no unpaired surrogate, or null for no name. Surrounding whitespace is removed after that check, and a name that is blank after that is refused as the bad-request 400 before any check of the credentials. The session the login makes stores the trimmed name. Every caller of `TokenStore.issueSession` must check the raw name with `isValidDeviceName` first and store the trimmed name, because the store writes the name as given. The raw `auth_verifier` this
  endpoint receives is a login credential in its own right — never logged
  (F32) — not merely guessing-bait; see the honest limit below.
  Sign-in is rate limited per source address before the body is read (20 a minute per address,
  240 from all addresses together; 429 with Retry-After; see the login item under the rate limits below).
  A store failure in the credential
  check (`AccountStore.verify`), in the key read (`AccountStore.keysFor`) or in the session issue
  (`TokenStore.issueSession`) answers 503 `unavailable` "The service is unavailable, try again
  later" (the same fixed body as the other routes), never a 500, and no token row is made.
  An account that waits for a reset to be completed (`reset_pending` = 1, set by the admin reset)
  cannot log in. `AccountStore.verify` takes the same path as for an active account with a wrong
  verifier: with the limit on, one full hash against the decoy, the try counted, and the lock after
  five wrong tries for the pair or 20 for the name (423 with the fixed sentence and no Retry-After header); with the limit off, one hash against the decoy and no
  count and no lock. The login route answers the same 401 body as a wrong verifier, and no session,
  agent token or hand-off code is made for the account. The lock check still runs before the row
  read. The decoy is a fixed value that no verifier is derived from, and the stored random verifier
  is never compared, so a login with the old verifier never succeeds. `POST /v1/auth/salt` answers a
  pending account as it answers any account. A wrong try that lands after a reset has cleared the
  rows is an ordinary count: `recordWrong` reads no account state, on purpose, because a no-op for a
  pending account would tell it apart from an active one again. Complete-reset clears those rows, and
  a lock never blocks complete-reset.
  A pending account never gets a session, an agent token or a hand-off code: `TokenStore.issueSession` and `TokenStore.issueAgent` read `reset_pending` in the same transaction as the insert and make no row, and a login that meets it in that gap answers the same 401 and counts nothing.
- The three routes that need no login (`register`, `salt` and `login`) read a request body of at most 4096 bytes: a longer body is refused with `413` and `payload_too_large` before it is parsed, whether its length is declared or not, and nothing is stored. The keys route (below) reads at most 4096 bytes too, with the same refusal.
- Internal token-check routes (mounted on the internal listener only; written and tested; the pending-sealed intake route is its own bullet below): `POST /internal/v1/token/use` and `POST /internal/v1/token/peek`, called by whisper-server and training. Both take no body; the headers are `X-Service-Key` (checked first, in constant time; the key cannot be blank) and `X-Presented-Token`. A wrong or missing key is a 403 `bad_service_key`; with a good key every not-live cause (missing, malformed, oversized, unknown, revoked, expired) is the same 401 `not_live`, and a live token is a 200 with `account_id`, `kind` and `role`, plus `box_pubkey` when the server main wires the account key lookup (it does): the owner's 32-byte box public key as standard padded base64 text, or null for an account with no key yet; a failed lookup leaves the member out and the token check is still answered, and a cancelled one is passed on. `use` is `TokenStore.resolve` (a live session token's expiry moves to now + 30 days); `peek` is the read-only `TokenStore.peek` (the same live rule, nothing written). They are mounted on the internal listener and on no other listener (see the section Internal listener and service key).
- `POST /v1/auth/logout` - BUILT. No body: the bearer token presented is the whole request. It revokes only that session token and answers 204 with no body. A missing or malformed `Authorization` header, and an unknown, expired, revoked or agent token, answer the fixed 401 `Invalid or missing token`. A store failure answers the fixed 503. It never revokes the account's other sessions or its agent tokens.
- `POST /v1/auth/keys` - BUILT. `{wrapped_dek, wrapped_box_privkey, box_pubkey}`,
  accepted only while the account has no keys yet; accepting it sets the
  account's `key_version` to its previous value + 1 (`0` → `1` on a first
  bootstrap, previous + 1 after a reset) (first-login bootstrap,
  ADR-006/ADR-018; covers both a pre-Phase-19 account's first post-Phase-19
  login and a freshly reset one). **Requires a user session token from
  `/v1/auth/login` or `/v1/auth/complete-reset` — an agent token is refused**,
  because an admin can mint an agent token for any owner account, and this
  endpoint is exactly where a key-bearing write would matter most; the same
  restriction applies to `change-password`, `POST /v1/sync`, and
  `GET /v1/sync/pending-sealed`. **`complete-reset` itself is the one
  exception, not a fifth member of that list:** it needs no user session
  token at all, because the reset that preceded it revoked every one — it is
  authenticated by the one-time reset code instead (see below), and it
  refuses an agent token exactly as the others do, for the same reason. The
  same first post-Phase-19 login also triggers the client to migrate any
  pre-existing plaintext transcription rows the account holds (ADR-006) —
  that migration lands through the ordinary `POST /v1/sync` path below (as a
  `key_version` replace), not a special endpoint.
  The rules of this route, in order (`auth/AuthKeysRoute.kt`). (1) The token is resolved first: a
  missing, malformed, unknown, revoked or expired token is 401, and a failed token check is 503. (2) A token that is not a user session token (an
  agent token) is 403, the same body as `POST /v1/sync`, decided right after the token resolves
  and before the body is read. (3) The body is read with a cap of 4096 bytes: a longer body is 413
  before it is parsed. (4) The body is one JSON object with exactly the three members, each a
  string of standard base64 (RFC 4648, padded, no whitespace, no line wrap) that decodes to exactly
  60 bytes (`wrapped_dek`), 60 bytes (`wrapped_box_privkey`) and 32 bytes (`box_pubkey`); the 60
  bytes are the 12-byte nonce, the 32 encrypted key bytes and the 16-byte tag (AES-256-GCM). A
  malformed body, a missing, extra or non-string member, bad base64 or a wrong decoded length is
  400 and nothing is written. The module checks only the lengths and never opens the values. (5)
  In one transaction the call is accepted only while the account has no keys (a keyed account is
  409). Before that, in the same transaction, the `reset_pending` mark is read: a pending account is
  409 `conflict` "The account is waiting for a reset to be completed" and nothing is written; this
  refusal comes before the has-keys refusal, because a reset account is keyless too. The body is read
  first, so a bad body on a pending account is 400. It stores the decoded bytes
  and re-encodes them on the way out, so a value whose last character carries spare bits is accepted and login writes
  it back as the canonical padded base64 of the stored bytes. It sets `key_version` to its
  previous value + 1. A failure inside the transaction leaves every column and `key_version` as
  they were, and the answer is 503. If the account is gone by then, the answer is the 401 above. Answers: 200
  `{"key_version": N}` (N is the new counter; the success body is a choice of the contract, the
  same shape `change-password` uses), 400 `bad_request` "Invalid request body", 401
  `unauthorized` "Invalid or missing user session token", 403 `forbidden` "User session token
  required; an agent token is refused", 409 `conflict` "The account already has keys" (for an
  account that waits for a reset to be completed, 409 `conflict` "The account is waiting for a reset
  to be completed", first), 413
  `payload_too_large` "Request body exceeds maximum allowed size", 503 `unavailable` "The service
  is unavailable, try again later". No part of the request is echoed.
- `POST /v1/auth/complete-reset` - BUILT. `{username, reset_code, salt, kdf_params,
  kdf_version, auth_verifier}`, authenticated by the admin-issued one-time
  reset code (32 random bytes, 256 bits, 43 URL-safe characters, single use, 24-hour expiry)
  instead of a password or a session token - the reset already revoked every token this
  account had, so there is none to present, and this endpoint refuses an
  agent token the same as the key-bearing endpoints above. Rejects
  `kdf_params` outside the bounds above and a `kdf_version` other than 1, same
  as registration. Leaves the account
  keyless again, so `POST /v1/auth/keys` follows it exactly as it would a
  brand-new account. The rules of this route, in order (`auth/AuthCompleteResetRoute.kt`,
  `auth/CompleteResetBody.kt`, `reset/ResetStore.kt`). (1) The `Authorization` header is read only
  to refuse an agent token: a non-empty bearer text is looked up with `TokenStore.peek` (which
  writes nothing and moves no expiry); a token of kind agent is 403 (the same body as `POST
  /v1/sync`) before the body is read, a failed check is 503, and any other header, a session token
  included, is ignored. (2) A body over 4096 bytes is 413. (3) The body is read by a strict reader:
  exactly the six members, each once, and `device_name` when it is given (checked as sent, then trimmed, as at login), `kdf_params` with exactly its three whole-number members,
  every text member a JSON string, nothing after the object; any shape fault is 400. Only the shape
  and the types are checked here. (4) A user name that is not valid, an unknown name, an account that
  is not waiting for a reset, no live code (a code is dead AT its expiry instant), a malformed code
  and a code whose SHA-256 does not match are all the one fixed 401 `unauthorized` "Invalid
  username or reset code", with the same status and the same bytes. The lookup and the compare are
  one function in `reset/ResetStore.kt`, and `MessageDigest.isEqual` runs on every path (filler
  values stand in for a malformed code and for a missing row), so none of these cases is faster than
  another. (5) Only after a right name and code: the salt must be 24 characters of standard padded
  base64 that decode to 16 bytes, the KDF values inside the bounds, `kdf_version` 1, and the
  verifier 44 characters of standard padded base64 that decode to 32 bytes; a fault is 400 and
  nothing is written. (6) The new verifier is hashed before the transaction opens. (7) One
  transaction: the lookup and compare again, the code row deleted by its account and hash (a count
  other than 1 is the same 401, so of two completions with one code only one succeeds), the new
  salt, KDF fields and verifier written with `reset_pending` set to 0 (only for an account that is
  pending), the wrong-password row cleared, and a session made with the call the sign-in exchange
  uses. A failure inside rolls the spend of the code back and answers 503. The answer is 200 with
  the login body (keyless, `key_version` unchanged, `reset_at` set). There is no per-name attempt counter,
  because the code is 256 random bits: a wrong code leaves the wrong-password row alone (the failed-code
  limit per source address is the item on the rate limit of complete-reset below), and a
  locked name does not block a right code (the lock is cleared on success). Known limit: whoever
  presents the code first chooses the password (ADR-018). The reset code and the request body are
  never logged.
  No cap per name is set here: the reset code is 256 random bits and works only once, so a cap per
  name would protect nothing against guessing and would only let anyone who knows a username lock the
  owner out during the 24 hour window in which the code is valid. Failed codes are limited per source
  address and in total instead (the rate limit on complete-reset below).
  A 400 for the salt, the KDF values or the verifier comes only after a correct code, so only the
  holder of a valid code sees it and it reveals nothing new; one fixed answer there would cost that
  person a useful error.
- `POST /v1/auth/change-password` - BUILT. Bearer token identifies the account;
  body `{old_auth_verifier, new_salt, new_kdf_params, new_kdf_version,
  new_wrapped_dek, new_wrapped_box_privkey, new_box_pubkey, new_auth_verifier,
  new_key_version, prev_wrapped_dek}` — refused (409) while the account still
  holds a `prev_wrapped_dek` from an earlier, unfinished re-key (a second
  change would overwrite the only copy of the older DEK); this module keeps
  `prev_wrapped_dek` until none of the account's stored records that is not
  deleted sits below the current `key_version`, then sets it to
  NULL (ADR-006; the rule is described below)
  — `old_auth_verifier` re-proves the current password before any key
  material is replaced, so a live token alone is never sufficient (ADR-006).
  Rejects `new_kdf_params` outside the bounds above and a `new_kdf_version`
  other than 1, same as registration. Revokes
  every other outstanding **user session token**; agent tokens are not
  password-derived and are unaffected — they are revoked only through
  `DELETE /v1/admin/agent-tokens/{id}`. **This endpoint always re-keys — there
  is no lighter "just re-wrap the DEK" call and no special case for a change
  that happens to follow a reset:** every call replaces the wrapped DEK, the
  wrapped box private key and the box public key, advances the account's
  `key_version` by one, and records `rekeyed_at` (the time of the change, in epoch milliseconds
  from the injected clock); this module does not need
  to tell "an ordinary change" and "the change after a reset" apart, it just
  accepts the new wrapped/plain values for the fields it owns. It also deletes, in the same
  transaction, every pending-sealed row of the account. The server cannot open or keep one, so the client converts every
  waiting copy before it sends the request; a copy that is not converted is gone with the change.
  The rules of this route, in order (`auth/AuthChangePasswordRoute.kt`,
  `auth/ChangePasswordBody.kt`, `passwordchange/PasswordChangeStore.kt`). (1) The token is resolved
  first: a missing, malformed, unknown, revoked or expired token is 401, and a failed token check is
  503. (2) An agent token is 403 (the same body as `POST /v1/sync`) before the body is read. (3) A body
  over 4096 bytes is 413. (4) The body is read by a strict reader (`parseChangePasswordBody`): one JSON
  object with exactly the ten members, each once; a malformed body, a missing, extra, duplicate or
  wrongly typed member, a bad base64 text, a wrong decoded length (old verifier 32, new salt 16, new
  verifier 32, new wrapped DEK 60, new wrapped box private key 60, new box public key 32 and
  `prev_wrapped_dek` 60 bytes, required), `new_kdf_params` outside the bounds, a `new_kdf_version`
  other than 1 or a `new_key_version` below 1 is 400 before any write, and nothing is counted. (5) The
  old verifier is re-proved through the same path as login (`AccountStore.verify` on the account's
  folded name): a wrong one counts as a wrong try and is 401
  `unauthorized` "Invalid old verifier"; one that is not base64 or not 32 bytes is the 400 above and
  does not count; a locked name gets the locked 423 with the fixed sentence and no Retry-After header (the same
  answer as login). A right old verifier clears the name's wrong-password row and this address's pair row inside `verify`, as in login
  (when the limit is on), and the change transaction clears it again. A signed-in session keeps
  working (sync, sign-out) while the name is locked; changing the password needs the name unlocked.
  (6) The new verifier is hashed, with the hashing of registration, before the transaction opens. (7)
  Then one transaction makes all the effects or none. It first reads that the presented token is
  still a live session and that the account exists (otherwise the same 401 as below). It is then 409
  `conflict`, in this order when more than one applies, when the account has no keys ("The account
  has no keys"), when `new_key_version` is not the current one + 1 ("key_version is not the
  account's current key_version plus one"), or while `prev_wrapped_dek` is held ("A previous re-key
  is unfinished"). It is 409 first, before all of these, when the account waits for a reset to be
  completed ("The account is waiting for a reset to be completed"): the mark is read once more
  inside this transaction, and also right after the session check and before the body is read
  (`AccountStore.resetPendingOf`), so a bad or oversized body on a pending account is 409 and no
  wrong try is counted. A session token that is revoked
  or expired before the transaction commits (for example by an admin reset running at the same
  time) gets the same 401, `unauthorized` "Invalid or missing user session token". Success writes
  every changed column in one statement as sent (the salt, the KDF values and version, the
  verifier hash, the three keys, `prev_wrapped_dek`, `key_version`, `rekeyed_at`; the server never
  moves the old wrapped DEK itself), runs the previous-key rule, revokes every
  other user session token and ends the account's unredeemed sign-in codes (the presented session
  and the agent tokens are kept), clears the wrong-password rows of the name and answers
  200 `{"key_version": N}`. A failure of the store anywhere in steps (1) and (5) to (7) is 503
  `unavailable` and the transaction leaves every column, token and the wrong-password rows as they were.
  The previous-key rule (`accounts/PrevKeyRule.kt`, one statement with one bind, the one place it is
  written): `prev_wrapped_dek` is set to NULL when no stored transcription of the account that is not
  deleted has a `key_version` below the account's `key_version`. It runs inside the transaction of
  each write that can change the answer, right after that write: the change-password write (an
  account with no old rows is cleared at once), the `POST /v1/sync` push that replaces a row at a
  higher `key_version`, and an applied `DELETE /v1/transcriptions/{client_id}`. A delete record
  carries no body and never holds the column.
- `POST /v1/sync`: push one transcription. BUILT. Idempotent on the **pair** (`client_id`,
  `key_version`), not on `client_id` alone. The body is one JSON object with the
  keys `client_id` (a lowercase canonical UUID), `key_version` (a whole number from 0 up to
  the largest signed 32-bit integer) and `encrypted` (non-empty standard base64 with correct
  padding and no whitespace), plus one optional key `resave`, which must be the literal true or false
  and counts as false when absent. The server stores `encrypted` as an opaque string and never
  decodes it. The body is at most 1 MiB (1,048,576 bytes): one byte more is refused with 413
  `payload_too_large` before it is parsed. Any other shape or field is refused with 400
  `bad_request` and a fixed message that never echoes the input. For a valid body: the same
  pair is a no-op (204) and never overwrites the stored text; the same `client_id` at a
  **higher** `key_version` replaces its one row in place (204); a `key_version` above the
  account's current one is refused with 409 `conflict` and the message "key_version is above
  the account's current key_version"; the same `client_id` at a **lower** `key_version`, or
  a brand-new `client_id` below the account's current `key_version`, is refused with 409
  `conflict` and the message "A lower key_version is refused for this client_id". The route
  needs a user session token: no token, a malformed one or an unknown one is 401, and an
  agent token is 403. A storage failure or a failed session check is 503 `unavailable`.
  An account is at `key_version` 0 until its first key upload sets it to 1; a push is checked
  against the stored `key_version`, so a keyless account accepts only key_version 0 and an
  account at key_version 1 accepts 1 (a push below the account's key_version is refused as above).
- `GET /v1/transcriptions`: the caller's feed of transcriptions, one page per answer. BUILT.
  The answer is `{"items":[...],"next":"<account>-<change>","more":true or false}`. Records come
  in change order (the account's change number, oldest change first). A live record is
  `{"client_id","change","deleted":false,"key_version","encrypted","stored_at"}`; a delete record is
  `{"client_id","change","deleted":true,"stored_at"}` with no key version and no body. `stored_at`
  is the UTC time of the row's last write (for a delete record, of the delete), written as
  `YYYY-MM-DDTHH:MM:SS.mmmZ` (three millisecond digits, the form of `created_at`). Without `since`
  the answer holds live rows only. With `since=<account>-<change>` it holds every row (live and
  deleted) whose change number is above
  `<change>`. A page holds at most 100 records and a running size of 4 MiB (a record counts
  its body length plus 200; a record that alone passes the size is still returned alone). `next`
  is the change of the last record when `more` is true, and the account's head otherwise; the
  client repeats with `since=next` while `more` is true. A malformed `since`, or one whose
  account part is not the caller's account (written in decimal with no leading zero), is 400
  `bad_request`, answered before the store is asked; a `since` below the purged floor is 410
  `gone`. BUILT (server, ADR-035 section 1D): a list longer than one page returns a LIST
  cursor `<account>-<position>-<head>` as `next` while `more` is true; a list cursor is never 410, one
  whose position is 0 or not below its head is 400, a list reads only live rows up to the first-page head (a
  snapshot), and the final page returns the incremental cursor at the first-page head. A pull with a since sets the session's number to the smaller of the since and the head; every
  successful pull then deletes the delete records at or below the lowest number of the account's live user
  sessions, and nothing when a live session has no number. There is no limit parameter. It needs a user
  session token, with the same 401 and 403
  answers as the push, and a storage failure, a stored time that cannot be formatted, or a
  failed session check is 503 `unavailable`. The intended callers are the web FE and the app;
  the migration of plaintext rows (key_version 0, ADR-006) is the phone's own-record
  migration (android/modules/sync, RecordMigration): it lists the account's rows through
  the same feed and re-seals each row below its key version, version 0 included; the
  server has no migration of its own.
- `GET /v1/transcriptions/older`: the caller's OLDER live rows, read only. BUILT. The bound `older_than` is required: `<ms>` gives the rows stored before that millisecond, and `<ms>-<change>` gives the rows whose (stored_at_ms, change_no) is below that pair, so a row stored in the same millisecond with a lower change number is included. The value must match `^[0-9]{1,15}(-[0-9]{1,19})?$`; a missing, empty or malformed value, or a change part that does not fit a Long, is 400 `bad_request` with the fixed message "older_than must be a stored time in milliseconds, or that time and a change number joined by a dash" (the cursor text of the feed is not reused). Rows are the session account's own live rows (`deleted = 0`), newest first by (stored_at_ms, change_no). A page holds at most 50 rows and at most 4 MiB, with the cost rule of the feed (a row counts its encrypted length plus 200; a record that alone passes the size is still returned alone). `more` is true when a row was left; `next` is the `<ms>-<change>` of the last row returned, or the request's own bound rendered back on an empty page. Each record has the live record shape of `GET /v1/transcriptions`. A bound in the future gives all live rows; a bound at or below every row gives an empty page. The 50 rows and the 4 MiB are chosen from the cost of one page; they are NOT measured. It needs a user session token, with the same 401 and 403 answers as the feed; a storage failure, a stored time that cannot be formatted, or a failed session check is 503 `unavailable`. The read writes nothing: no pull number is set and no delete record is purged. There is no limit parameter; the rate limit is on its own bullet below. Known limit: the server takes a stored time and nothing else, so a row written offline and pushed much later can have a stored time newer than the bound the client sends and be skipped, and a row saved again takes a new stored time. The read scans the account's live rows, at most 90 days of them because the server retention removes older ones, and the cost of that scan is NOT measured. Rows past the 90 day retention are already gone, so they are never returned.
- `GET /v1/sync/pending-sealed` — the authenticated owner's still-sealed
  agent-token job results (ADR-018): `[{id, sealed_box, created_at}]`. The
  owner's client unseals each and re-uploads it via `POST /v1/sync` with
  `client_id` = that record's `id` at the account's **current**
  `key_version` (a new record, not a replace); this module deletes the
  pending record once a synced transcription with that client id lands.
  **Honest limit (T26):** this endpoint returns whatever this module's
  pending-sealed store holds; it has no way to tell a sealed box
  whisper-server actually produced from one a database writer inserted
  directly — both are equally well-formed `crypto_box_seal` output, and the
  owner's client converts either kind the same way.
  Built (the read side): migration 10 (`db/SchemaV10.kt`) adds the table `pending_sealed` (`id` text key,
  `account_id` with ON DELETE CASCADE, `sealed_box` as the base64 text this route returns, `created_at`) and
  an index on `account_id`; the route answers a user session only (no token or a dead one 401, any agent
  token, an admin scoped one too, 403) with the rows of the token's own account, never one named in the
  request, ordered by `created_at` then `id`, as `[]` when there are none, and the fixed 503 on a failure.
  No paging and no `LIMIT`, on purpose: a `LIMIT` of N would hide every row after the Nth until the earlier ones
  are converted. The table is bounded per account by the insert cap below instead, so the answer holds at most
  `PENDING_PER_ACCOUNT_MAX` (100) rows of at most `MAX_SEALED_BYTES` (786,368) decoded bytes each, which is about
  100 MiB of base64 text at the extreme. **Delete-on-sync is BUILT:** `POST /v1/sync` deletes the account's pending
  row whose id is that `client_id` (`DELETE FROM pending_sealed WHERE id = ? AND account_id = ?`) in the SAME
  transaction as the push, when the push is stored, replaces a record, or is the no-op of a record already held
  (a deleted record too), and never when the push is refused. A failing delete rolls the push back to the fixed
  503 and the retry is harmless. `DELETE /v1/transcriptions/{client_id}` does not touch pending rows. So the
  100-row cap cannot strand a user whose rows get converted; a row the owner never converts stays until a reset,
  a password change or the first key store clears it, and the cap then makes the intake answer 409 for that account.
- `GET /internal/v1/transcription-service` (service-key route, internal listener only; BUILT,
  `servicecheck/TranscriptionServiceReadRoute.kt`): whisper-server reads the saved transcription service here. A wrong
  `X-Service-Key` is 403 `bad_service_key` before the store is read. The answer is 200 `{"saved":false}` when no row
  counts, else 200 with `"saved":true`, `base_url`, `enabled` and `api_key` (null when none is set); a store failure is
  the fixed 503 `unavailable`, and a cancellation is passed on. It is the one answer that carries the key, so it is never
  mounted on the public listener. training holds the same service key and could read this route too (T20).
- `POST /internal/v1/pending-sealed` (service-key route, internal listener only; BUILT, `servicecheck/PendingSealedIntakeRoute.kt`
  and `PendingSealedStore.insert`): the write path of the table. whisper-server's forward loop calls it with the
  sealed copies in its outbox. The body is exactly `{"account_id", "job_id",
  "sealed_b64"}`: `account_id` a positive whole number, `job_id` a lowercase canonical UUID (it becomes the row
  id and later the owner's `client_id`), `sealed_b64` the canonical padded base64 of at least 49 bytes. The text
  is decoded and encoded again and must come back the same, because the owner's client refuses any other form and
  such a row would hold one of the account's slots for good. Answers, in this order: a wrong or missing
  `X-Service-Key` is 403 `bad_service_key` with nothing read or stored; a body over `SYNC_BODY_CAP_BYTES` (1 MiB,
  by declared length or by the bytes read) is 413 `payload_too_large`; any other bad body is 400 `bad_request`
  (`{"error":"bad_request"}`); decoded sealed bytes over `MAX_SEALED_BYTES` are 413 with the same body, nothing
  stored, and one log line with the account id and the size only; then in ONE transaction a missing account is 404
  `no_such_account`, a job id that is already a row under any account is 200 `{"stored":false}` (nothing changes
  and nothing says whose row it is), an account that already holds `PENDING_PER_ACCOUNT_MAX` (100) rows is 409
  `pending_full`, and otherwise the row is stored and the answer is 201 `{"stored":true}`. `created_at` is the
  server clock through `formatInstantMs`. A store failure other than cancellation is the fixed 503 `unavailable`;
  cancellation is passed on. `MAX_SEALED_BYTES` is chosen so the owner's re-upload fits `POST /v1/sync`: the owner
  unseals S sealed bytes to S - 48, encrypts them into a record of S - 20 bytes (12 nonce + 16 tag), the base64
  of that is 4 times ceil((S - 20) / 3) characters, and the JSON body around it is at most 107 characters (measured
  with a push through the sync route). At S = 786,368 the longest body is 1,048,571, under the 1,048,576 cap, and the
  route answers it with 204; the first S whose body is over the cap is 786,372, so the limit keeps a small margin on
  purpose. The wire framing of the record is decided, not built, so this arithmetic follows ADR-006 and is NOT
  measured against a real client.
- `GET /v1/updates/latest.json` — the update manifest FILE read from the path in
  `BREAKER_SYNC_API_MANIFEST_FILE`: `{ version, version_code, apk_url, sha256,
  signature, notes }` (F20/F21, ADR-011). **Built**, public, no session.
  The variable unset, or no file at the path: 404 not_found, "No release yet". A
  file that is there but unusable (a folder, over 65,536 bytes, not UTF-8, not one
  JSON object, a missing, blank or mistyped field, a version_code below 1): 503
  unavailable, a fixed body that echoes nothing of the file. A valid file: 200, the
  body rebuilt from the six fields in that order. The release tool that writes the
  file is built in the deploy module (`scripts/write-manifest.sh`, with `sign-manifest.sh` and `serve-release.sh`, which puts the file at `/var/lib/breaker/releases/current/latest.json` through the read-only `breaker_releases` mount); it is tested with the real openssl and python3 and has not been run on a real build.
- **Model files for phones, no sign-in (ADR-068 and its Amendment A1; built in `models/ModelFilesRoute.kt`,
  unit-tested, not run on a real server).** sync-api serves the model copies that server/modules/model-mirror keeps in the `breaker_models`
  volume, mounted read-only at `BREAKER_SYNC_API_MODELS_DIR` (default `/var/lib/breaker/models` when unset; a
  value that is not an absolute path stops the start with a `sync-api:` line naming the variable). Two routes,
  both GET only, listed next. Who may call them: ANYONE, with no token. An `Authorization` header is ignored, never checked and never logged. Models are public
  upstream files, so nothing private is served. No admin route and no write route: sync-api never writes the
  volume. Start order does not matter: a missing folder or `manifest.json` is "no copy" (404), never a start
  failure. Compose (deploy): sync-api gets the volume line `- breaker_models:/var/lib/breaker/models:ro` and the
  environment line `BREAKER_SYNC_API_MODELS_DIR: /var/lib/breaker/models`.
- **Rate limit on the model routes (built).** Checked FIRST in each route, before the disk
  is touched and before `{sha256}` is read, with the existing counter store, address rule (socket peer, or the
  right-most unlisted `X-Forwarded-For` entry behind a proxy listed in `BREAKER_TRUSTED_PROXIES`; the stack's
  proxy is listed), fixed 60 second window (`RateLimitCounterStore.WINDOW_MS`) and `checkPair`. Closed values:

  | route name in `rate_limit_counters` | route | per address | all addresses together |
  |---|---|---|---|
  | `models-manifest` | `GET /v1/models/manifest.json` | 30 | 600 |
  | `models-file` | `GET /v1/models/files/{sha256}` | 6 | 60 |

  Every request counts, a 404 one included; a refused request counts nothing. A refusal is 429 with
  `Retry-After` (whole seconds, 1 to 60: the seconds left in the window, rounded up) and the existing fixed body
  `{"error":"rate_limited","message":"Too many requests."}` (`RateLimitEnforcement.kt`), which holds no number,
  key or address. Under the existing admin switch (`rate_limits_enabled`, `GET`/`PUT /v1/admin/rate-limits`;
  off means no limit). When the counter check fails the request goes on and counts nothing (the rule of salt,
  sync push and older: these are public reads). Why these numbers: one download is one manifest read plus one
  archive request and a few resumes, and a phone that falls back reads the manifest once per tap; 6 archive
  requests a minute from one address stops a stranger from re-pulling a 466 MiB file in a loop faster than the
  window, and 60 together bounds how many downloads start in one window. How many are open at once is bounded by
  the proxy: 4 for one address. They are chosen, NOT measured.
- `GET /v1/models/manifest.json` - No token. Answers, closed
  list, after the rate limit: 200 with the bytes of `manifest.json` as they are on disk (at most 65,536 bytes;
  a larger file is treated as unreadable), `Content-Type: application/json`, `Cache-Control: no-store`; 404
  `{"error":"not_found"}` when the file (or the folder) is absent (no copy and no download running: the phone
  then takes GitHub); 503 `{"error":"models_unavailable"}` when the file exists but cannot be read or is over
  the cap; 429 as above. sync-api does not parse the manifest.
- `GET /v1/models/files/{sha256}` - No token; the same rate
  limit (its own route name). `{sha256}` must be 64 lowercase hex digits; anything else is 404
  `{"error":"not_found"}` before the disk is touched. The file is `<models dir>/archives/<sha256>.tar.bz2`;
  absent or not a regular file: 404 `{"error":"not_found"}`. 200: the whole file, `Content-Type:
  application/octet-stream`, `Content-Length`, `ETag: "<sha256>"`, `Cache-Control: no-store`. A request with
  `Range: bytes=N-` (one open range only) and either no `If-Range` or `If-Range: "<sha256>"`: 206 with
  `Content-Range: bytes N-<L-1>/<L>`; N at or past the length: 416 with `Content-Range: bytes */<L>` and no body; an
  `If-Range` that differs: 200 with the whole file. Any other `Range` form is ignored (200 whole file). No
  redirect, ever. The body is streamed from disk in 64 KiB chunks; nothing is read whole into memory.
- Model route tests (`ModelManifestRouteTest`, `ModelFileRouteTest`, `ModelArchiveStreamTest`, `ModelRoutesLimitTest`,
  `ModelRoutesWiringTest`, `SyncApiConfigModelsDirTest`): a fake models folder; every status above; the 206 arithmetic and the If-Range rule; a request
  with no token and one with a garbage `Authorization` header both answered 200; the 31st manifest read and the 7th
  archive request from one address in a window answer 429 with the fixed body and `Retry-After` in 1..60; the global
  caps; another address is not stopped; the switch off lifts the limit; a failing counter store lets the request
  go on; a `../` and an uppercase sha256 refused as 404; nothing outside `archives/` is read; a missing folder
  answers 404 and a missing variable uses the default.
- `POST /v1/admin/roles` — **admin-only**: assign/revoke admin on another account.
  Built (adminSetRole): the body is exactly `username` (a string) and `admin` (true or false), nothing
  else; the answer is 200 with the stored username and the new role (asking for the role the account
  already has is a 200 that changes nothing); an unknown or invalid name is 404; a demotion that would
  leave no admin is 409, decided in the same statement that writes the role; a pending account may be
  promoted or demoted. The role is read from the account on every call, so a demoted admin's session
  and admin agent tokens stop being admin at once.
- `GET /v1/admin/health` — admin-only: server health + latest GIT tag.
  Built (adminHealthRoute): 200 with `{"status":"ok","git_tag":...}` for an admin token (401 without a live token, 403 for
  a non-admin); status is always `ok` (the token check needed the database); `git_tag` is the value of the
  environment variable `BREAKER_SYNC_API_GIT_TAG` (1 to 64 printable ASCII characters, no spaces), or `unknown`
  when it is unset. Nothing sets it today: the deploy compose file does not set it. A failing token check is the fixed 503.
  The unauthenticated `GET /health` answers `{"status":"ok"}` and is unchanged. The admin health route checks the
  process and the database only, no other service.
- `GET /v1/status` - **any signed-in user** (a session or an agent token; no role check, no scope check): which services
  are up: names, booleans and, for the speech service, one word that says why it is down. Built (`status/StatusRoute.kt`, `status/StatusProbe.kt`): 200 with
  `{"services":[{"name":"sync-api","up":true},{"name":"whisper-server","up":false}]}`; 401 without a live token; the
  fixed 503 when the token check fails. sync-api is listed up because it answered. whisper-server is listed only when
  the environment variable `BREAKER_WHISPER_HEALTH_URL` is set (a plain http or https URL, never taken from a request;
  a blank or malformed value stops the start with the usual configuration error); unset means it is not listed, so a
  stack without it never shows "down". The probe is one GET of that URL, 1 second for the connection and 1 second for
  the answer, no redirect followed, the body never read (it names an address) and only HTTP 200 is up; a refusal, a
  timeout, any other status or any exception is `"up": false`, never a 500. The answer is cached for about 10 seconds,
  failures too, and callers who arrive together share one probe, so a user cannot make sync-api hammer whisper-server.
  While whisper-server is up one more entry comes last: `{"name":"speech-service","up":true}`, or `"up":false` with
  `"reason"` as one of `not_reachable`, `key_refused`, `switched_off` and `setting_unknown`. sync-api asks
  whisper-server's `/health/forwarder` for it, one question at a time, keeps the answer for about 10 seconds and drops it
  at once after a successful PUT or DELETE of the transcription service. No address, key or other text is in it.
  The route waits at most 3 seconds for it, the wait for a question that runs included; when they run out the entry
  stands there as down with `not_reachable`. After a question that had the full 3 seconds that answer is kept like every
  other; after one that was cut short, because its caller had waited behind another question, it is not.
  Clock and probe are injected ports (`StatusProbe`), so the tests need no socket and no sleep; one wiring test reaches
  the route through `syncApiModule` and one runs the real probe against a closed local port. No rate limit on this route,
  on purpose: the cache and the shared probe above bound it, and ADR-041 covers the open routes only. The deploy setting is
  built (the compose service address of whisper-server and the internal network are set by the deploy compose file).
- `GET/PUT/DELETE /v1/admin/transcription-service` - **admin-only**: read, update and delete the
  configured transcription endpoint (name, base URL, an optional key, enabled) (F26).
  GET answers the stored name, base URL, enabled flag and a boolean saying whether a
  key is set; the key value is never returned. PUT updates name, base URL and enabled;
  the key member is optional and write-only - omit it or send null to keep the stored key,
  except when the scheme, host or port of the base URL change: then the stored key is deleted
  in the same transaction, so it never goes to an address it was not saved with. A key with a
  character outside 0x21 to 0x7E is refused with 400. The answer never echoes the key.
  PUT also stores the mark `transcription_service_in_use` in `server_settings`, a number made
  from the scheme, host, port and key; it stands in no answer and no log. A row whose mark is
  missing or does not fit was saved or changed by a version that does not know the mark: whisper-server is told that nothing is saved, the key is
  handed to nobody, and GET answers `"in_use":false` and `"api_key_set":false` for it. DELETE
  removes the row, its key and the mark, and answers the empty shape; whisper-server then uses
  the address of its environment. A base URL the URL validator refuses,
  or a bad body shape, answers 400 `bad_request` "transcription service settings are not
  valid"; a body over the cap answers 413 `payload_too_large`; a store failure answers
  the fixed 503. Mirror of `admin/AdminTranscriptionServiceRoute.kt`:
  bearer 401 -> admin 403 -> body cap 413 -> body shape 400 -> fixed 503 on a
  store failure -> read-back state. Admin only: 401 no bearer or an unknown one, 403 a non-admin
  session or an agent token without admin scope; an agent token with admin scope is allowed.
- `POST /v1/admin/test-service` - **admin-only**: check the transcription service in use.
  **Built** (`AdminTestServiceRoute.kt`): the order is bearer token (401 `unauthorized`; the
  fixed 503 when the token cannot be read), admin role (403 `forbidden`), then one GET of whisper-server's `/health/forwarder`, whose address comes from
  `BREAKER_WHISPER_HEALTH_URL` and never from a request, with 8 seconds in all. whisper-server reads the
  saved setting fresh for it, checks the address a saved name leads to at the connection (T20, ADR-008) and
  asks the service. The answer is 200 `{"reachable":true}` or 200 `{"reachable":false}`, with `state` as
  `key_refused`, `switched_off` or `setting_unknown` when that is the cause; no address, key or exception
  text is in it. CancellationException is rethrown. No request body is read. The route does not call
  `probeServiceBaseUrl` (`admin/TranscriptionServiceProbe.kt`), which probes one address by itself.
- `POST /v1/admin/agent-tokens` — **admin-only**: create a scoped token (name,
  optional expiry, owner account). `GET /v1/admin/agent-tokens` — **admin-only**: list
  the live agent tokens. `DELETE /v1/admin/agent-tokens/{id}` — revoke (F27).
  **Built**: POST and GET (`AdminCreateAgentTokenRoute.kt`, `AdminListAgentTokensRoute.kt`;
  the store calls are `issueAgent`, `listAgentTokens` and `usernameOf`). Admin means a
  session token of an admin or an admin-scoped agent token. The order of POST: bearer
  token (401 when missing or dead), admin role (403), body size cap (413), body shape
  (400), the owner account (404 when unknown), then the store; GET stops after the admin
  role and reads the store. A store failure on either is the fixed 503, with no
  exception text. POST takes `name`, `owner_username` and an optional `scope` (default
  `transcribe`; `admin` only for an admin owner, else 400) and an optional `expires_at`
  (an instant in the future, else 400). An owner waiting on a reset answers 409. It
  answers 201 with the token value, once. GET answers every live agent token of every
  account, oldest first, each with `id`, `name`, `owner_username`, `scope` and `expires_at`:
  a revoked token never appears, an expired token that was not revoked does, and no
  token value or hash is ever sent.
- `DELETE /v1/admin/sessions/{id}` — **admin-only**: end one session of any account by its id (ADR-036). BUILT.
- Agent auth: `Authorization: Bearer <agent-token>` on `POST
  /v1/audio/transcriptions` + `GET /v1/jobs/{id}` — same FIFO queue, results to
  the owner's namespace. These two routes are served by whisper-server, not by this module: it
  asks this module only whether the token is live. The agent-token request limit (T19) is built
  there, optional and off unless the admin sets it; its rules are on the whisper-server card.
- `POST /v1/admin/reset-account` - BUILT. `{username}`, **admin-only**: an admin session token or
  an admin-scoped agent token, the one exception to the rule that key-bearing routes refuse
  agent tokens. The rules of this route, in order (`admin/AdminResetAccountRoute.kt`,
  `reset/ResetStore.kt`). (1) The caller: no, malformed, unknown, revoked or expired token is 401, a
  failed token check is 503. (2) Not an admin (a user session, or an agent token whose effective
  scope is not admin) is 403 "Admin role required". (3) A body over 4096 bytes is 413. (4) The body
  is exactly one member, `username`, a string (a null, a number, an extra or a repeated member is
  400). (5) A name that is not valid, or that no account has (the lookup uses the lower-case form),
  is 404 `not_found` "Account not found". (6) Then ONE transaction: the verifier hash is replaced
  with 32 fresh `SecureRandom` bytes (so no password can match even if a branch is missed) and
  `reset_pending` is set to 1; `wrapped_dek`, `wrapped_box_privkey`, `box_pubkey` and
  `prev_wrapped_dek` are cleared; `reset_at` is set from the injected clock; `key_version` is kept
  (it never goes backwards, so the next bootstrap sets previous + 1 and a stale pre-reset device's
  pushes are refused); `change_seq` goes up by one and `purged_through` is set to that new value in
  the same statement, so after a reset every earlier cursor of `GET /v1/transcriptions`, also one at
  the old head, is 410 and the client is to do a full resync (decided, not built on the phone), while a
  first page after the reset and its
  `next` are not; every token of the account (sessions and agent tokens) is revoked and its
  unredeemed sign-in codes are deleted; its transcriptions are deleted outright (undecryptable once the
  keys are gone), tombstones too; the wrong-password row is cleared; and any
  older reset code is replaced by the new one. A failure anywhere rolls all of it back and answers
  the fixed 503. The answer is 200 `{"reset_code": "..."}`. An admin may reset their own account;
  that revokes the token they called with, so their next call needs a new sign-in. The reset also
  deletes the account's pending-sealed rows, in the same transaction, because they are sealed to the box key
  that was cleared.
  The reset code: 32 random bytes from `SecureRandom`, shown as 43 URL-safe characters (base64url,
  no padding, 256 bits), single use, 24 hours from the injected clock (dead AT the instant), kept
  only as a SHA-256 hash in `reset_codes`. There is ONE live code per account (the table has one row
  per account, and a new reset replaces the old row, so the old code stops working). The row is
  deleted when the code is used, when it expires (`ResetStore.deleteExpired`, called by
  `runHandoffSweep` in the same loop as the hand-off codes, every 60 seconds and at boot), and with
  the account. There is no session cap in this module, so a reset does not touch one. The code
  appears in the 200 answer only and in no log. Whoever calls `POST /v1/auth/complete-reset` first
  with that code chooses the new password on their own device - in the normal flow that is the
  user, but this endpoint cannot itself tell that apart from the admin completing it before handing
  the code over; that risk and its mitigation (DEK/keypair rotation at the account's next password
  change) are ADR-018's to state, not this module's to paper over.
- `POST /v1/admin/delete-account` - **admin-only** (admin session or agent token with the admin scope), body exactly
  `{"username","confirm"}`, both strings and equal character by character: deletes one account and all it holds on every
  server part. Refused for the caller's own account (409 `own_account`), for an admin (409 `is_admin`) and while training
  is off but may hold recordings (409 `training_off`). 200 `{"status":"deleted"}`; 202 `{"status":"finishing"}` when the
  account is gone and the server is still telling the other parts; 503 when a part did not answer (the account stays,
  signed out). Bodies and order: `AdminDeleteAccountRoute.kt` and the API description.
- `POST /v1/admin/clear-store` — **admin-only**: clear transcriptions per-user (username given)
  or for all users (username null or omitted); confirm must be true. Every live row gets a delete
  record (a new change number each, body cleared), so other devices remove the rows through the
  feed; unknown or invalid username 404; answers 200 with the cleared count. For all users one
  transaction per account, so a failure on one account answers 503 and leaves the accounts already
  cleared cleared. The reset path (`deleteAllOn`) is separate and leaves no delete records. BUILT.
- Retention: transcriptions TTL = **3 months** (ADR-010 precise rule); purge job enforces it (F28).
  Ruled in ADR-035; the logic and the schedule are built. `TranscriptionPurge.expireDueOn`
  turns the live rows of one account older than the TTL (`RETENTION_TTL_MS`, 90 x 24 h, by `stored_at_ms`,
  a row exactly at the cutoff is kept) into delete records, oldest first, at most a batch cap per call,
  on the caller's connection inside the caller's transaction, and returns how many it did. Each takes a
  new change number through `markDeleted` (body cleared, deleted set, `stored_at_ms` = now), and
  `PrevKeyRule` runs once for the batch. It never raises `purged_through` (only the floor purge does)
  and never touches a delete record or another account. A TTL or a batch cap below one is refused.
  **Built (server, this module):** `ExpiryScheduler` runs once a day (`START_DELAY` after start, then every
  `INTERVAL` = 24 h, injectable clock so tests run instantly), walks every account from `accountIds()`,
  calls `expireDueOn` with **only** `RETENTION_TTL_MS` as ttl, a named `BATCH_CAP` (500 rows per batch,
  one batch = one transaction), repeats an account while a batch comes back full up to
  `MAX_BATCHES_PER_ACCOUNT_PER_RUN` (10), catches one account's failure and logs only its class name without
  killing the schedule or echoing data. `nowMs` is read from the clock at each batch. It starts inside the existing
  sweep job in `SyncApiMain.kt` beside the other sweeps and stops inside `stopSweep`, before the database
  closes, exactly once. Live rows only, by `stored_at_ms`, never raises `purged_through`, never touches a
  delete record or another account. An account with no live session keeps its delete records until a
  session exists and pulls; growth is bounded by that account's own expired rows, one delete record per
  expired row. The job starts one hour after each server start and then every 24 hours; a server
  restarted more often than hourly never runs it; deploys are rare.
  Phone retention tombstones reaching the server stay deferred with the tombstone port.
- **Log policy (F32):** events only, per-user — auth, admin actions, queue
  health. **Never plaintext transcriptions** (T22).
- **Multi-admin config:** concurrent edits to the transcription service config
  are **last-write-wins** (documented default; no locking in v1).

**Planned (ADR-035, ADR-036), partly built:** where an item below says BUILT, that part is in main; every other part is planned, not built.
- The changes-since pull of `GET /v1/transcriptions` is decided; it is BUILT, with a
  cursor. The cursor is a server-assigned change number, unique to the account and strictly
  increasing on every row write (insert, replace and delete). It is sent as an opaque
  string, and it is exclusive: the client asks for the changes after it. The client stores
  it and sends it back as a `since` query parameter on `GET /v1/transcriptions`, and the
  reply carries the next cursor. A delete is a flag on the row in the same feed: the row
  keeps its id, client id and change number, loses its body and is marked deleted. A delete
  record is purged once every live session of the account has pulled past it. A device whose
  session has expired signs in again and does a full resync, so it needs no old delete
  records (the phone's full resync is decided, not built). BUILT (server, ADR-035 section 1D): a list
  longer than one page carries a LIST cursor, so a new device can finish its first list even when
  `purged_through` is above the change of the 100th live row. The routes and the transcriptions table are
  BUILT (the two route bullets above).
  The change number and the delete flag are BUILT in the store (migration 5: every insert and replace takes
  the next number of the account inside the write, and a push of a deleted row is a no-op); the DELETE route,
  the store delete and the resave mark are BUILT; the `since` parameter, the page object, the 400 and the 410
  are BUILT; the write of the pulled number and the purge of delete records are BUILT (a pull with a since
  sets the number; every successful pull purges).
- Sign-in from the website: a start route, where the website creates a one-time code after the person signs in
  (single use, 5 minutes, a new kind in the token store), and an exchange route, where the app trades the code
  and its one-time secret for a session token and the sealed key package. The website page makes the sealed
  package, sealed to the app's public key; the server keeps it until the exchange, which hands it to the app
  and deletes it, never past the code's 5-minute expiry, and never opens it. The store layer under both routes
  is BUILT: migration 4 (the device name column and the sign-in code table), the code store, the 60-second
  sweep that deletes dead codes, and the rule that ending a person's sessions also deletes that person's
  codes. The two routes (`POST /v1/auth/handoff/start`, user session token only, and `POST
  /v1/auth/handoff/exchange`, no token) are BUILT; the app calls the exchange route and stores the received
  package (BUILT on the phone); the website page is built: its derivation, box key and sealing steps are implemented, and it calls the start route. A hand-off code is never made for a pending account (the start
  answers as for a missing account), and a code found on a pending account at the exchange is spent and
  refused with the one answer. At most five codes of one account are live at once: a start that finds five live codes first deletes the oldest of them. The start answers 201 with the code, 400 for a bad body, 401 for an account that is missing or waiting for a reset, and 403 for an agent token. The exchange answers 200 with the session token and the sealed package, 400 for a bad body or device name, and 401 for any other refusal. Neither route is rate limited.
- Wrong-password limit, on the sign-in path (website and device): after 5 wrong passwords for one name from one address key, sign-in for that pair waits 15 minutes, and after 20 wrong passwords for one name from any addresses, sign-in for that name waits 15 minutes. The address key is the one the login limit uses, so an IPv6 address counts as its /64 network. An address that cannot be read counts toward the name limit only and never locks a pair. It is on by default and the admin can turn it off. The failure counting is BUILT (migration 13, the table signin_attempts keyed by name and address key, `accounts/SigninAttemptStore.kt`, called by `AccountStore.verify`) and the locked answer is BUILT: `verify` reads the lock first, for a known and an unknown name alike, before the account row and the hash, and the login route answers 423 with the fixed body `Too many wrong tries. Try again later.` and no Retry-After header; a right password for a locked name or a locked pair is refused the same way and touches nothing; a counting write that fails (the lock read, the count, the clear) never changes the answer. The try that sets a lock still answers the plain 401. The admin switch is BUILT on the server (migration 7, the table server_settings, `settings/ServerSettingsStore.kt`, read by `AccountStore.verify` on every attempt, default on; off = no counting, no refusing, no lock read, and the stored attempts are kept; a failed read of the switch counts as on; an absent row reads on, and only a stored integer 0 reads off, any other stored value, even a real number or text, reads on). The admin route that flips it is BUILT: `admin/AdminWrongPwLimitRoute.kt`, GET and PUT /v1/admin/wrong-pw-limit, admin only; a missing or unknown token answers 401, a caller that is not an admin answers 403, and both come before the body is read; the PUT body is exactly one member, enabled, the literal true or false, and anything else answers 400 bad_request with the contract text; the answer is 200 with the stored state read back; a store failure (the resolve, the set, or the read-back) is caught and answered 503 Service Unavailable with the plain body `{"error":"unavailable","message":"The service is unavailable, try again later"}`; the exception text never reaches a body, a log or a message, and a cancellation is rethrown (it is a shutdown, not a store error). The revoke route (`DELETE /v1/admin/agent-tokens/{id}`) answers the same 503 when its resolve, the existence check or the revoke throws. The drop at registration is BUILT: `AccountStore.register` deletes the wrong-password rows left for the folded name inside the same transaction as the insert, after a successful insert only (a refused registration drops nothing). The drop and the insert are one transaction: a failed drop leaves no account and the row as it was. The clear hook is BUILT: `AccountStore.clearAttempts` deletes every wrong-password row of a name in a transaction of its own, for a caller that has none (a malformed name touches nothing, a database error is not swallowed, no token is touched, so a signed-in session is not affected); no route calls it today. The password change, the admin reset and the completion of a reset clear the rows inside their own transaction through `SigninAttemptStore.clearOn`, which runs the same delete on the caller's connection. The sweep is BUILT: `SigninAttemptStore.deleteStale` deletes expired locks and partial counts with no wrong try for more than 15 minutes, and `accounts/SigninAttemptSweep.kt` runs it at boot and then every 5 minutes inside the one sweep job that `SyncApiMain` starts with the application and stops before the database closes; a failed sweep is swallowed and never touches a sign-in, and the attempt-time rule still decides. The password change is BUILT (the route above). The admin reset is BUILT: it clears the rows of the reset name inside its own transaction through `SigninAttemptStore.clearOn`, as the completion of a reset does. It limits online guesses only and does not slow an attacker who holds a stolen verifier hash (see the honest limit below). The wrong-password lock stays fail-open: a lock read that fails counts as not locked, a counting write that fails is ignored. When the table is full, one unlocked row of another name is evicted; when none can be evicted, the new row is skipped and no error is raised.
- Rate limits on register, salt and setup (ADR-041 step c, BUILT): `POST /v1/auth/register` allows 10 requests per source address and 120 from all addresses together in a fixed 60 second window, and `POST /v1/auth/salt` and `GET /v1/auth/setup` each allow 60 per address and 1200 together. The address is the socket peer, unless the peer is listed in `BREAKER_TRUSTED_PROXIES` (ADR-041 step f, BUILT): then it is the right-most `X-Forwarded-For` entry that is not itself listed, written as a normalised address (`accounts/TrustedProxies.kt`, the pure rule `xffKey`; only that header is read). The list is comma separated IPv4 or IPv6 literals or CIDR blocks, read at start, default empty (trust none, the header is ignored); more than 20 entries, an entry over 45 characters, a host name or other text, or a prefix length of 0 stops the start with a `sync-api:` message that names the variable. The peer is the key when it is not listed, when every entry is listed, when the header is absent, and when an entry cannot be read as an IP literal, or there are more than 20 entries, or one is over 45 characters (a header that cannot be read never decides a key). There is no admin route for the list yet; behind a proxy that is not listed every client looks like the proxy. The counters are rows of `rate_limit_counters` (migration 11, key route + address, the global row is the address `*`), kept by `accounts/RateLimitCounterStore.kt` in one transaction per request: a refused request counts nothing, a full table (10,000 rows) first drops every row that is not live (its window expired, or it started after the clock reading; global rows are kept), and if it is still full evicts the one oldest row that is not a global row (ties: lower route, then lower address), so the new key is always counted; a global row is never evicted, and an address already in the table still counts. The sweep (`RateLimitCounterSweep.kt`) deletes expired windows every minute. Reachability: every address-keyed route has a global backstop checked in the same transaction before a new row is written, so at most 3,540 new address rows are written per 60 second window (120 register, 1,200 salt, 1,200 setup, 240 login, 120 complete-reset, 600 model manifest, 60 model file), so the live address rows are at most 7,080 (two windows), below the cap; with the expired rows the sweep has not deleted yet the table can come near 10,620, and at the cap the expired rows go first, so no live row is lost. Many accounts on the sync and older routes, which have no global counter, can fill it further. The routes take the counter store as an optional parameter (the module passes the real one; a test of one route alone may leave it out). The check runs first in the route, before the body is read and before any hash or lookup, the same for a known and an unknown name. A refusal is 429 with `Retry-After` (whole seconds, 1 to 3600) and a fixed body that holds no number, key or address. A switch that cannot be read counts as on. If the counter check fails, login, register, setup and complete-reset answer the fixed 503 and count nothing, while salt, sync push and older go on and count nothing; a cancellation is never swallowed. The rule is `enforceLimits` plus the `orGoOn` wrapper over three small ports (the switch read, the source address, the counter check), so a test can play every failure. A source pin (`SyncApiMainWiringTest`) keeps `main` launching the counter sweep; the sweep itself is tested on its own. One admin switch for all of them, `GET` and `PUT /v1/admin/rate-limits` (setting `rate_limits_enabled`, default on, read live; an absent row reads on), mirrors the wrong-password switch. The numbers are constants, not settings. `POST /v1/sync` is limited per account (ADR-041 step e, BUILT): 600 pushes in a fixed 60 second window for the key `acct:<account id>` (route `sync`, no global counter, so one busy account cannot stall the others), checked right after the session check and before the body is read, under the same admin switch, with the same refusal (429, `Retry-After`, the fixed body), and when its counter check fails the push goes on and counts nothing; a push with no token or with an agent token is refused before the check and counts nothing. `syncRoutes` takes the counter store and the settings store as optional parameters (null means no limit; the module passes both). Complete-reset has its own limit (ADR-041 step d, the next item).
- Rate limit on complete-reset (ADR-041 step d, BUILT): `POST /v1/auth/complete-reset` counts FAILED attempts only, 10 per source address and 120 from all addresses together in the same fixed 60 second window, under the route name `complete-reset` in `rate_limit_counters`. A right reset code is never counted and never refused for rate: it goes on to the slow hash and the write as before. The route reads the body and runs the cheap code check first; only a failing request meets the limit. Counted failures: a body that does not parse (400), a name that breaks the rules or a code that does not match (the one fixed 401), and a completion the store refuses (401). Not counted: a body over the cap (413), an agent token (403), a right code with a bad salt, KDF value or verifier (400), a storage failure (503) and success. When the address or the total is already at its cap, a failing request is answered 429 with `Retry-After` and the fixed body, and is not counted again (`RateLimitCounterStore.peekOverCap` reads, `countFailure` counts, two calls). The same switch and the same socket-peer address apply; it fails closed: a failed peek or a failed count answers the fixed 503 instead of the 401 (nothing counted on a failed peek).
- Rate limit on the older-rows read (`GET /v1/transcriptions/older`, BUILT): limited per account, not per address: route `older`, key `acct:<account id>`, 30 reads in a fixed 60 second window, with no global counter. The check comes right after the session check and before the `older_than` bound is read, so a malformed bound counts; a 401 or 403 is never counted. It runs under the same admin switch, with the same refusal (429, `Retry-After`, the fixed body), and when its counter check fails the read goes on and counts nothing. The 30 is chosen from the cost of one read and one answer; it is a guess and it is NOT measured.
- Rate limit on login (ADR-041 Update "login", BUILT): `POST /v1/auth/login` allows 20 requests per source address and 240 from all addresses together in a fixed 60 second window (route name `login`, the same counter store, key rule, trusted-proxy list and admin switch as register and salt). The check runs first in the route, before the body is read and before any hash or lookup, so a known name, an unknown name and a malformed body are counted the same; a refusal is the same 429 with `Retry-After` and the fixed body, and a refused request counts nothing. It sits beside the per-name wrong-password lock (423), which it does not replace: the lock bounds guesses at one name, the address limit bounds the slow hashes one address can make the server run across many names. The numbers come from the register measurement (one 600k-iteration PBKDF2 hash, about 0.1 s on one core): 240 a minute is at most about 40% of one core for all addresses together, and 20 a minute per address keeps a driver who mistypes a few times far below it. `authLoginRoute` takes the counter store as an optional parameter: null means no limit and is for tests only; the module passes the shared store, and a source-text test pins that call. It fails closed: a failed counter check answers the fixed 503. An IPv6 address is counted as its /64 network on this route only (the register, salt and complete-reset routes keep the key of one address; the sync and older-rows routes key one account). A window that starts after the clock reading counts as expired. Behind a reverse proxy BREAKER_TRUSTED_PROXIES must list the proxy, or every client shares the one address of the proxy and the login limit of 20 a minute applies to the whole server; the start prints one line when the list is empty and the limits are on, and reads the admin switch once, at start.
- Key upload and the stored key columns are BUILT: migration 8 (`db/SchemaV8.kt`) adds six nullable columns to `accounts` by ADD COLUMN, with no rebuild of the table: `wrapped_dek`, `wrapped_box_privkey`, `box_pubkey`, `prev_wrapped_dek`, `rekeyed_at` and `reset_at`. NULL means keyless. CHECK constraints pin the lengths (`wrapped_dek` 60, `wrapped_box_privkey` 60, `box_pubkey` 32 and `prev_wrapped_dek` 60 bytes), and one more CHECK requires the three key columns to be all set or all NULL. `rekeyed_at` and `reset_at` are stored as epoch milliseconds. With it come the route `POST /v1/auth/keys` (above; `AccountStore.storeKeys` writes the three values and raises `key_version` by one in one transaction) and a change to login: login answers the stored values read by `AccountStore.keysFor` (the key fields as the canonical padded base64 of the stored bytes, `key_version` as the stored counter, `reset_at` and `rekeyed_at` as ISO-8601 UTC strings made from the stored epoch milliseconds, always with exactly three fractional digits by `formatInstantMs` in `transcriptions/SyncTimeFormat.kt`, so a whole second prints `.000`); a keyless account still gets the key fields null and `key_version` 0. The password change (`POST /v1/auth/change-password`, above) writes `prev_wrapped_dek` (as sent) and `rekeyed_at`, and the previous-key rule clears `prev_wrapped_dek` again; `reset_at` is written by the admin reset. Migration 9 (`db/SchemaV9.kt`) is BUILT: it adds `accounts.reset_pending` (INTEGER NOT NULL DEFAULT 0, CHECK in 0 or 1) by ADD COLUMN, with no rebuild of the table (other tables hold foreign keys to accounts that would cascade), and the table `reset_codes` (one row per account: `account_id` primary key referencing accounts with ON DELETE CASCADE, `code_hash` a blob of exactly 32 bytes, `issued_at_ms`, `expires_at_ms` above it) with an index on `expires_at_ms`. The database `user_version` is 13. Migration 12 (`db/SchemaV12.kt`) creates the `transcription_service` table: one row with the name, the base URL, an optional key and the enabled flag. Migration 13 (`db/SchemaV13.kt`) replaces the table `signin_attempts` with one keyed by name and address key. The admin reset, the reset codes and the reset-pending mark of an account are BUILT (the two routes above).
- An admin route to end a session at once is BUILT on the server (ADR-036): `DELETE /v1/admin/sessions/{id}`,
  admin only, 204 with no body. An admin session and an agent token whose effective scope is admin are both
  accepted; a non-admin session or a non-admin-scope agent token answers 403, and a missing or dead token
  answers 401 - the auth is resolved and tested before the id is read, so a non-admin with a garbage id gets
  403, not 404. The id is decimal digits only; a bad id and any id that is not a live session of any account
  (unknown, an agent token row, already revoked, expired, past the 180-day cap) all answer one fixed 404
  carrying no part of the id. The store work is one transaction (`TokenStore.revokeSessionById` reads the
  row's account_id with an id-only SELECT, then runs the existing `REVOKE_DEVICE_SQL` bound to that account
  and the id; the UPDATE carries the whole liveness rule), so a check and a revoke cannot be split; the
  account's hand-off codes are left alone and agent
  tokens are never revoked by this route. A store failure answers the fixed 503 and a cancellation is
  rethrown, never answered.
- A device list for an account, BUILT on the server: `GET /v1/auth/devices` lists the caller's live sessions, oldest first, at most 50 rows; each row holds `id`, a nullable `name`, `last_seen` in the feed time form and `current` (true only for the presented token). There is no devices table. Rename one device: `PUT /v1/auth/devices/{id}` accepts a body `{"name": "..."}` (checked as sent: at most 64 code points, no ISO control and no unpaired surrogate; then stored trimmed, and a name that is blank after that is refused: the same rule as the sign-in device name), answers 204 on a live own session, 400 on a malformed body or invalid name, 413 over 4096 bytes (the shared bounded body reader), 404 on a bad/unknown/foreign/agent/revoked/expired/cap id, 401 without a live user session, 403 on an agent token, 503 on a store failure; the calling device may be renamed and its token stays alive. Sign-out for each device and "sign out all my devices" are BUILT on the server as the two user routes `DELETE /v1/auth/devices/{id}` and `POST /v1/auth/devices/sign-out-all`, both 204 with no body, bearer user session token only, an agent token refused 403, a missing or dead token 401 and a store failure the fixed 503. The one-device route proves the id in one UPDATE that carries the account, the kind and the liveness rule, so another account's id, an agent token id, an already revoked, expired or past-the-cap id all answer one fixed 404 with no part of the id in the body; the account's hand-off codes are left alone. The sign-out-all route uses `revokeOtherSessionsOn` with a keep id that cannot be a live session, so it revokes every live session of the account including the caller's and deletes the account's hand-off codes; agent tokens are never touched by either route. The app's rename call is not built.

**Roles (F22, T16):**
- `admin` — first registered account; can assign/revoke admin, force update
  checks, view health.
- `user` — isolated data, no admin powers.
- Role checks are **server-side only**; the client never trusts its own role claim.

**Isolation (N13):** every query is scoped by the authenticated user_id. No
cross-user reads, ever. Training samples and transcriptions live in per-user
namespaces.

**Encryption at rest (F24, ADR-006):** the **client**, not this module,
generates the DEK and derives the KEK (Argon2id + HKDF split), and only at
the first-login bootstrap, not at registration. Registration receives and
stores, as-is, `{salt, kdf_params, kdf_version, hash(auth_verifier)}` (params
checked against the floor and the ceiling, and the version against 1, first, and
the verifier checked to be exactly 32 bytes before it is hashed) — never a
password, never a DEK, never a KEK. Login receives the auth verifier, checks it against the stored hash,
and returns the account's wrapped keys, its current `key_version`, and
`reset_at`/`rekeyed_at` unchanged (this module never unwraps the keys or
computes a version itself — it advances `key_version` only when it accepts a
bootstrap (`/v1/auth/keys`) or a `change-password`, by exactly one, and
never lowers it). Transcriptions from an account that has
completed its bootstrap are meant to be stored as **ciphertext only** (T17: this module stores
any standard-base64 string the client sends, and the app and the website both complete the bootstrap); a Phase
11–18 account that has not yet had its first Phase-19-or-later login still
has its transcriptions stored as **plaintext** (`key_version` 0) here until
that login's migration runs, and any account's own records can sit at more
than one `key_version` for as long as an interrupted migration or re-key
takes to finish replacing them (ADR-006) — this module does not distinguish
the cases specially, it just stores whatever `key_version` the client
uploads with each row and applies the replace/refuse rules on
`POST /v1/sync` above. Also stores each account's box public key
(ADR-018, plain) and wrapped box private key (DEK-wrapped, same treatment as
the DEK itself), used by `whisper-server` to seal agent-token job results
before they reach this module's pending-sealed store, when the account has
one yet.

**Honest limit (ADR-006/ADR-018):** this module never holds a usable key,
but for **Android** clients, whoever obtains its stored verifier hash or a
wrapped DEK — a DB/backup breach, a log line — can test password guesses
offline at Argon2id cost. That is not a gap in this module; it is the actual
strength of the scheme, and the wrong-password wait on sign-in limits online
guesses only and cannot raise that cost (auth hardening is explicitly out of
scope; docs/01, docs/05; see T25 — not T18, which is the queue's per-user
limiter and does not apply to these unauthenticated endpoints). **This does
not hold for the web FE:** that client's key-handling JS is served by
`web-fe`, a sibling of this module on the same server, so a compromised
server captures the password or DEK directly at the next browser login — no
guessing (T27). Separately, a **raw** (unhashed) leaked `auth_verifier` is
not an offline-guessing case at all: it logs the holder in immediately and
lets them call `change-password`, though `change-password` now also requires
`old_auth_verifier` in the body, so a token alone (without the raw verifier)
is not enough to rotate keys. An admin/agent-scoped reset destroys the
account's old transcriptions outright (and its pending-sealed rows) rather than
pretending to recover them, and bounds — rather than eliminates — whoever
completes it by rotating the DEK at the account's next password change
(R20, ADR-018).

**Build phase:** Phase 11 (keys and re-key in Phase 19; agent tokens, reset and pending-sealed in Phase 20). Needs first: `api-contracts`.

## Invariants
- A delete calls whisper-server and training over HTTP with the shared service key: `POST /internal/v1/account-erase`.
- A delete ends the account's sessions, agent tokens and sign-in codes before it asks any part to erase; the account row
  goes only after every asked part answered that nothing is left.
- After the row is gone, `server_settings` holds `account_delete:<id>` until every part has been told a second time; a sweep (at
  start, then every five minutes) finishes it.
- When a second admin makes the user an admin while the delete runs, the answer is 409: the speech jobs and the
  training recordings and models are already gone, the user is signed out and the account stays.
- The log line of a delete names the admin and the account id, never the deleted name.
- After a finished delete no table holds the account id or name, until somebody tries to sign in with that name.
- At the first start on a database from an earlier release, before any port opens, the file is written anew once
  (`VACUUM`). It needs free space of 2.4 times the database and its log in the database's folder. Too little space, a
  database larger than 64 MiB, a run stopped at 6 s in the part that can be stopped, or any failure: the server starts
  all the same, writes one log line and tries again at its next start. Known limit: A database larger than 64 MiB is
  never cleaned; the server logs one line about it at each start. A clean-up that is stopped by its time limit is tried
  again at the next start.
  While it runs it holds its copy in memory, outside the Java heap: up to the size of the database, at most about
  64 MiB.
  The clean-up runs once: after going back to an earlier release and updating again it does not run a second time, so
  what that release deleted in between can stay readable in the file.
- First registered account is admin; second is user (F22).
- Admin can promote/demote; users cannot self-promote (T16).
  Built: `POST /v1/admin/roles` (see its entry above).
- User A cannot read user B's transcriptions (N13 test).
- Sync retries don't duplicate (N12 test).
- `/v1/updates/latest.json` answers from the manifest file only: no path or no
  file is 404, an unusable file is 503, a valid file is 200 with the six fields
  rebuilt (test: UpdatesRouteTest).
- `POST /v1/auth/keys` rejects a second call once an account has keys — a
  keyless account can only get keys once per reset (ADR-006, ADR-018).
- A reset leaves an account fully keyless and token-less until
  `/v1/auth/complete-reset` runs; login fails cleanly in between (the 401 of a wrong
  verifier, counted like any wrong try), never partially, and `keys` and `change-password` answer 409.
- After a reset every earlier feed cursor, also one at the old head, is 410; the next push of the
  account takes a change number above `purged_through`.
- A reset also clears the account's pending-sealed rows in its own transaction, so
  `GET /v1/sync/pending-sealed` never returns a row sealed to a box key the reset just deleted; an ordinary
  re-key (`change-password`) clears every pending-sealed row of the account the same way (the client converts the waiting copies before it sends the request), and the first
  key store after a reset (`POST /v1/auth/keys`, only when it stores keys) clears too. A refused call clears nothing.
- An account has at most one live reset code; the code is stored only as a SHA-256 hash, is single
  use, and is dead at its expiry instant (24 hours after it was made).
- `register`, `change-password` and `complete-reset` never accept
  `kdf_params` below the ADR-006 floor or above its ceiling, or a
  `kdf_version` other than 1 (test: submit a weaker set, a heavier one and
  version 2, confirm the 4xx), and no endpoint hashes an
  auth verifier that is not exactly 32 bytes (test: submit 31 and 33 bytes,
  confirm the 4xx).
- `change-password` always advances `key_version` by exactly one and never
  accepts a same-or-lower `new_key_version` (test: replay an old value,
  confirm the 4xx) — there is no call shape that re-wraps without advancing
  it.
- `POST /v1/sync` never treats a higher-`key_version` push at an existing
  `client_id` as a duplicate, and never treats a lower one as an update — the
  first replaces, the second is refused (test: push both orders, confirm the
  replace and the 409).
- A push whose key_version is above the account's current key_version is refused with 409
  `conflict` (ADR-006: only the server sets it). BUILT: the check runs before the row
  lookup, so such a push never replaces a stored row.
- A push body over 1 MiB (1,048,576 bytes) is refused with 413 `payload_too_large` before it
  is parsed, and the exact cap is accepted. BUILT.
- A repeat of the same pair is a no-op that never overwrites the stored text, and a higher
  key_version replaces the one row of its client id in place, so the list keeps its place.
  BUILT.
- `GET /v1/transcriptions` returns only the rows of the caller's own account, in change order. The order is a contract of the sync pull cursor and does not change; the clients sort rows for display, newest first by spoken time (ADR-061).
  BUILT.
- A username is 1 to 64 characters from `A-Z a-z 0-9 . _ -` only. It is
  stored as typed; uniqueness and every lookup use its lower-case form, so
  "Bob" and "bob" cannot both exist and a lookup under another case finds the
  account (test: register both, expect the second refused; look up under a
  different case).
- The auth verifier is exactly 32 bytes; any other length is refused before
  any hashing. The server keeps only a salted hash of it (PBKDF2-HMAC-SHA256,
  600,000 iterations by default, a fresh 16-byte salt per account, the
  algorithm id and iteration count stored in the row so the cost can be
  raised later) and compares hashes in constant time.
- The server stores only the SHA-256 of a token's 43-character text, never the
  token itself, and a token never appears in any log. Looking a token up is an
  indexed equality on that hash (test: issue a token, search the database file
  for its text and confirm it is not there; resolve the token and confirm the
  row is found through its hash).
- A session token expires 30 days after its last use, and no session outlives 180 days from its
  creation: login stores an expiry of now + 30 days, and every resolve of a live session token
  moves its expiry to the lesser of now + 30 days and creation + 180 days (the slide is clamped
  at the cap, so a session that keeps being used still dies at 180 days). The live-check is
  scoped to sessions: an agent token past 180 days stays live (its expiry is set at issue and
  is never slid), and a session whose expiry is past its creation + 180 days is refused. A
  session row with no expiry gets one at its next use. A token past its
  expiry is refused with the normal 401 and stays refused, also after a later
  try. An agent token has an optional expiry of its own, is dead at its expiry
  instant, not after it, and is never moved by a use (test: issue an agent token
  that expires in the future, resolve it just before and exactly at that instant,
  expect found and then no; resolve a session token on day 29 and expect found
  with the expiry moved, on day 30 unused and expect refused).
- A token never carries more than its owner's role (ADR-009). Minting an
  admin-scoped agent token for an owner who is not an admin is refused. When a
  token is resolved, the effective scope is `transcribe` whenever the owner is
  no longer an admin, even if the stored scope is `admin`; routes must use the
  effective scope, not the stored one (test: mint an admin-scoped token for an
  admin, demote the owner, resolve, expect stored `admin` and effective
  `transcribe`; mint one for a plain user, expect the refusal).
- Revocation: `change-password` revokes every OTHER live session token of that
  account, keeping the one that presented it, and never touches agent tokens.
  A reset revokes every live token of the account, of both kinds. Deleting an
  agent token revokes only that agent token. Deleting an account removes its
  tokens (test: give an account two sessions and an agent token, keep one
  session and expect the other session revoked and the agent token still
  live; revoke all and expect none live; revoke one agent token and expect
  the rest live; delete the account and expect its tokens gone).
- An unknown, malformed, expired or revoked token all resolve to the same
  plain "no": nothing tells the caller which of the four it was (test: resolve
  one of each, expect the same empty answer every time).

### Internal listener and service key

Where it listens. sync-api runs two listeners. The public listener is set by BREAKER_SYNC_API_HOST and BREAKER_SYNC_API_PORT and carries the routes listed above. The internal listener is set by BREAKER_SYNC_API_INTERNAL_HOST and BREAKER_SYNC_API_INTERNAL_PORT and carries only the service-key routes: POST /internal/v1/token/use, POST /internal/v1/token/peek, POST /internal/v1/pending-sealed and GET /internal/v1/transcription-service: no health route, no account route and no admin route. whisper-server and training are its only callers; only whisper-server reads the transcription service. On shutdown the public engine stops first, then the internal engine, then the database closes exactly once; any token-store failure on the internal routes answers 503 {"error":"unavailable"} without exposing the exception text, and the service key is still checked first (wrong key stays 403).

Settings. The three new settings are read like the public ones: a set but blank value is refused, and the refusal names the variable and never a value. BREAKER_SYNC_API_INTERNAL_HOST defaults to 127.0.0.1, and the code does not check that it is a loopback or stack-internal address. Every wildcard spelling is refused: after trimming and lower-casing, a text made only of the characters 0 : . [ ] is a wildcard (for example 0.0.0.0, ::, [::], ::0 or 0). The internal host is not checked against any VPN address, because the server cannot know it: the operator gives a loopback or stack-internal address. BREAKER_SYNC_API_INTERNAL_PORT defaults to 8081 and is a whole number from 1 to 65535, ASCII digits only. BREAKER_SYNC_API_SERVICE_KEY_FILE defaults to a file named service-key next to the database file; a bare database file name puts it in the current folder. An explicit value of BREAKER_SYNC_API_SERVICE_KEY_FILE or of BREAKER_SYNC_API_DB that the file system rejects as a path text (for example one with a NUL character) is refused; the refusal names that variable only and copies neither the text nor the system message.

Collision rule. The start is refused when the internal port equals the public port and either the two hosts are equal after trimming and lower-casing, or the public host is a wildcard (the same test as for the internal host), or both hosts are loopback spellings (127.0.0.1, localhost, ::1 or [::1]). Different ports never collide. The refusal names BREAKER_SYNC_API_INTERNAL_PORT and BREAKER_SYNC_API_PORT and no values.

Key file. On the first start, if the key file does not exist, sync-api makes a key from 32 random bytes, written as 43 characters of base64url without padding. It writes the key to a temporary file in the same folder, created owner-only, then makes the key file a hard link to that temporary file, so the key file appears complete with owner-only mode in one step; the temporary file is then removed. If two starts race, the start whose link fails reads the other start's file. An existing key file is read only if it is a regular file (a symbolic link at the key path is refused and never followed), at most 44 bytes, read through a bounded read of at most 45 bytes, readable and writable by its owner only, and its text is exactly 43 characters of the URL-safe alphabet with at most one trailing newline. A key file that does not meet these rules, a file system with no POSIX permissions, a missing folder and a folder that does not allow links are refusals. Every refusal names the path, never the key text, and the folder is not created. The key text never appears in an exception message, a toString or a log line.

Rotation. Run `server/modules/deploy/scripts/rotate-service-key.sh` on the Docker host. The script is built and tested against a fake docker; it has not been run on a real stack. It refuses to run while the training switch is on, because the training service mounts the same key file, and changes nothing then; it also refuses while a training container is running with the switch off, and changes nothing then. It stops whisper-server and then sync-api, writes a fresh key to a temporary file in the key file's folder, and replaces the key file by rename, so the host key file is never deleted. A deleted host key file is bind-mounted into the compose stack as an empty directory, which the code refuses. The script then changes the whisper environment line to the same key and keeps the env file's owner and group. It starts sync-api with a forced recreate, because a renamed key file is a different file and a plain start would keep the old mount, then starts whisper-server, and checks the stack health the way the install step does. A failure before the rename leaves the current key in place and restarts the stack with it. A failure after the rename makes the script try to put back the env file as it was before the run, byte for byte, then the old key file with its owner and mode, and to restart the stack; if one of those steps itself fails, the script says so and states what the key file and the env line hold, and the stack may be stopped: check it. A signal (hang up, interrupt or terminate) runs the same recovery as a failure at the same point, except after the script has finished the rotation: then the new key stays in place, the script says so and exits 0. A signal after the health check has passed but before the rotation is finished runs the failure recovery instead: the old key and the env line go back, the stack restarts with them, and the script exits 1, although the health check had passed. A failed or interrupted rotation can leave a temporary or backup file in the key file's folder or the env file's folder; it holds key text: check which key the stack uses, from the health check or the whisper environment line, and then delete it by hand. A rerun refuses while a copy of the old key or of the env file is left beside its file, names each copy, and prints the commands that resolve it. A run that succeeds removes its own copies of the old key and of the env file and leaves none; a copy that cannot be removed is named with its full path on stderr, and the run still succeeds. A leftover temporary file never blocks a start, and a start does not remove it. The key text is never printed.

Transport. Breaker serves plain HTTP on both listeners. TLS is the admin's choice through a reverse proxy in front of it (ADR-034).

Start failures. If the internal listener cannot start (for example, its port is taken), the start prints one line, sync-api: the internal listener could not start, closes the database and exits with status 1 before the public listener starts. This has not been run against a taken port: if the engine reports a failed bind only after it has started, the process keeps running without the internal listener, so check that the internal port answers. A key file refusal prints its message, closes the database and exits with status 2. When the public listener stops, the internal listener stops too.

The key reaches whisper-server through the deploy compose file as the environment value BREAKER_WHISPER_SYNC_API_SERVICE_KEY; whisper-server takes it from that setting.

## Owns
Auth (users, roles, agent tokens), sync, updates, retention, store clear, log policy, account deletion across the server parts. Also: serving the model copies of the `breaker_models` volume, read only, with no token and a per-address rate limit (ADR-068 and its Amendment).

## Public Interface
The HTTP surface. `syncApiModule` installs the public routes: `/v1/auth/*`, `/v1/sync`, `/v1/transcriptions` and `/v1/admin/*`. `internalModule` installs the service-key routes `/internal/v1/token/*` on the internal listener, `/internal/v1/pending-sealed` when it is given a pending-sealed store and `/internal/v1/transcription-service` when it is given the transcription-service store (the server main gives it both).
`adminDeleteAccountRoute` installs `POST /v1/admin/delete-account`; `main` mounts it beside `syncApiModule` and starts its sweep.

## Depends On
- server (registered in modules.toml)
- shared_api_contracts (registered in modules.toml)

## Does Not Own
- Transcription (whisper-server)
- UI (web-fe)
- TLS and certificates: Breaker serves plain HTTP; an admin who wants https puts a reverse proxy in front (ADR-034)
- The model copies themselves, their daily upstream check and `manifest.json` (server/modules/model-mirror)

## Test Locations
- Unit (Kotlin/Ktor, ADR-017): `server/modules/sync-api/src/test/kotlin/`. Run: `./gradlew :server:modules:sync-api:test`. The entry point `main` is not covered by unit tests, because it needs a real socket; every function it calls is. New test class `servicecheck/ServiceCheckCancellationTest.kt` calls `serve` directly (it was moved to an internal top-level function in `ServiceCheckRoutes.kt`) and proves cancellation is not answered 503.
- Username vectors: `UsernameVectorData.kt` is the literal copy of `shared/modules/api-contracts/examples/username_vectors.json`; `UsernameVectorsTest.kt` runs every row through `UsernameRules.isValid`, and the python test `tests/unit/shared/api-contracts/test_username_vectors.py` checks that the copy and the json agree.
- Fail closed: `auth/RateLimitStoreDownTest.kt` (with the counter store on a closed database and every other store working, register, salt, login, a wrong reset code, a sync push and the older-rows read each answer the fixed 503 with no Retry-After, no account is made and nothing is stored; with the switch off the routes go on), `auth/RateLimitEnforcePortsTest.kt` and `auth/RateLimitFailureCapPortsTest.kt` (a failed switch read counts as on; a failed address, counter check, peek or count is StoreDown; a cancellation propagates), `auth/RateLimitEnforcementTest.kt` (a closed counter store answers 503), `transcriptions/SyncPushLimitTest.kt` and `transcriptions/OlderRouteLimitTest.kt` (a failed counter answers the fixed 503 and counts and stores nothing; a failed switch read counts as on and the request is counted).
- Setup route: `auth/AuthSetupRouteTest.kt` (the exact answer with and without an account and for the switch absent, on and off; the same bytes for one and for three accounts, and no name; the 61st look of an address and look 1201 of all answer 429 under the name `setup`; a limit or a store that fails answers the fixed 503; a refused look never reaches the account store; the real module applies the limit) and `InternalModuleTest.kt` (404 on the internal listener).
- Login rate limit: `auth/AuthLoginRateLimitTest.kt` (the caps are 20 and 240, the 21st sign-in from one address answers 429 with the fixed body and a bounded wait and counts nothing, a known and an unknown name and a malformed body are counted the same, one address flooding does not stop another, the global backstop, the window roll, the switch off, two forwarded drivers behind a listed proxy get separate buckets while behind an unlisted proxy they share the proxy's, and the real application module applies the limit).
- Sealed rows end to end: `transcriptions/SealedRowsFlowTest.kt` (through the real module: a v0 row before the keys, a v1 push refused above the account before the keys, the keys upload raises key_version to 1, a v1 push replaces the v0 row, a new v0 row is refused lower, a v2 row is refused above, and the pull answers both rows sealed at key_version 1 with no plaintext left).
- Body cap: `AuthBodyLimitTest.kt` sends each of the three open routes a body one byte over 4096 (refused with `413` and the fixed error, nothing stored) and a body of exactly 4096 (not refused), a chunked body with no declared length over the cap (refused), and pins the cap at 4096.
- Session expiry: `TokenStoreSessionExpiryTest.kt` (a new session stores now + 30 days; a session used on day 29 stays valid and moves forward; unused for 30 days is refused, one second earlier is not; an expired session stays refused after a later try; each use pushes the date out; a session with no expiry gets one at its next use; an agent token is not moved by a use), with `TokenStoreResolveTest.kt` (a session used every day still resolves after ten years) and `TokenStoreIssueTest.kt` (the stored expiry).
- Internal token check: `tokens/TokenStorePeekTest.kt` (peek gives resolve's answer for a live session and writes nothing; it refuses expired, revoked, unknown and malformed tokens) `servicecheck/ServiceKeyTest.kt` (a blank, empty or whitespace-only key cannot be built; a missing or blank header, a longer, shorter or different key never matches) and `servicecheck/ServiceCheckRoutesTest.kt` (the key is checked first; every not-live cause gives the same 401; the 200 body; use moves a session expiry and peek does not; an agent token is never moved; neither the key nor the token reaches the output or a body; an oversized token is refused). New test class `servicecheck/ServiceCheckCancellationTest.kt` calls internal top-level `serve` directly and proves cancellation propagates instead of becoming 503.
- Internal listener and key file: `SyncApiConfigInternalTest.kt` (the internal settings and their defaults; the wildcard family refused for the internal host, with and without surrounding spaces; the public wildcard family and the loopback spellings colliding with the internal listener on one port; equal host names colliding; a named public host and a loopback internal host accepted; a NUL character in the database path or the key file path refused with a fresh message), `servicecheck/ServiceKeyFileTest.kt` (a new key with owner-only mode and no newline; the second start returns the same text without rewriting; malformed, too large, group or other readable, and missing-folder refusals name the path and never the key text; keys with underscores or a capital Z accepted; characters just outside the alphabet refused), `servicecheck/ServiceKeyFileLinkTest.kt` (a symbolic link to a good key file, to a file larger than a key and a dangling one are refused as not a regular file, name the path, never hold the key text and create nothing; a directory in the key path is refused; a plain good file still returns its key), `servicecheck/ServiceKeyFileRaceTest.kt` (a start that loses the race returns the winner's text, and a winner readable by its group is refused and its text is never returned; no temporary file is left; a leftover temporary file does not block a start; a failed or unsupported link is refused; the key text is in no refusal message), `servicecheck/ServiceCheckSourceScanTest.kt` (no servicecheck source file prints, writes to a system stream, logs or prints a stack trace; the scan reports each token in a text that holds it), `InternalModuleTest.kt` (the two routes with the right key; 403 for a wrong or missing key; 401 for no token; a GET is not 200; the health, auth and admin paths are 404 on the internal listener, and the public listener answers them, as the controls show) and `PublicModuleHasNoInternalRoutesTest.kt` (the two internal routes are 404 on the public listener, with the internal listener as the control). `main` is not covered by unit tests, because it needs sockets.
- Pending-sealed intake: `db/PendingSealedStoreInsertTest.kt` (a new id is stored with its text and time; a repeated id changes nothing and keeps the first text, also across accounts; a missing account stores nothing; the 100th row is stored and the 101st is refused as full; a duplicate id at 100 is still a duplicate; the cap is per account; a closed database raises; the two limits are 100 and 786,368 and the largest copy fits a sync body, one byte more does not), `servicecheck/PendingSealedIntakeRouteTest.kt` (every status with its whole body: 201, 200 for a repeated id and for another account's id, 404, 409 at the 101st with the 100th still 201, 413 by declared length and by chunked bytes with the exact cap accepted, 413 over `MAX_SEALED_BYTES` with the size logged and exactly `MAX_SEALED_BYTES` stored, 23 bad bodies that are each 400 and store nothing, a wrong or missing key is 403 with the insert never called even on a huge body, a closed database is the fixed 503, a cancelled insert is passed on), `PublicModuleHasNoInternalRoutesTest.kt` (the route is 404 on the public module and on the internal module without a store, and 201 with one) and `SyncApiMainWiringTest.kt` (main builds the store once and passes it in the pinned internal module call), and `PendingSealedOversizeLogWiringTest.kt` (an oversize copy posted through `internalModule` with a real store writes exactly one log record with the account id and the size and no content).
- Transcriptions (BUILT): under `db/`, `SchemaV3MigrationTest.kt` (a fresh database ends at
  version 3 with the transcriptions table and key_version 0 for a new account; an upgrade
  from version 2 keeps the account at key_version 0). Under `transcriptions/`:
  `TranscriptionStoreTest.kt` (a new client id; the same pair as a no-op; the same pair with
  other text as a no-op; a higher key_version as one replaced row; a lower key_version
  refused; an above-account push refused before the row lookup; a new client id below the
  account refused; two accounts with one client id do not touch each other; a replace keeps
  the list place; an account with no rows lists nothing; a push for a missing account
  throws); `TranscriptionConcurrencyTest.kt` (two concurrent pushes of one pair leave one
  row); `SyncRoutesPushTest.kt` (204 for a first and for a repeat push; 413 one byte over
  the cap, with a declared length or chunked, and 204 at the cap; a text holding a slash and
  a text with two padding characters are stored and listed; 400 for each validation failure
  with its fixed message; 409 above the account; 409 for a lower version of a stored client
  id; the largest key_version reaches the account check); `SyncRoutesListTest.kt` (an empty
  list; the row shape with the injected clock time; oldest first; one account never sees
  another account's rows; 503 for a stored time that cannot be formatted;
  renderedPageEqualsPullPageFixture renders the route page and asserts body equals
  PullPageFixture.PAGE exactly);
  `SyncRoutesAuthTest.kt` (401 with no token, an unknown, malformed, revoked or expired
  session token, or a Basic scheme with a live token; 403 for an agent token on both routes;
  401 for a revoked agent token; a session token as the control);
  `SyncRoutesClosedDatabaseTest.kt` (503 with the fixed body on a closed database, on both
  routes); `SyncRoutesTokenStoreClosedTest.kt` (503 with the fixed body when the token store
  is closed, on both routes); `SyncApiModuleRoutesTest.kt` (the public module mounts the
  push and the list); `SyncTimeFormatTest.kt` (the stored time format, the leap day, dropped
  milliseconds). Test-only helpers: `SyncRouteTestSupport.kt` and `TranscriptionFixtures.kt`
  (the fixtures set accounts.key_version by SQL, because the store never does).
- Sign-in hand-off (BUILT): under `db/`, `SchemaV4MigrationTest.kt` (a fresh database ends at the latest version with the sign-in code table, its index, the device name column and both triggers; an upgrade from version 3 keeps every row; the length and key checks of the table; a device name only on a session row). Under `handoff/`: `HandoffStoreStartTest.kt` (a started code and its stored hash; the created and expiry times; the cap of five live codes and which one is displaced; expired rows gone at the next start; an unknown account), `HandoffStoreRedeemTest.kt` (the session and package returned; a second redeem, a wrong secret, an expired code and an unknown code all give the one refusal; a code is dead at its expiry instant), `HandoffStoreRedeemGuardTest.kt` (a device name of 0 or 65 characters is refused before any change), `HandoffConcurrencyTest.kt` (two redeems of one code at once give one session), `HandoffSweepTest.kt` (the boot sweep, the 60-second interval, a failing sweep is swallowed),
`HandoffSweepLogTest.kt` (a failing sweep is logged at WARN with the exception class name only,
never the message, which can carry a path or a key; a cancellation is never swallowed). Under `tokens/`: `HandoffRevokeTest.kt` (ending an account's sessions deletes its codes and no other account's). `ShutdownOrderTest.kt` pins that the sweep stops after the internal engine and before the database closes. Under `auth/`: `AuthHandoffStartRouteTest.kt` (201 with a code; the fixed 401 and 403 bodies; a 400 for each fault of the body; a non-canonical but pattern-valid package is accepted; 413 over 4096 bytes), `AuthHandoffExchangeRouteTest.kt` (the 200 answer with the account's key_version; the device name rules; the one 401 for every refusal; a wrong secret leaves the code live), `AuthHandoffExchangeMoreTest.kt` (two exchanges at once give one session; the device name is stored; a package comes back as the canonical text of the stored bytes; a second account gets the role user; a code used as a Bearer token gets the 401; the issued session token works), `AuthHandoffExchangeCapTest.kt` (the 4096-byte cap, declared and chunked, on both routes), `AuthHandoffBodyShapeTest.kt` (malformed bodies are a 400 on both routes). Test-only helpers: `HandoffFixtures.kt`, `HandoffRouteTestBase.kt`, `HandoffReply.kt`.
- Delete-on-sync: `transcriptions/TranscriptionStoreDeleteOnSyncTest.kt` (the pending row is gone after a stored push, a replaced push, the no-op of a deleted record and an identical retried push; a push refused as above the account or as lower keeps it; a push with no pending row stores as before; another account's row with the same id and the account's other rows stay; a trigger that raises on the delete rolls the push back, at store level and at route level, where `POST /v1/sync` answers the fixed 503 with nothing stored and the pending row kept, and the retry then stores and frees the row).
- Change numbers (BUILT): under `db/`, `SchemaV5MigrationTest.kt` (a fresh database ends at the latest version with the change number columns, the delete flag, the pulled-change column and the unique index, and refuses a negative counter or a delete flag of 2; the unique index refuses a repeated number of one account and accepts it on another; an upgrade from version 4 keeps every row and numbers each account's rows 1 to N in id order). Under `transcriptions/`, `TranscriptionStoreChangeTest.kt` (new client ids take 1, 2, 3 per account, a replace takes the next number, a no-op or a refusal takes none, a push of a deleted row is a no-op), `TranscriptionStoreChangeOrderTest.kt` (the order of refusals; a failed insert after the counter bump rolls the counter back), `TranscriptionStoreChangeConcurrencyTest.kt` (two pushes at once get two different consecutive numbers), `TranscriptionStoreDeleteTest.kt` (delete takes the next number, repeat/unknown takes none, the mark reanimates), `SyncRoutesDeleteRouteTest.kt` (DELETE answers 204/400/401/403/503), `SyncPushBodyResaveTest.kt` (resave parsing), `SyncRoutesPushResaveTest.kt` (resave on the route), `TranscriptionStorePageTest.kt` (the page of the feed: live rows only without since, delete records, the 100-record and size limits, next and more, Gone), `SyncRoutesFeedTest.kt` (the feed routes with the store), `SyncRoutesFeedRouteTest.kt` (the exact page text, the 400, 401, 403, 410 and 503 answers) and `SyncRoutesListTest.kt` (the list answers in the page shape).
- Pulled number and purge of delete records (BUILT): under `tokens/`, `TokenStorePullNumberTest.kt` (a pull
  stores the smaller of since and head, and only for a session of its own account),
  `TokenStorePullFloorTest.kt` (the floor is the lowest stored number of the live user sessions, and none when
  no session is live or one has no number), `TokenStorePullFloorPinTest.kt` (the floor's live rule agrees with
  the login rule for the fixture sessions); under `transcriptions/`, `TranscriptionPurgeRecordsTest.kt` (the
  purge removes delete records at or below the floor, raises purged_through to the highest one removed and
  touches no live row), `TranscriptionStorePullTest.kt` (a pull sets the number and purges in one transaction,
  a Gone pull writes nothing, and a failing purge rolls the number back), `SyncRoutesPullPurgeTest.kt`
  (through the route, a delete record goes once every live session has passed it, and a cursor below the new
  floor answers 410), `SyncRoutesPullGuardTest.kt` (a bad or foreign cursor, a 410, an agent token and a
  failing purge write nothing, and a failing purge answers 503 and leaves the number and the rows unchanged),
  and `SyncApiPullEndToEndTest.kt` (the whole module with real sign-ins: a delete record goes once every
  session has passed it, and an old cursor answers 410 after a lagging session signs out).
- Wrong-password counting and the locked answer (BUILT): under `db/`, `SchemaV6MigrationTest.kt` (a fresh database ends at the latest version with the signin_attempts table and refuses a negative count, a negative lock, a negative last attempt and a name that is upper case, empty or 65 characters long; an upgrade from version 5 keeps every row and adds an empty table). Under `accounts/`, `SigninAttemptStoreTest.kt` (the count, the lock at the fifth wrong try, a try inside a lock, an expired lock, the 15-minute expiry of a partial count and its exact edge, the row cap with its eviction order, and the counting through verify) `SigninAttemptStoreLockTest.kt` (the lock read, the count and the lock at the fifth wrong try, a try inside the lock, and the exact 900000 ms lock length), `AccountStoreLockedTest.kt` (the 6th try is Locked, a right password inside the wait is Locked and touches nothing, a locked unknown name gets the same answer, the count and the clear fail open when the table is gone), `AuthLoginRouteLockedTest.kt` (423 with the fixed body and no Retry-After header, equal for a known and an unknown name, 200 after the wait) and `AccountStoreCountingTest.kt` (an unknown name and a wrong verifier count, a right password clears the row, a malformed name touches no row). The switch (BUILT): `db/SchemaV7MigrationTest.kt` (a fresh database ends at the latest version with an empty server_settings table and refuses an empty key and a 65-character key; an upgrade from version 6 keeps every row), `settings/ServerSettingsStoreTest.kt` (an absent row reads on, only a stored integer 0 reads off, a wide value, a real number, text and empty text read on, the read is live) and `accounts/AccountStoreSwitchTest.kt` (off: no counting, no lock read, a locked name is let in at once and its row is kept; back on: locked again; a failed read of the switch counts as on). The switch route (BUILT): under `admin/`, `AdminWrongPwLimitRouteTest.kt` (401 without a token, with a bad header or with an unknown token, 403 for a plain user and for a non-admin agent token, GET answers the stored state, PUT false and true are read back, the content type is JSON), `AdminWrongPwLimitBodyTest.kt` (every bad body answers 400 with the exact Error body and leaves the switch alone, whitespace is accepted, a repeated member and trailing text are refused) and `AdminWrongPwLimitFlowTest.kt` (through the whole application: the route is wired, five wrong tries lock, turning the limit off lets the name in and keeps its row, turning it on locks it again, with the limit off no row is written). The drop, the hook and the sweep (BUILT): under `accounts/`, `AccountStoreRegisterDropTest.kt` (a locked or partly counted name is clean after its registration, through `register` and through `registerIfOpen`, and signs in at once, capital letters fold, a taken name and every refused registration keep the row, other names are untouched), `AccountStoreRegisterDropAtomicTest.kt` (a forced failure of the drop, through `register` and through `registerIfOpen`, leaves no account and the row as it was, and both work once the failure is removed), `AccountStoreClearAttemptsTest.kt` (a locked account signs in at once after the clear, the name is folded, a malformed name and a name without a row touch nothing, a session issued before the clear still resolves), `SigninAttemptStoreSweepTest.kt` (deleteStale at the edges: exactly 15 minutes kept and one millisecond more deleted, a lock ending exactly now deleted and one millisecond later kept, a live lock kept, the count returned) and `SigninAttemptSweepTest.kt` (a pass at once, a pass after every pause, a failed pass swallowed, a cancellation ends the loop, the interval is five minutes); a source pin in `SyncApiMainWiringTest` keeps `main` launching the attempt sweep.
- Key upload and stored keys (BUILT): under `db/`, `SchemaV8MigrationTest.kt` (a fresh database ends at version 8 with the six key columns, all NULL and key_version 0 on a new account; an upgrade from version 7 keeps the account and a token row and gives NULL key columns; each length check refuses one byte less, one byte more and an empty blob and accepts the exact size; a text value of the right length is refused; the three key columns refuse each partial combination and accept all set and all NULL; rekeyed_at and reset_at refuse minus 1). Under `accounts/`, `AccountStoreKeysTest.kt` (storeKeys returns the new key_version and writes the bytes, a second call is AlreadyKeyed and changes nothing, an unknown id is NoSuchAccount, a preset key_version is raised by one, a second account is untouched, a forced failure with a test-only trigger leaves everything as it was and the call works after the trigger is dropped; keysFor for a keyless, a keyed and an unknown account, with copies of the bytes; KeyBundle refuses a wrong size and prints no value). Under `auth/`, `AuthKeysRouteTestBase.kt` (test-only helper: the byte patterns, the request and the column reader), `AuthKeysRouteTest.kt` (200 with the exact body and the stored bytes; a second call 409 with the exact body; an agent token 403 with the body of POST /v1/sync, also for a malformed or an oversized body; 401 for no token, an unknown, a revoked or a malformed header; a preset key_version raised by one; a second account untouched; JSON content type), `AuthKeysRouteBodyTest.kt` (400 for a wrong decoded length of each member, text that is not base64, url-safe characters, whitespace, a wrong padding, malformed JSON, a missing, extra, duplicate or non-string member; 413 over 4096 bytes and 200 at exactly 4096, declared and chunked; 400 or 413 before 409 for a keyed account), `AuthKeysRouteSafetyTest.kt` (503 with the fixed body on a forced store failure and 200 after the trigger is dropped; no output or answer holds a key; a source scan of the route and the key types, proven on a dirty text) and `AuthLoginRouteKeysTest.kt` (login answers the stored values as standard padded base64, key_version and the instants; a keyless account answers the nulls and 0; two accounts get their own keys; a wrong verifier gets 401 without key text; the nine member names in the documented order). The tests that pin the latest schema version now expect 8: `MigrationsTest.kt`, `SchemaV2MigrationTest.kt`, `SchemaV2Test.kt` and `SchemaV3MigrationTest.kt` to `SchemaV7MigrationTest.kt` (the digit 7 became 8 on 14 lines in 8 files, and two test names were reworded: the test about a fresh file database in `SchemaV2Test.kt` and the first test in `SchemaV7MigrationTest.kt`).
- Password change and the previous-key rule (BUILT): under `accounts/`, `PrevKeyRuleTest.kt` (the rule clears `prev_wrapped_dek` when the account has no stored rows; keeps it while a not-deleted row below the `key_version` remains; clears it after a push that replaces the last old row and after a delete of it; keeps it when one of two old rows is replaced; a deleted old row does not hold it; a keyless account and a second account are untouched). Under `passwordchange/`, `PasswordChangeStoreTestBase.kt` (test-only helper), `PasswordChangeStoreTest.kt` (a change writes every column as sent with `rekeyed_at`; other sessions are revoked while this one and the agent token stay; the account's hand-off codes are deleted and a second account keeps its code; the wrong-password row is cleared; the old verifier stops verifying and the new one verifies), `PasswordChangeStoreRefusalTest.kt` (a revoked, expired, foreign or agent session, or a missing account, is not live; no keys; a wrong `key_version`; a held `prev_wrapped_dek`; the order when two causes apply; nothing is written), `PasswordChangeStoreAtomicTest.kt` (a forced error after the account update and one at the last write leave every table as it was; two changes with one `key_version` leave one request in the columns) and `PasswordChangeRequestTest.kt` (each wrong size is refused with a message that names the field and holds no value; the copies; the fixed printed text). Under `tokens/`, `TokenStoreSessionLiveTest.kt` (the live-session check is true for a live session and false for a revoked, expired, agent or foreign one, and does not move the expiry). Under `transcriptions/`, `SyncTimeFormatInstantTest.kt` (a whole second prints `.000`, milliseconds print three digits, a small remainder is padded, a negative value is refused, `formatStoredAt` is unchanged). Under `auth/`, `AuthChangePasswordRouteTestBase.kt` (test-only helper), `AuthChangePasswordRouteTest.kt` (200 with the exact body and every column; the old verifier no longer logs in and the new one does; sessions, agent token and hand-off codes; the wrong-password row; the body cap, declared and chunked), `AuthChangePasswordRouteBodyTest.kt` (400 for each byte member wrong by one byte with a valid text length, url-safe or unpadded text, KDF values outside the bounds, and each fault of the strict reader), `AuthChangePasswordRouteAuthTest.kt` (403 for an agent token before the body is read; 401 for no, unknown, revoked or expired tokens; 401 "Invalid old verifier" counted; the sixth request locked with 423 even with the right verifier; the 409 causes and their order), `AuthChangePasswordRouteSafetyTest.kt` (503 with the fixed body when the transaction fails, with the old keys, verifier and tokens kept; no output or answer holds a key or a verifier; a source scan of the new files, proven on a dirty text), `AuthKeysRouteExpiryTest.kt` (an expired session gets 401 on `POST /v1/auth/keys`) and `AuthLoginRouteFailureTest.kt` (a forced failure in verify, in keysFor and in issueSession each gets the exact 503 body and no token row, and login works again after the fault is removed; whole-second and millisecond instants print three digits). One existing line changed in `AuthLoginRouteKeysTest.kt` (line 116): the expected `rekeyed_at` text is now `2023-11-14T22:13:20.000Z`, so a whole second prints `.000`.
- Admin reset and reset completion (BUILT): under `db/`, `SchemaV9MigrationTest.kt` (a fresh database has
  `reset_pending`, `reset_codes` and its index; an upgrade from version 8 keeps the
  account and gives `reset_pending` 0; the CHECK constraints on the mark, the hash length and type, and the
  times; one code row per account; the row goes with the account). Under `reset/`, `ResetStoreTestBase.kt`
  (test-only helper), `ResetStoreResetTest.kt` (every effect of a reset, `key_version` kept, `change_seq` plus
  one with `purged_through` equal to it, the hand-off codes deleted, a second reset replaces the code, the
  admin's own tokens die, two accounts, capital letters in the name), `ResetStoreAtomicTest.kt` (a forced
  error on the code insert or on the clear of the wrong-password row leaves every table as it was),
  `ResetStoreCompleteTest.kt` (the effects of a completion, pending only, a used code, the exact expiry
  instant, a locked name, the filler path, two coroutines on one code give one winner),
  `ResetStoreLateTryTest.kt` (a late wrong try after a reset is a plain count that complete clears; a locked
  pending name completes through the store), `ResetSweepTest.kt` (`deleteExpired` at its edges and
  `runHandoffSweep` with a reset store) and `ResetFeedRuleTest.kt` (after a reset the cursor at the old head
  and the cursor 0 are 410, a first page and its `next` are not, the next push is above the floor). Under
  `tokens/`, `TokenStoreRevokeAllOnTest.kt`; under `transcriptions/`, `TranscriptionPurgeTest.kt`; under
  `accounts/`, `AccountStorePendingTest.kt` (verify on a pending account is Rejected and runs one hash; with
  the limit on the try is counted and the lock applies, with the limit off there is no count and no lock;
  `resetPendingOf`; `storeKeys` answers `ResetPending`), `AccountStorePendingCountsTest.kt` (the count, the
  hash cost and the lock of a pending name at store level); under `passwordchange/`,
  `PasswordChangeStorePendingTest.kt` (the pending refusal comes before the no-keys one), `PasswordChangeConvertedCopyTest.kt` (a converted copy stays as a history row under its key version and the previous wrapped key is held; a copy that is not converted is gone after the change and no history row holds its id). Under `admin/`,
  `AdminResetAccountRouteTest.kt` and `AdminResetAccountRouteBodyTest.kt` (401, 403 for a user session and a
  transcribe agent, 200 for an admin session and an admin agent token, 404, 413, 400 shapes, self-reset).
  Under `auth/`, `ResetRouteTestBase.kt` (test-only helper), `AuthCompleteResetRouteTest.kt`,
  `AuthCompleteResetRouteBodyTest.kt`, `AuthCompleteResetRouteIdentityTest.kt` (every failed lookup gives the
  same status and bytes; an agent token is 403 before the body; a session header is ignored and its expiry
  does not move), `AuthCompleteResetRouteSafetyTest.kt` (two completions at once, 503 on a closed database, no
  log line holds the code), `AuthLoginPendingTest.kt` (the limit on and off), `AuthLoginPendingLockTest.kt`
  (the lock of pending names at route level), `AuthKeysPendingTest.kt` (a pending account with a valid body gets
  409 and is not keyed; with a bad body it gets 400, not 409) and `AuthChangePasswordPendingTest.kt` (409 before
  the body and before the old verifier is checked).
- Transcription service configuration route (BUILT): under `admin/`, `AdminTranscriptionServiceRouteTest.kt` (GET and PUT through the real module: 401 with no bearer or a malformed one, 403 for a non-admin session or an agent token without admin scope (a 4097 byte PUT body included), 200 for an agent token with admin scope, 200 reading back the stored name, base URL, enabled flag and whether a key is set, the empty-table answer of 200 with blanks, and 503 on a closed database) and `AdminTranscriptionServiceRemoveTest.kt` (DELETE: 401, 403, 503, the empty shape, a second time too; a row without the mark; a key no header can carry; the key text in no answer) and `AdminTranscriptionServiceBodyTest.kt` (the PUT body rules: a base URL that is not http or https, one carrying a query, userinfo or a bare host, is refused 400; an omitted or null key keeps the stored key on the same server and a string replaces it; a body over 4096 bytes is 413 by declared length and by chunked bytes with no length; the 400 shapes).
- Saved transcription service (BUILT): under `settings/`, `TranscriptionServiceStoreKeyTest.kt` (the key is dropped with a new scheme, host or port and kept for another path), `TranscriptionServiceStoreMarkTest.kt` (a row counts only with the mark of its own server and key) and `ServiceOriginTest.kt` (the compare rule and the mark); under `servicecheck/`, `TranscriptionServiceReadRouteTest.kt` (the internal route: the key is checked first, and a failing read is 503 and never `"saved":false`); under `status/`, `ForwarderStatusTest.kt` and `StatusSpeechEntryTest.kt` (the `speech-service` entry, its reason and how long it is kept).
- Test-service route and probe (BUILT): under `admin/`, `AdminTestServiceRouteTest.kt` (POST through the route with a recording check: 401 with no or a malformed bearer, 403 for a user session, 503 on a closed database, the answer comes from the service in use and no saved setting is read, a body that names an address is ignored, an exception text kept out of the body, a cancellation not answered 200, and a GET on the path not answered 200), `ForwarderStateTest.kt` and `ForwarderStateWordsTest.kt` (the words of `/health/forwarder` and the 8 seconds) and `TranscriptionServiceProbeTest.kt` (the safety rules of `probeServiceBaseUrl` against loopback listeners and fake resolvers: no resolution or connection for a refused URL, one resolution per name, any refused address refuses the whole probe even with loopback listed first, the first address only, the four request header names, status line only with no hold from an endless or a 50 MB body, redirects not followed, the timeouts, cancellation, and the TLS identification and server name).
- Contract: `tests/contract/test_sync_api_contract.py`. Run: `python3 -m unittest discover -s tests/contract -t tests/contract -p test_sync_api_contract.py`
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
- `signin_attempts` and `rate_limit_counters` name an account without a foreign key: the delete removes their rows itself.
  A new table that holds an account id or name needs a cascade or a line in `AccountDeleteStore.delete`.
- Settings: `BREAKER_TRAINING` (`on`; `off` or unset), `BREAKER_SYNC_API_TRAINING_URL`, `BREAKER_SYNC_API_TRAINING_DATA`
  (only the word `never` lets a delete run without training; sync-api still sends one erase call to the training address first, 1 s, no second try: nobody listens or 200 `erased` = go on; anything else, or no usable address = 409 `training_off`, nobody signed out; after a 200 training is asked once more at the end, after silence only a sweep of an unfinished delete asks again; no 200 from a server that listens then = 202 `finishing`). The speech queue's address comes from
  `BREAKER_WHISPER_HEALTH_URL`, which must end in `/health`.
- The database runs with `secure_delete` on, and a delete truncates the write-ahead log. A log that is busy gives 202, and the sweep tries again.
- Copies of the database made before a delete still hold the account.
- The rate-limit counter table is capped at 10,000 rows. When it is full, every row that is not live (its window expired, or it started after the clock reading; global rows excepted) is dropped first; if it is still full, the one oldest row that is not a global row is evicted, so a NEW source address is always counted. A global row (address `*`) is never evicted.
- First account = admin; last admin cannot be deleted/demoted; logs never plaintext (F32).
- Written in Kotlin on the JVM with Ktor, compiled against api-contracts' Kotlin types (ADR-017).
- It runs as a distribution: `./gradlew :server:modules:sync-api:installDist` builds `build/install/sync-api/`, entry `dev.breaker.server.syncapi.SyncApiMainKt`; the deploy images copy that tree.
- This module never wraps or unwraps a key — it only stores and returns
  whatever the client already wrapped. Do not "helpfully" add a server-side
  KDF call here; that is exactly the design ADR-006's amendment moved away
  from.
- `box_pubkey` has no integrity binding in v1 (T26) — this module is the
  only place that can overwrite it, so a write path here is a write path an
  attacker with DB/admin access could also use; treat it with the same care
  as the wrapped-key columns even though it is stored plain. The same is true
  of the pending-sealed store: a write path into it is a forged-transcription
  path, not only a redirect path (T26).
- How `whisper-server` hands a sealed copy to the pending-sealed store: the receiving route
  `POST /internal/v1/pending-sealed` is built here, and whisper-server's forward loop calls it with the sealed
  copies in its outbox (ADR-060). ADR-018's amendment of 2026-10-20 drops the planned whisper-server ->
  sync-api code edge; the transport is the HTTP call of that forward loop.
- `change-password`'s `old_auth_verifier` field is the only thing standing
  between "holds a live session token" and "can replace this account's
  keys" — do not let the Bearer token alone satisfy this endpoint.
- The server-side hash adds no guessing resistance beyond the client's key
  derivation: the verifier is 32 pseudorandom bytes, and the hash is there so
  that a stolen row is not a usable login.
- An unknown username, and a pending account, at login costs one full hash against a fixed decoy
  verifier, the same as a wrong verifier, so login timing does not tell them
  apart. The salt step has no decoy: account existence is already public there.
- No logging binding is on the classpath yet, so Ktor prints a notice about a
  no-op logger in tests.
- `sqlite-jdbc` unpacks a native library into the temporary directory at
  first use, so the container needs a writable one.
- Hashing at 600,000 iterations takes a noticeable fraction of a second per
  register or login. It runs off the database lane.
- The database holds one connection, and every transaction runs on one
  single-lane coroutine dispatcher.
- The token store knows no caller: a route must check the token's `kind` and
  its effective scope itself. Which endpoint takes which token:
  - `POST /v1/auth/keys`, `POST /v1/auth/change-password`, `POST /v1/sync`,
    `GET /v1/transcriptions`, `GET /v1/transcriptions/older`, `GET /v1/sync/pending-sealed` need a session token; an agent token is
    refused.
  - `POST /v1/audio/transcriptions` and `GET /v1/jobs/{id}` accept an agent
    token or a session token.
  - The admin endpoints need role admin for a session token and effective
    scope admin for an agent token.
- A session row ends by expiry (30 days after its last use, ADR-031), logout,
  `change-password`, a reset or the deletion of the account. Rows that are
  revoked or expired for 30 days are deleted by a daily sweep; live session rows and agent token rows are never deleted by it. Tests: `TokenStoreSessionPurgeTest.kt` (the store function and its boundaries), `SessionPurgeSweepTest.kt` (the loop) and `SyncApiMainWiringTest.kt` (the launch pin).
- A revoked row is kept (a soft revoke), so a token id is never reused and revoking twice changes nothing. The id is an AUTOINCREMENT column, so a purged id is not reused either.
- An agent token's label is 1 to 64 characters with no control characters. It
  may repeat for one owner and is stored as typed.
- A token's text carries 256 random bits, so a fast unsalted hash is enough: no
  password-style stretching is needed. No timing-safe comparison is needed
  either, because the database compares one hash to another and the caller
  controls only the text that is hashed.
- The writer opens and closes the archive; `respondBytesWriter` returns before
  its writer has run (Ktor 3.6.0). An archive that is closed around the answer
  (`use`) is closed too early: every download has its headers and 0 bytes.

## Third-Party Dependencies

This is a licence check and an advisory-database lookup, not a source audit.
Licences were read from each artifact's POM on 2026-10-07. Each version is the
newest stable release on Maven Central on 2026-10-07; the read dates and URLs
for the Ktor and coroutines versions are in `gradle/libs.versions.toml`.
Password hashing uses the JDK's `javax.crypto.Mac`, so it adds no
dependency (Bouncy Castle was considered for Argon2id and not used).

| Dependency | Version | Scope | Licence | Security note |
|---|---|---|---|---|
| `io.ktor:ktor-server-core` | 3.6.0 | main | Apache-2.0 | 0 advisories in the OSV database on 2026-10-07. |
| `io.ktor:ktor-server-cio` | 3.6.0 | main | Apache-2.0 | 0 advisories. Pure Kotlin, no native code. |
| `io.ktor:ktor-server-test-host` | 3.6.0 | test | Apache-2.0 | 0 advisories. |
| `org.xerial:sqlite-jdbc` | 3.53.4.0 | main here | Apache-2.0 | 0 advisories. Ships native code. The catalog entry is test-only in the android modules and the runtime driver here. |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | 1.11.0 | main | Apache-2.0 | 0 advisories. |
| `junit:junit` | 4.13.2 | test | EPL-1.0 | 0 advisories. |
| `org.slf4j:slf4j-api` | 2.0.19, transitive via Ktor | main | MIT (the project's licence; its POM has no licence element) | No logging binding is added. |

A control query on the same date for a known-vulnerable library (log4j-core
2.14.1) returned 7 advisories, so the lookup works.
