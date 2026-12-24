# ADR-006: Encryption by default — per-user DEK, password-wrapped

**Status:** accepted, amended 2026-09-30 (client-side key derivation, the
guarantee it actually gives, login, password change and account reset),
amended 2026-10-01 (sync is development-only until Phase 19), amended 2026-10-21 (the sync body format),
amended 2026-11-01 (a device may receive its keys sealed from the website; ADR-035, ADR-036),
update 2026-12-06 proposed (what is built for the record keys; see the end)
**Date:** 2026-09-29

See ADR-018 for agent-token and queued-job results, which cannot go through
this password-gated path at all (an agent token carries no password).

## Context
Multi-user + web FE means transcriptions live on the server. The owner wants
nobody — not even admins or agents with server access — able to read another
user's notes in plaintext.

The first version of this ADR had the *server* generate the DEK and derive
the KEK from the password. That framing was backwards: whatever computes the KEK from a password has to see the password to do it,
so a server that derives the KEK is a server the password reaches. This
amendment moves derivation to the client and states the resulting guarantee
in the honest, weaker form it actually has.

## Decision
**Client-side derivation, split by domain.** At registration the **client**,
from the user's password and a random 16-byte salt, runs **one** Argon2id pass (parameters below), then HKDF-splits that
single output into two independent subkeys using distinct labels:
- `breaker-kek-v1` → the **KEK**, which wraps the DEK and never leaves the
  client.
- `breaker-auth-verifier-v1` → the **auth verifier**, a fixed-length
  pseudorandom value with no path back to the KEK, sent to the server instead
  of the password.

Domain separation is what makes this safe to split: the two labels come out
of the same Argon2id output, but there is no function that recovers the KEK
from the verifier or vice versa. The client uploads {salt, KDF params, KDF
version, auth verifier} at registration — never the password, never the DEK,
never the KEK. The server never generates a DEK, never derives a KEK, and
never receives the password.

**Argon2id parameters (feasible in a browser):** memory 64 MiB, 3
iterations, parallelism 1, 32-byte output, 16-byte random salt. Stored **per
account** together with a KDF version number, so a later account can move to
higher costs at its next password change without breaking accounts still on
v1. **Floor, enforced on both sides:** the server refuses to register an
account, accept a password change, or complete a reset, at `kdf_params` below
64 MiB / 3 iterations / parallelism 1 — a weaker set is simply rejected, not
stored. The
client independently refuses to derive against parameters below that same
floor when a login response hands them back, whatever `kdf_version` they
claim — a client does not trust a server to talk it down to a cheaper KDF.
The limits have a ceiling as well, and the client checks all of them before it
derives anything: memory 64 to 256 MiB, iterations 3 to 10, parallelism 1 to 4,
output length exactly 32 bytes, whatever `kdf_version` is claimed — login hands
the stored parameters back to the phone, so a buggy or hostile value must not
make every login try to allocate it. The server refuses a kdf_version other than
1 and kdf_params outside the same memory, iteration and parallelism bounds on
register, change-password and complete-reset. The client refuses a
`kdf_version` other than 1 after the range checks; the output length is fixed at
32 bytes by kdf_version 1 and is not sent.
**Password rule:** the client refuses a password under 12 characters and
warns further on common/weak ones; this is a client-side nudge, not a
guarantee (see Reasons).

**Exact bytes, so every client agrees.** Before the password is turned into
bytes it is normalised to Unicode NFC and then encoded as UTF-8
(`java.text.Normalizer.Form.NFC` on Android, `String.prototype.normalize('NFC')`
in the browser), with no case folding, no trimming and nothing else: the same
password can arrive composed or decomposed from different keyboards, and the
user must still be able to log in. The HKDF step is HKDF-SHA256 Extract with an
empty salt (RFC 5869 treats it as 32 zero bytes) over the 32-byte Argon2id
output, then Expand with `info` set to the ASCII bytes of the label and length
32; Android and the web FE both do exactly this. The KEK (an AES-256 key) and
the auth verifier are therefore each exactly 32 bytes: the client sends exactly
32 verifier bytes and the server refuses any other length before hashing. How
those bytes are written on the wire (base64 or hex) is decided in api-contracts,
not here.

**Login is two steps, with no decoy:**
1. The client asks for the account's `{salt, kdf_params, kdf_version}`
   (`POST /v1/auth/salt`). An unknown username gets an honest "no such
   account" response — the same thing registration already tells someone
   choosing a name. This repo's scope decision (docs/01 "Out of scope", docs/05
   "Deferred / out of scope") puts auth hardening out of scope for v1; neither
   list names account enumeration by that term, but this repo reads
   "auth hardening" as covering it too — the VPN perimeter is the
   auth layer for now, so account existence is not worth hiding behind it. A
   decoy salt would only pretend otherwise, so none is used.
2. The client re-derives the same Argon2id output locally and HKDF-splits it
   again, sends only the auth verifier (`POST /v1/auth/login`), and the
   server checks it against a server-side hash of the verifier (any standard
   password hash — Argon2id again is fine; this is a second, server-chosen
   salt/hash layered on top of the verifier, not a substitute for the
   client-side KDF). On success the server returns a token plus the account's
   wrapped keys: `{wrapped_dek, wrapped_box_privkey, box_pubkey}` (ADR-018) —
   `null` for an account that has none yet. The client unwraps the DEK
   locally with the KEK and encrypts/decrypts transcriptions with
   AES-256-GCM. Search is client-side as a consequence.

**First-login key bootstrap (phase order):** the Argon2id/HKDF split
above is what ships with auth in **Phase 11**, so the password never leaves
the device from the very first login this app supports. Phase 11's register
and login bodies carry exactly the fields listed above — nothing that doesn't
exist yet. **DEK generation, AES-256-GCM, and the ADR-018 box keypair ship in
Phase 19.** Whenever a client logs into an account that has no wrapped keys —
whether that account predates Phase 19 or was just created — it generates the
DEK, wraps it with the KEK it just derived, generates the box keypair, wraps
the box private key with the (now-unwrapped) DEK — not the KEK — and uploads
all of it once (`POST /v1/auth/keys`, accepted only while the account has no
keys yet). One mechanism covers both "an old account's first login after
Phase 19 ships" and "a brand-new account's very first login" — there is no
separate key-bootstrap path to get wrong.

That covers the account's *keys*. Its *data* needs a separate, real
migration: sync ships in Phase 11, four phases before the DEK exists in
Phase 19, so every transcription a Phase-11–18 account pushed sat on the
server as **plaintext** the whole time — "the server stores no plaintext"
(below) was not true for those accounts until this bootstrap runs. (Amended
2026-10-01: sync is development-only until Phase 19 — no release build turns
it on and no real user's data is synced before encryption by default ships —
so this window only ever holds development data; see
`docs/04-build-order.md`, "Gates and releases".) That
migration, and every later re-key (below), both need a record replaced, not
merely re-sent, which is why every synced transcription now carries a
**`key_version`**: `0` means plaintext (a row pushed in Phases 11–18, before
the account had a DEK at all); otherwise it is the account's DEK generation —
set or checked only by the server: accepting a first-login bootstrap
(`POST /v1/auth/keys`) sets it to the account's previous value + 1 (`0` → `1`
for an account's first bootstrap), and every accepted re-key advances it by
exactly one. It never goes backwards: a reset (ADR-018) deletes the account's
keys, records and pending-sealed rows but keeps this counter, so the bootstrap
after a reset sets previous + 1, and a stale pre-reset device's pushes at an
old version are refused as below. The server stores the account's current
`key_version` alongside its wrapped keys and returns it at login. `POST /v1/sync` dedupes on the **pair**
(`client_id`, `key_version`), not on `client_id` alone: the same pair is a
no-op (retries stay idempotent, N12); the same `client_id` at a **higher**
`key_version` is an atomic replace — the server swaps the stored copy for the
new one and deletes the old copy in the same transaction, only once the
replacement has actually landed; the same `client_id` at a **lower**
`key_version` is refused (409), so a stale client can't roll a record back;
and a **new** `client_id` below the account's current `key_version` is also
refused. `GET /v1/transcriptions` returns each record's `key_version`, so a
client can tell which of its own rows still need replacing — an interrupted
migration or re-key simply picks up where it left off at the next login,
until none remain. The same first-login bootstrap that uploads the new keys
pulls that account's own existing rows this way: it encrypts each one under
the freshly generated DEK and replaces it at `key_version` 1 through this
same atomic-replace path (not a second, unrelated push of the same id — see
`server/modules/sync-api/AGENTS.md`). A Phase-19-or-later client that skips
this step would otherwise pull rows it has no way to AES-GCM-decrypt.

**Password change re-keys, every time (the user knows the old password):**
there is no lighter-weight "just re-wrap the same DEK" path any more, and no
special case for "the first change after a reset" — every password change,
including that one, runs the same flow:
0. if an earlier re-key is still unfinished (login returned `prev_wrapped_dek`),
   the client finishes it first (step 3 below). `change-password` is refused
   (409) while `prev_wrapped_dek` is held, because a second change would
   overwrite the only copy of the older DEK and strand the records still
   under it. Then the client converts every pending sealed record it can see under the
   **current** keys (`GET /v1/sync/pending-sealed`, ADR-018), so nothing is
   left sealed to a box public key that is about to be replaced;
1. it generates a **new** DEK and a **new** X25519 box keypair, wraps the new
   DEK with the newly derived KEK, and wraps the new box private key with the
   new DEK (the same pairing the first-login bootstrap uses);
2. it calls `change-password`, authenticated as now by the **old**
   `auth_verifier` in the body (a live session token is never enough by
   itself — see below) — the body now always carries the new salt/KDF
   params/version, the new auth verifier, the new wrapped DEK, the new
   wrapped box private key, the new box public key, `new_key_version =`
   the account's current `key_version` **+ 1**, and **`prev_wrapped_dek`**:
   the OLD DEK wrapped with the NEW DEK, so the re-key in step 3 can still
   read the records it has not reached yet after the old keys are gone. The
   server swaps the stored
   keys, advances the account's current `key_version`, records
   **`rekeyed_at`**, revokes every other outstanding **user session token**
   (agent tokens are a separate credential, ADR-009, and are not touched —
   revoking one is a distinct admin action), and deletes any pending-sealed
   rows still sealed to the box public key this call just replaced;
3. the client re-encrypts every one of the account's own records still below
   the new `key_version` and replaces each one through the same atomic-replace
   path above, and re-encrypts its own not-yet-synced local queue under the
   new DEK before pushing it (a queued item still under the old DEK would be
   refused as a new record below the current version). This resumes at the next login if it is interrupted: login
   returns `prev_wrapped_dek` for as long as any record sits below the current
   `key_version`, the client unwraps it with the new DEK and finishes the job,
   and the server deletes `prev_wrapped_dek` once no such record is left, whether
   the last one was replaced or deleted (a user's delete, F33, or the
   retention purge, F28). Only
   the holder of the new password can unwrap it, so it gives no one else the
   old DEK.

The server keeps `reset_at` (below) and adds `rekeyed_at`; the app and the web
FE show "this account was reset on \<date\>" when `reset_at` is new to that device, and
"keys last changed on \<date\>" when `rekeyed_at` is new — each clause on its own, so a routine
password change never re-announces an old reset.
**The honest guarantee, stated plainly:** after a password change, whoever
knew the previous password or held the previous DEK can no longer read
anything stored after the change, or any record the re-key has already
replaced — copies they already took stay readable to them, and a record not
yet replaced stays under the old DEK until the re-key reaches it (normally at
once; at the next login if interrupted). **The cost, stated plainly:** every
password change re-encrypts all of the account's stored transcriptions; they
are text, and the 3-month retention bounds how many of them there ever are.

**Admin / agent-scoped reset (the user does not know the old
password):** see ADR-018's Decision for the full flow and its honesty
requirements; in short, the server can only wipe the account's keys and data
and issue a one-time code — whoever completes the reset with that code
chooses the new password and generates a fresh DEK and box keypair on their
own device, the same first-login bootstrap a brand-new account runs. The
admin does not set the password in the normal flow, but nothing about the
code stops the admin from being the one who completes the reset instead of
the user; ADR-018 states that risk honestly rather than claiming it away.
Because password change now re-keys unconditionally (above), the mitigation
needs no reset-specific case to detect: the account's very next password
change — by the legitimate user regaining control, or by anyone else — rotates
the DEK and box keypair the same way every other password change does.

## Reasons
- **The honest guarantee, stated once, in full — Android:** the server
  stores no plaintext and never receives the password or the KEK. But
  whoever obtains the stored verifier hash or a wrapped DEK — a database or
  backup breach, a log line — can test password guesses **offline**, at one
  Argon2id run per guess, exactly as fast as the account's stored KDF
  parameters allow. So the real protection is **the password's strength
  times the Argon2id cost**, nothing stronger. This replaces every earlier
  claim that the server "cannot decrypt under any account", that a fact
  reaching the server is "literally" insufficient to derive the KEK, or that
  nothing in a request body or log can ever yield a key — all of those were
  false the moment a real password is guessable, and this repo does not ship
  rate limiting or account-enumeration defenses to make guessing costly
  (auth hardening is explicitly out of scope, except the sign-in limit of ADR-036; docs/01, docs/05). Domain
  separation (the two HKDF labels) is still real and still worth having: it
  is what stops the *auth verifier itself*, sent on every login, from being
  usable to derive the KEK directly — but it does not defend against an
  attacker who can just try the password against Argon2id and re-derive both
  values, because that is exactly what a legitimate login does too. This
  guarantee holds for the Android app because its key-handling code ships
  inside a **signed APK the user already installed** — the server has no way
  to change what that code does on a given device without the user fetching
  a new signed build.
- **The same guarantee does NOT hold for the web FE, and this ADR is not
  honest if it implies otherwise.** A web-FE user's browser downloads its
  Argon2id/HKDF/AES-GCM JavaScript from the same server every time it loads
  the login page (`server/modules/web-fe`) — there is no signed artifact
  pinning that code the way there is on Android. Whoever controls the
  server, or anything with write access to the web-fe container's files, can
  serve JavaScript that reads the password (or the KEK, or the unwrapped DEK)
  out of the page and sends it home, at the user's very next browser login.
  That is not offline guessing against a stored hash — it is direct capture,
  with no Argon2id cost paid and no guessing involved, because the served
  code IS the thing computing the KEK from the password. The three
  properties above (ciphertext-only storage, no usable key reaching the
  server over the wire, offline-guessing-only for a passive database reader)
  are real and worth having, but for a web-FE login they hold only as long as
  the server is not, itself, the attacker. This is the same trust boundary
  ADR-018 draws for the sealed box ("not a defense against whoever controls
  the running server") — ADR-006 draws it here for the password and the KEK.
- Stronger than "server sends the key" regardless, and unconditionally true
  for a **passive** reader of the server (an admin browsing rows, an agent
  with read-only server access, a snapshot of the database with no cracking
  attempt and no ability to change what the web FE serves): ciphertext only,
  no password guessing and no served-code capture involved.
- One Argon2id run derives both subkeys; there is no separate "derive the KEK
  alone" function, so nothing that computes the auth verifier without the
  password can also produce the KEK.
- **The raw auth verifier is itself a login credential, not just
  guessing-bait.** Anyone who obtains it in the clear — not hashed, the value
  actually sent on the wire — can log in as the user outright: no guessing,
  no Argon2id cost, immediate access to a session token and the account's
  wrapped keys and ciphertext. Holding it also lets them call
  `change-password` (the current design authenticates that endpoint with the
  live verifier), so they can install a verifier and a DEK wrapping of their
  own choosing and lock the real user out. None of this decrypts a single
  transcription without also breaking Argon2id — the verifier's domain
  separation from the KEK holds — but "can only guess offline" is not the
  right honesty statement for a **raw, unhashed** verifier exposure; it is
  the right statement only for the **stored hash of it**.

## Consequences
Rules in: client-side crypto on Android + web FE (`android/modules/crypto`),
shared Argon2id/HKDF parameters + test vectors across both, server- and
client-side enforcement of the 64 MiB / 3 / 1 KDF floor on register, change-
password AND complete-reset, `POST /v1/auth/salt` (no decoy), `POST
/v1/auth/keys` (first-login bootstrap, plus the plaintext → ciphertext data
migration for any account that synced transcriptions in Phases 11–18, both
landing through `POST /v1/sync`'s `key_version`-aware replace), `POST
/v1/auth/change-password` (re-proven by `old_auth_verifier` in the body,
re-keys — replaces the DEK and box keypair and advances `key_version` — on
every call, revokes other user session tokens), the `key_version` field on
every synced record and the atomic-replace path it drives, type-to-confirm on
destructive actions. The Argon2id/HKDF derivation is its own
core port, `core.KeyDerivation` (one `deriveKeys` call that returns both
values, implemented by `android/modules/crypto`); `core.CryptoService` has five operations: `openSignInPackage` is new in the sign-in slice, and `unwrapDek` (the key-encryption
key replaces the password) and `encrypt` and `decrypt` (associated data added as bytes) changed; `toEncryptedText` is unchanged. Only the DEK generation/wrap and box-keypair
operations are still to come, when Phase 19 builds them (see the 2026-11-01 amendment below, and
`android/modules/crypto/AGENTS.md`). The `android/modules/crypto` module
implements Argon2id and HKDF-SHA256 with Bouncy Castle `bcprov-jdk18on:1.86`;
its Gradle dependency-verification entry is narrow by design and verifies only
`org.bouncycastle` (full verification-metadata comes later).

Rules out: server-side search; a decoy salt response; citing queue rate
limits (T18) as a defense for auth endpoints, which are unauthenticated and
which T18 was never about; any claim that this scheme resists an attacker who
already has the stored verifier hash or wrapped DEK and can spend compute
guessing passwords against it; any claim that the served-JS trust model for
the web FE matches the signed-APK trust model for Android; a server or
client accepting KDF parameters below the stated floor; a live session token
alone authorizing a password change.

## Amendment 2026-10-21: the sync body format

### Binding now (development-only, Phases 11-18)

- **R1 body, every key_version.** The body that sync carries is one UTF-8 JSON object with the keys v, text, source, model, duration_ms and created_at, in that order. v is 1, source is local or server, and created_at is the UTC time the transcription was made, to the millisecond. audio_path is never synced. A reader refuses an unknown v. The rules are in the /v1/sync operation of openapi.yaml.
- **R2, key_version 0.** The `encrypted` field is the standard padded base64, with no line wrap, of the R1 body. No cryptography is applied. This is the plaintext of Phases 11-18 in the sense of the 2026-10-01 amendment above: development-only until Phase 19. key_version 1 or higher is the Phase 19 form and is not built.
- **R4, client id.** A client id is a lowercase canonical UUID. The pattern is in openapi.yaml. sync-api enforces it when its sync routes are built.
- **R5, stored time.** TranscriptionRecord.created_at is renamed stored_at: it is when the server stored the row. The created_at inside the R1 body is when the transcription was made.
- **R7, tombstones.** Deletes and tombstones are not in the R1 body. A pulled delete is a flag on the row in the same change feed as the rows, as ADR-035 decides (decided and not built). A delete is pushed by the DELETE route (ADR-035, built on the server).

### Planned for Phase 19, built in part

- P1 Framing for key_version 1 or higher: standard base64 of nonce (12 bytes), then ciphertext, then tag (16 bytes), under AES-256-GCM with the DEK; at least 28 decoded bytes. **Built in full:** the shared `RecordFrame` (api-contracts) joins the three parts into the one standard padded base64 string, splits it with the strict base64 reader, and refuses fewer than 28 decoded bytes.
- P2 AAD is the UTF-8 bytes of client_id, a newline, and the decimal key_version. Decryption uses the row's returned key_version and the DEK of that version, so the server cannot move a body to another record or version. Here client_id is the per-record id, one per transcription; the account is a separate column, account_id. **Built in full:** `RecordFrame.aad` builds the associated data bytes, and the crypto module's `RecordKeysImpl`, the implementation of the core `RecordKeys` port, chooses the data key by the row's key_version. The phone holds one key set (the `CredentialVault` stores the data key, the box private key and their key_version), so only a row at the stored key_version opens. A row at an older key_version, left after a password change, is not opened on the phone: the sync module counts it unreadable or unconvertible and it stays on the server. Keeping the previous data key at rest is decided above (`prev_wrapped_dek`) and not built.
- P3 Interface change, built in the sign-in slice: core CryptoService encrypt and decrypt changed, each now takes an AAD parameter as bytes. The Consequences above said CryptoService would gain only DEK and box operations; this changed that.
- P4 Nonces come only from a CSPRNG, with no caller-supplied nonce outside test vectors. Budget of 2^32 random nonces per DEK (NIST SP 800-38D, section 8.3; p ~ n²/2⁹⁷). In JCA, updateAAD is called before doFinal. **Built:** nonces come only from a CSPRNG inside the service and never from the caller, and updateAAD is called before doFinal; the budget of 2^32 random nonces per DEK is documented as a limit (not counted). **Per-user volume assumption:** 3-month retention bounds an account to a few thousand rows; at 1,000 transcriptions/month (high estimate), ~36,000 encryptions over 3 years — well below 2^32 ≈ 4.3 billion. A password change re-keys and generates a fresh DEK, resetting the budget. The limit is a design boundary, not a practical concern.
- P5 The sealed plaintext of an agent-token result is an R1 body with source server. Unseal refuses any other source (ADR-018). **Built:** whisper-server builds that body with the shared `SyncBodyCodec` and seals it, and the phone's crypto module and the website page each read it with a strict reader before they encrypt it again.
- P6 Vectors come from an independent oracle: published known-answer tests and independently generated framing vectors. Negatives include a wrong client_id, a wrong version, a flipped tag and 27 bytes. **Built:** a published AES-GCM test case, framing vectors from an independent library, sealed-box vectors made with libsodium, and the negatives that item names.
- P7 What the server learns, stated plainly: client_id, key_version, stored_at, ciphertext length (no padding), push count and timing, and sealed-box sizes. It does not learn the text or the other metadata. **Stated as a fact.**

Update 2026-12-23: the body of the sealed copy has v 1, the text of the result, source server, the constant model `server`, the service's duration rounded to milliseconds (else the end of the last segment, else 0) and, as created_at, the time the job enters the queue; half a surrogate pair in the text becomes U+FFFD, and a body over 524,288 bytes gets no copy. Known limit: a job that waits or runs while the password changes gives the owner a copy that opens for nobody, and a copy that arrives while the change runs is deleted by the change and is not counted; the agent gets its answer all the same.

## Amendment 2026-11-01: a device may receive its keys sealed from the website (ADR-035, ADR-036)

Under the text above, a device that signs in derives the KEK itself, from the password it was typed on that device. A device that never sees the password cannot unwrap the DEK. ADR-035 (point 6) lets a new device receive the account's keys from the website sign-in instead. The website page derives the KEK in the browser (the web path described above), unwraps the account's keys and seals them to a fresh key pair that the app made for that one sign-in. The app opens the sealed package with its private key. ADR-036 decides the hand-off.

What this amendment keeps:

- The password still never reaches the server or the app in this path. The website page derives the KEK, as the web path already does, and the trust boundary of the web path applies to it.
- The server stores and returns the sealed package. It never holds a key that opens it.
- A device's own password sign-in still derives the KEK on the device. The sealed route is an addition, not a replacement.

What this amendment changes:

- A device may hold the account's keys without having derived the KEK itself. For that device, the trust in the key derivation is the website page's, not the device's.
- The wrong-password limit in ADR-036 is the first limit on the sign-in path. The statements above that this repo ships no rate limiting describe the code before ADR-036 is built.

Built so far, and what is not. The interface change planned above is built, once: `unwrapDek` takes the KEK, and the caller derives the KEK (the form that took a password is gone); a second operation, `openSignInPackage(sealedPackage, signInPrivateKey)`, opens the sign-in package with the sign-in private key and returns the account keys; `encrypt` and `decrypt` take the AAD as bytes.

Of the other planned items above: the framing for key_version 1 or higher is built in full as the shared `RecordFrame` (api-contracts), which joins the three parts into the one standard padded base64 string, splits it with the strict base64 reader, and refuses fewer than 28 decoded bytes. The AAD is built in full: `RecordFrame.aad` builds the associated data bytes, and `RecordKeysImpl` chooses the data key by the row's key_version. The nonce rule is built: nonces come only from a CSPRNG inside the service and never from the caller, and updateAAD is called before doFinal; the budget of 2^32 random nonces per DEK is documented as a limit (not counted). **Per-user volume assumption:** 3-month retention bounds an account to a few thousand rows; at 1,000 transcriptions/month (high estimate), ~36,000 encryptions over 3 years — well below 2^32 ≈ 4.3 billion. A password change re-keys and generates a fresh DEK, resetting the budget. The limit is a design boundary, not a practical concern. The vectors are built: a published AES-GCM test case, framing vectors from an independent library, sealed-box vectors made with libsodium, and the negatives that item names (a wrong client_id, a wrong version, a flipped tag and 27 bytes, tested as a nonce of 12 bytes with a tag of 15 bytes, and a nonce of 11 bytes with a tag of 16 bytes). The rule for the sealed plaintext of an agent-token result (P5) is built; the statement of what the server learns only states a fact.

The opening side of the sign-in package is built. The package is an anonymous sealed box, the construction ADR-018 fixes (libsodium `crypto_box_seal`). It is opened with Bouncy Castle and one short hand-written HSalsa20, with no new dependency. The tag is checked in constant time before any plaintext byte is used, and every failure is one plain refusal with no partial result. The encoding of the keys inside the package is ruled and built: exactly 65 bytes, the byte 1, then the 32-byte DEK, then the 32-byte X25519 box private key. It is refused unless the length is exactly 65 and the first byte is 1, and there is no key_version inside. The wrapped DEK that `unwrapDek` opens has one byte form too: 60 raw bytes, the 12-byte nonce, the 32 encrypted key bytes and the 16-byte tag, AES-256-GCM under the KEK with empty AAD, so that the website page builds the same bytes. How those bytes are written on the wire is not decided here.

The website page has its own AES-GCM layer, built in the web-fe module and used by the sign-in page (the page script `signin.js` imports `aesgcm.js`). It seals and opens with the vendored @noble/ciphers 2.4.0 AES-256-GCM: a fresh CSPRNG nonce per message, and a running plaintext total per cipher object strictly below 64 GiB. These guards live inside one page load; the limit across page loads (2 to the power 32 random nonces per data key, set out above) stays documented as a limit.

Still decided, not built: sealing a package on the phone (the website page does that, and the phone never seals). Built: generating the DEK and the box key pair; wrapping a new DEK and wrapping the box private key, and unwrapping the box private key from its own wrapped form; the first-login key bootstrap, the re-key on every password change, the plaintext to ciphertext data migration and the `key_version` handling in sync, all described above (see the module cards for what each one covers). The phone-side sealing stays decided, not built until its own code lands.

Update 2026-11-11: two associated-data strings are fixed for the wrapped keys. The box private key is
wrapped under the data key with the associated data `breaker-box-privkey-v1`, and the previous data key
(`prev_wrapped_dek`) is wrapped under the new data key with the label `breaker-prev-dek-v2`, a newline
byte (0x0A) and the version of the previous key as ASCII decimal digits (the slot version: the new key
version minus one). Each is the ASCII bytes of the text. Each wrap is 60 raw bytes (nonce 12, ciphertext
32, tag 16), AES-256-GCM, with the nonce from a CSPRNG only. The data key wrapped under the
key-encryption key keeps the empty associated data stated above. Both blobs sit under the same key and
have the same size, so without the two strings a blob in the wrong slot would open without error; the
version digits do the same for a previous-key blob made for another key version. The strings are in the
shared vector table as `aad_hex`. This relies on the server raising the key version by exactly one at a
password change (`PasswordChangeStore.kt:122`); if that rule is ever relaxed, the binding must be
revisited. A previous-key blob made under the old fixed label `breaker-prev-dek-v1` is refused, with no
fallback opener.
The unsealing of agent-token results (P5) now reads the sealed plaintext with one strict R1 reader of the
shared contract, so the crypto module has a module edge to the shared api-contracts module (an interface
change, authorized on 2026-11-11). The reader checks the key order and refuses any source but server before
the plaintext is re-encrypted. Built.

## Update 2026-12-06: the record keys port is built (status: proposed)

**Status of this update:** proposed. It records what the code now does and corrects lines above that no
longer match the code; it changes no decision.

- P1 framing is built in full. The shared `RecordFrame` (api-contracts) joins the three parts into the one
  standard padded base64 string, splits it with the strict base64 reader, and refuses fewer than 28 decoded
  bytes. The amendment above calls the join and the 28-byte floor "decided, not built"; that is no longer so.
- P2 is built in full. `RecordFrame.aad` builds the associated data bytes, and the crypto module's
  `RecordKeysImpl`, the implementation of the core `RecordKeys` port, chooses the data key by the row's
  key_version. The phone holds one key set (the `CredentialVault` stores the data key, the box private key
  and their key_version), so only a row at the stored key_version opens. A row at an older key_version,
  left after a password change, is not opened on the phone: the sync module counts it unreadable or
  unconvertible and it stays on the server. Keeping the previous data key at rest is decided above
  (`prev_wrapped_dek`) and not built.
- Generating the data key and the box key pair, wrapping and unwrapping them, and the account's first-login
  key bootstrap are built (crypto `AccountKeyServiceImpl`, the app's login), although "Still decided, not
  built" above still lists them.
- Not changed by this update: sync still pushes key_version 0 until the app hands the port to the sync
  module, and nothing is released before Phase 19. The nonce budget of P4 is documented as a limit (not counted).

Update 2026-12-23: step 0 is built on the phone (with sync on or off) and on the website. Right before `change-password` the client converts every waiting pending-sealed record. A fault that can pass (an unreadable list, no network, a server failure, broken crypto) stops the change. A record that can never be saved (it does not open with the current key, its body has the wrong form or is too large, its list entry is malformed, or its upload is refused with 400 or 413) is counted, and the client names the number and asks before the change request is sent; leaving it sends no request. It runs in a release build too.

Update 2026-12-23: the website finishes an unfinished re-key at sign-in. A record that cannot be opened is counted and can be deleted. A record that opens and that the server refuses is counted, named and tried again at the next sign-in; neither one stops the sign-in. A record that cannot be sent, or a list that cannot be read, stops it.

Update 2026-12-23: the phone keeps the previous data key. A password change stores it in the previous-key slot in the same write as the new keys, and the re-key finish seals the older records again after the change, after a sign-in and at app start, with sync on or off, so a release build sends those re-sealed records too. A row at the previous key version is not opened on the phone before it is sealed again. The previous key is dropped when no record needs it and the store holds the same keys. This applies to what P2 and the 2026-10-01 amendment say about the phone.

Update 2026-12-24: the project owner signed off Phase 19, so sync is on in every build. The sentences above that call sync development-only describe the time before. A push at key_version 0 is still accepted by the server while an account has no keys; the app and the website never send one.
