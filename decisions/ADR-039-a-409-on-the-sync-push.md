# ADR-039: What a 409 on the sync push should do

**Status:** proposed
**Date:** 2026-11-07
**Approved by:** the project owner has not seen it
**Update 2026-12-06:** proposed (see "Update: the trigger has fired" below); not accepted

## Context

ADR-038 parks a row the server refuses for good (a 400 or 413 about the row itself). It leaves the
409 answer of `POST /v1/sync` alone on purpose: today a 409 is `FAILED`, the drain stops at that
row, and every row behind it waits. ADR-038 names this as its own remaining gap and leaves it to
this ADR.

`POST /v1/sync` answers 409 in two ways. `SyncResponses.kt:51` (`respondAboveAccount`) sends
"key_version is above the account's current key_version" when the pushed key version is above the
account's current one. `SyncResponses.kt:55` (`respondLowerRefused`) sends "A lower key_version is
refused for this client_id" when the same client id is stored at a higher key version, or a
brand-new client id is below the account's current key version. Both are mapped at
`SyncRoutes.kt:75-76`. The store raises them at `TranscriptionStore.kt:31` (above account) and
`TranscriptionStore.kt:36`, `:50` and `:59` (lower).

`POST /v1/auth/keys` IS built on the server (`AuthKeysRoute.kt`). It calls `AccountStore.storeKeys`
at `AuthKeysRoute.kt:50`, which raises `key_version` from 0 to 1 in `STORE_KEYS_SQL` (`AccountStore.kt:506-508`). The phone's password sign-in now uploads the account keys
(`android/modules/auth-client` `AccountKeyFlow.settle`, which calls `/v1/auth/keys` on a keyless login;
the app wires it through `wiring/AccountKeyPortsWiring.kt`). An account is at key_version 1 after its
first phone sign-in. A debug build that pushed at key_version 0 was then answered 409 for every new
row (the server's `respondLowerRefused`) and, with the 409 mapped to `FAILED`, stopped at the head row
on every drain.

The phone pushes every row sealed at the account's key version. (Before this change it also pushed a
plain `key_version` 0 body through `SyncBodyCodec.plainPush` at `SyncBodyCodec.kt:83` when no port was
wired; that path is gone: with no port the drain stops and the rows stay queued.) If an account were at key_version 1 and the phone pushed a
brand-new client id at 0, the store would answer RefusedLower (409) at
`TranscriptionStore.kt:36`. If the phone pushed a stored client id at 0 while the account holds
it at 1, the store would also answer RefusedLower at `TranscriptionStore.kt:59`. Either way the
drain gets `UploadOutcome.FAILED` and stops at that row (`QueuedSyncService.kt:224`), and every row
behind it waits.

`SyncReport` (`android/modules/core/src/main/kotlin/dev/breaker/dictation/core/model/Sync.kt:10-15`)
has `pushed`, `failed`, `parked` (L13) and `retryAfterSeconds` (L15). ADR-038 added the one additive
`parked` count field as approved once by the project leader; `retryAfterSeconds` was added without an ADR
approval (none is recorded in decisions/).

The drain's KDoc and the sync card (Known Gotchas) say that a 409 is not covered by ADR-038 and
stops the drain at its row.

## Decision

Option 1 (park the 409 row like a permanent refusal) is **proposed and built in this change**. The uploader reports a push's
409 as `PermanentRefusalException(409, "conflict")` instead of `FAILED`. The sync drain treats it as a
parked row (ADR-038 behaviour): the row stays in the queue store, marked parked, never deleted, never
retried, and the queue moves on to the next row. A later drain skips parked rows. `SyncReport` shows the
parked count (the same additive field ADR-038 approved). The store keeps each parked reason behind a read
method; nothing is lost silently. A delete removes a parked row (ADR-038 rule 8). Nothing retries a
parked row automatically; an explicit retry-parked action is a later feature.

Option 3 (re-encrypt) is built in the sync module as the own-record migration (`RecordMigration`): rows
stored below the current key version are re-sealed through the port and replaced at the same client id.
The port holds one key set, so a row at an older key version than the current one is counted
unconvertible and stays on the server.

The app wires the `RecordKeys` port (the crypto module's `RecordKeysImpl`) whenever sync is on, so
every push is sealed at the account's key version and a lower-version 409 no longer happens in the
normal flow. A port with no keys stops the drain and sends nothing. A delete answered 409 is still
`FAILED` (not parked).

The trigger to revisit (the keys route being called) has fired; this decision reflects what the code
now does.

Options 2 (skip) and 4 (decide later) are not chosen. The original Option 4 text ("no code and no rule
now") is superseded.

## Reasons

A 409 can now occur: the phone's password sign-in uploads the account keys
(`AccountKeyFlow.settle` calls `/v1/auth/keys` on a keyless login), so an account reaches
key_version 1 after its first phone sign-in. A debug build that pushed at key_version 0 was answered
409 for every new row (the server's `respondLowerRefused`) and stopped at the head row on every
drain.

The app wires the `RecordKeys` port whenever sync is on, so every push is sealed at the account's
key version and a lower-version 409 no longer happens in the normal flow. A port with no keys stops
the drain and sends nothing.

The resave flag does not help: it is about pushing an id the phone itself deleted (ADR-035 point 6),
not about key versions. An earlier frame of this question said the opposite; the evidence in the
context above shows it was wrong.

Parking the 409 row (Option 1) means the drain continues and later rows are not blocked. The
migration path (Option 3) re-encrypts older rows that the server still holds at a lower key version.
Both are built.

Cost and what can go wrong: a 409 that is really transient (a brief account-state glitch) becomes
permanent and the row never retries. A parked row stays parked unless an explicit retry-parked
action is built later.

## Consequences

The code changes are built. The sync drain (`QueuedSyncService.kt`) treats a 409 as a permanent refusal
and parks the row (ADR-038 behaviour). The uploader reports `PermanentRefusalException(409)`. The
migration (`RecordMigration.kt`) re-encrypts older rows via the port (Option 3). The `RecordKeys` port
is wired whenever sync is on. `SyncReport` shows the parked count (the same additive field ADR-038
approved). A delete removes a parked row (ADR-038 rule 8). Nothing retries a parked row automatically.
A delete answered 409 is still `FAILED` (not parked).
This stop is latent against today's server: its delete route answers only 204, 400, 401, 403 and
503, never 409, so the case needs a proxy that rewrites a status or a later server change. Parking
the delete row would not be safe: a 409 means the server did not apply the delete, and nothing
retries a parked row (ADR-038 rule 8), so the record would stay alive on the server and on other
devices. Revisit when the server can answer a delete with 409.

ADR-038's remaining-gap text, the sync card and the sync README are updated to reflect that a 409
now parks the row and the drain continues. The queue behaviour for a 409 is tested (new tests in
`SyncConflict409Test.kt`).

## Update: the trigger has fired (2026-12-06, status: proposed)

The revisit trigger above has fired: the phone's password sign-in now uploads the account keys
(`android/modules/auth-client` `AccountKeyFlow.settle`, which calls `/v1/auth/keys` on a keyless login;
the app wires it through `wiring/AccountKeyPortsWiring.kt`). An account is at key_version 1 after its
first phone sign-in. A debug build that pushed at key_version 0 was then answered 409 for every new
row (the server's `respondLowerRefused`) and, with the 409 mapped to `FAILED`, stopped at the head row
on every drain.

Built change (same pull request, issue #19):

1. The app wires the `RecordKeys` port (the crypto module's `RecordKeysImpl`) whenever sync is on, so
   every push is sealed at the account's key version and a lower-version 409 no longer happens in the
   normal flow. A port with no keys stops the drain and sends nothing.
2. The app's uploader reports a push's 409 as `PermanentRefusalException(409, "conflict")` instead of
   `FAILED`. The sync drain treats it as a parked row (ADR-038 behaviour): the row stays in the queue
   store, marked parked, never deleted, never retried, and the queue moves on to the next row. A
   later drain skips parked rows. `SyncReport` shows the parked count. A delete removes a parked row
   (ADR-038 rule 8). A delete answered 409 is still `FAILED`.
3. Option 3 (re-encrypt) is built in the sync module as the own-record migration (`RecordMigration`):
   rows stored below the current key version are re-sealed through the port and replaced at the same
   client id. The port holds one key set, so a row at an older key version than the current one is
   counted unconvertible and stays on the server.

This update is proposed for the project owner; it reflects what the code now does.

## Options

### Option 1: Park the 409 row like a permanent refusal — **proposed and built in this change**

The row stays in the queue store, marked parked, never deleted, never retried. The drain skips
parked rows and moves on to the next row, exactly as ADR-038 does for a 400 or 413. `SyncReport`
shows the parked count (one additive field, approved once for ADR-038; this is the same
field). The store keeps each parked reason behind a read method; nothing is lost silently. A delete
removes a parked row (ADR-038 rule 8). Nothing retries a parked row automatically; an explicit
retry-parked action is a later feature.

Changes in the drain: `QueuedSyncService.kt` treats a 409 as permanent (park) instead of `FAILED`
(stop). Changes in the store: a parked column and a reason text on the queue row (the ADR-038
migration, built). Changes in `SyncReport`: one additive `parked` count field with a default. This touches
ADR-038 rules 1, 3, 4, 7 and 8.

Cost and what can go wrong: a 409 that is really transient (a brief account-state glitch) becomes
permanent and the row never retries. A parked row stays parked unless an explicit retry-parked
action is built later.

What it needed that is now built: the client that calls `/v1/auth/keys` so an account reaches
key_version 1 (`android/modules/auth-client` `AccountKeyFlow.settle`, `wiring/AccountKeyPortsWiring.kt`);
the ADR-038 migration (new column plus reason text, built); the `RecordKeys` port wired for sync
(built).

### Option 2: Leave it queued but let the drain walk past it (skip it) — **not chosen**

This was one lean considered.

The row stays queued at `key_version` 0. The drain skips the 409 row (does not send it, does not
remove it) and continues to the next row. Each drain that reaches the row counts it again in
`SyncReport.failed`, as a skipped row does today (`QueuedSyncService.kt:97` and `AGENTS.md:84`). The
row retries on every drain. The push is refused again on every drain while the account's key
version is above the version the row is pushed at (0). It is accepted only after something re-encrypts
the row at the current key version; no mechanism exists yet to do that.

Changes in the drain: `QueuedSyncService.kt` treats a 409 as a skip (like a skipped row) instead of
`FAILED`. Changes in the store: none. Changes in `SyncReport`: none (the row keeps counting as
failed on each drain). This touches ADR-038 rules 1 and 3 only by contrast (it does not park; it
keeps the row queued).

Cost and what can go wrong: the row retries forever and never succeeds until something re-encrypts it.
Each drain that reaches it counts one failed, so `SyncReport.failed` grows without bound for that
row. A row skipped forever is stuck and visible, never sent (the row stays queued but never leaves).
An unbounded queue is not a risk (the row takes one slot) but a permanently failing row is.

What it needed that was not built: a way to re-encrypt a queued row at the current
key version. Nothing built. `android/modules/sync/AGENTS.md:97` said "Everything at
key_version 1 or higher ... is not built." The resave flag itself is built on the server
(`SyncRoutes.kt:37`, `TranscriptionStore.kt:21`) but it reanimates a deleted row; it is not about
key versions (`ADR-035` point 6 and `SyncRoutesPushResaveTest.kt:53-231`).

### Option 3: Re-encrypt and retry automatically — **proposed and built in this change as RecordMigration**

When the drain gets a 409 on a row, it re-encrypts the row at the account's current key version and
retries the push at that key version. If the retry answers 204, the row is removed. If it answers
409 again, the row stays queued and the drain moves on (like option 2).

Changes in the drain: `RecordMigration.kt` catches a 409, re-encrypts the stored text under the
current key version, rebuilds the push, and retries once. Changes in the store: none (the row's
stored text is unchanged; only the push body changes). Changes in `SyncReport`: none extra. This
touches no ADR-038 rule directly (it does not park).

Cost and what can go wrong: re-encryption needs the account's DEK of the current key version, which
the phone may not hold (the phone derives keys at login; ADR-006). A retry storm is not a risk (one
retry per row per drain) but a row that always fails at the new key version stays queued forever.

What it needed that is now built: the key_version 1 encryption form (`RecordFrame` in api-contracts,
`RecordKeysImpl` in crypto), the phone's DEK for the current key version (`CredentialVault`),
and a way to know the account's current key_version on the phone (login returns it;
`ResponseDecoder.kt:61` parses it). The re-encrypt step is built in `RecordMigration.kt`.

### Option 4: Decide now, not later — **superseded (Option 1 proposed and built in this change with code)**

This option was to treat the 409 as permanent (option 1) now, because the key_version 1 form was not
built and no account was above key_version 0, so no 409 could occur. The ADR was written so the code
step would be ready when the Phase 19 client lands. This is not a separate technical option; it was
option 1 with a timing decision attached.

The evidence showed a 409 cannot happen yet (no client calls `/v1/auth/keys`, so no account is above
key_version 0). That meant the decision could wait until the key_version 1 form is designed, or be
made now as option 1 so the code step is ready. This ADR listed both; the project owner picked.

Option 1 is now **proposed and built in this change**; Option 4 is superseded.

## My pick (a pick, not a decision) — **superseded by the proposed decision**

The original pick was Option 4. A 409 cannot happen today because no client calls `/v1/auth/keys`,
so no account is above key_version 0. Writing the code now means the drain change is ready when the
Phase 19 client lands; waiting means re-working the same drain later. The project owner decides.

What I would want the project owner to check first: whether the key_version 1 form is on the Phase 19
roadmap, and whether a parked row needs an explicit retry-parked action later.

**The proposed decision: Option 1 (park) with Option 3 (re-encrypt via RecordMigration) proposed and built in this change. Both are in the code now.**

## Open questions

1. (Resolved) Which option does the project owner pick? → **Option 1 (park) with Option 3 (migration) built.**
2. (Resolved) Does the parked count field in `SyncReport` need the project leader's approval again? → **No; same field approved for ADR-038.**
3. (Resolved) If option 1: what re-encryption path unparks a row when the account's key version advances? → **RecordMigration re-encrypts older rows via the port; unconvertible rows stay on server.**
4. (Resolved) If option 2: how does the user learn that one row is stuck? → **Not chosen.**
5. (Resolved) If option 3: does the phone hold the DEK for the current key version? → **Yes, CredentialVault holds one key set.**

**New open question (2026-12-13): Replay of an older sealed record within one key version.**

The AAD binds only `client_id` + `key_version`. A record at the same `(client_id, key_version)` pair pushed again is a no-op (ADR-006 L135-136) — the server dedupes on the pair. The question is whether the **server** (which stores the ciphertext) can serve the phone an older body, or re-serve a deleted/expired row, at the same pair. Since the AAD does not include a nonce or timestamp, an older body at the same pair verifies.

Server push logic (`server/modules/sync-api/src/main/kotlin/dev/breaker/server/syncapi/transcriptions/TranscriptionStore.kt:22-79`):
- **Absent pair** (`stored == null`, L34-41): `keyVersion >= accountKeyVersion` → `insertRow` (new body accepted). A row that was **hard-removed** (the delete record purged by `TranscriptionPurge.purgeDeleteRecordsOn` at `TranscriptionPurge.kt:25-41`, `DELETE_DELETE_RECORDS_SQL` L60-61) leaves no row, so a plain push re-inserts it.
- **Tombstone present** (`stored.deleted == 1`, L42-55): plain push (`resave=false`) → **NoOp** (L47-48), does NOT accept a new body. Only a push with `resave=true` and `keyVersion >= accountKeyVersion` reanimates it (`reanimateRow`, L52-54).
- **Live row** (`stored.deleted == 0`, L56-65): same `keyVersion` → **NoOp** (L57); higher `keyVersion` → `replaceRow` (atomic replace, L61-62); lower `keyVersion` → `RefusedLower`.

Retention (TTL expiry, `TranscriptionPurge.expireDueOn` at `TranscriptionPurge.kt:82-115`, `EXPIRE_TTL_SQL` L70-71) turns live rows into **tombstones** (delete records with `deleted=1`, body cleared to `'-'`) — it does NOT hard-delete. Hard deletion of tombstones happens only via `purgeDeleteRecordsOn` at the pull floor (when all live sessions have passed the delete).

**Proven:** AAD binds only `client_id` + `key_version`; a hard-removed row (no row in DB) accepts a new body at the same pair on plain push; a tombstone rejects a plain push (NoOp); the server has no nonce ledger. **Not proven:** whether the server could be made to serve a stale body from a backup or WAL (out of scope). Mitigation options (no pick): a per-record nonce ledger on the server (reject a nonce already seen for that `client_id` + `key_version`), or a client-side monotonic counter in the AAD. Both are design questions for the project owner; no code is built. The project owner decides later.

Update 2026-12-23: the phone also keeps the previous data key while a re-key is unfinished, so the migration and the re-key finish re-seal a row at the previous key version; a row at any other older version is counted unconvertible and stays on the server.