# ADR-041: Rate limits on the open sync-api routes, keyed by source address

**Status:** accepted (built). Accepted by the project owner on 2026-11-14; the limits are code constants and may be tuned later.
**Date:** 2026-11-10

## Context

Four routes of the sync API can be called without an account that has earned anything: `POST /v1/auth/register`,
`POST /v1/auth/salt`, `POST /v1/auth/complete-reset` and `POST /v1/sync` (this last one needs a session, but nothing
limits how often a session pushes). Rate limits now exist on register, salt and complete-reset per source address
(see the Updates of 2026-11-11); sync is limited per account. What one caller can make the server do is bounded only
by the body caps (4096 bytes on the three auth routes, 1 MiB on a push). Register runs one PBKDF2-HMAC-SHA256 hash at
600,000 iterations per request. Complete-reset runs one slow hash per request that carries a right code. Salt answers
for any name and tells an unknown name from a known one (ADR-006).

Two rate limits exist today: the wrong-password limit on sign-in (ADR-036: after 5 wrong passwords an account waits
15 minutes; a table of attempts in the database, an admin switch, on by default) and the optional per-agent-token
request limit of the transcription server (in memory, per token, off unless the admin sets a cap).

The server speaks plain http, and a reverse proxy of the admin's choice sits in front of it when the admin wants
https (ADR-034). Behind such a proxy the socket peer is the proxy, so how the server learns the client address is part
of the decision.

## Decision

1. **The key is the source address.** It is the socket peer. `X-Forwarded-For` is read only when the peer is in an
   admin-set list of trusted proxies (a new setting, default empty) [now an environment setting: see the Update of 2026-11-11 (trusted proxies)]. With an empty list the peer address is used and
   the header is ignored. With a list, the key is the right-most entry of the header that is not itself a trusted
   proxy. Behind a proxy the admin has not listed, every client looks like the proxy and the per-address limit behaves
   as one shared limit; the admin card says so.
2. **A global limit stays, as a backstop for server CPU only.** It is set high enough that one noisy address cannot
   reach it. It is therefore a denial switch only for a distributed attack, which a private deployment does not
   defend against and this ADR does not claim to.
3. **Complete-reset counts failed codes per address** (and against the global backstop). A right code is never
   counted and never refused for rate: the route already finds out whether the code is right before it runs the slow
   hash. A flood of wrong codes from one address makes that address's wrong codes answer 429; other addresses are not
   affected. Complete-reset is never keyed on the account name, or an attacker could lock the real owner out of
   recovery.
4. **Sync is limited per account**, because a push needs a session. The number comes from the real client's push
   pattern (batching, and the catch-up after a long offline time), not from a guess.
5. **No number is set by this ADR.** The first step of the build is a measurement of the register hash (and the
   salt and complete-reset work) on one core. The per-address and global numbers are derived from it with the
   arithmetic written down.
6. **The admin can switch the limits off; they are on by default**, the same pattern as the wrong-password limit. A
   refusal is HTTP 429 with a `Retry-After` header in whole seconds (1 to 3600) and a fixed JSON body that holds no
   key and no address. 423 stays reserved for the sign-in lock. The phone side already reads a 429's `Retry-After`
   for transcription; the sign-in, register and salt calls of the auth client still answer a generic server error for
   any other status and need their own step [built since: see the Update of 2026-11-11 (phone)].
7. **Hazard tests come with every limit**: one test per limit that goes red when the limit is removed, plus the
   denial-switch test: one address flooding salt must not stop a different address from registering or signing
   in. A design with only a global limit would fail that test.

## Reasons

- Keying on the name does not bound register or salt: an abuser sends a fresh name each time and each is counted
  once.
- A small global limit alone is a switch anyone can pull to stop every sign-in and every sign-up.
- The address is the only key that exists before an account does, and it is the key that does not punish one
  person for another's flood.
- Counting only failed codes on complete-reset leaves the recovery path open to the person who holds a right code.
- Measuring before choosing numbers keeps the limits from being either decoration or a lock on honest users.

## Consequences

- A counter store is needed. It follows the table of the wrong-password limit: kept in the database so a restart
  does not reset it, one row per key, a fixed cap on rows, the oldest row dropped first, stale rows swept. The
  in-memory map of the transcription server's limit is not a model, because it forgets everything on a restart.
- A new admin setting (the trusted-proxy list [now an environment setting, see the Update]) and an admin switch for the limits are added; the admin card says what
  they do and what an unlisted proxy means.
- Behind an unlisted proxy the per-address limit protects the server but treats all clients as one.
- Build order: the measurement; the counter store with register and salt; complete-reset; sync; the trusted-proxy
  setting; the auth client's handling of a 429. Each step has its own review.
- `docs/03` T18 and `docs/05` R19 describe the whisper-server per-user limit; the sync-api limits are in the Updates of this ADR.

## To be designed (not decided here)

- Where the trusted-proxy list lives and how the admin edits it. [Decided: see the Update of 2026-11-11 (trusted proxies).]
- The numbers (see decision 5).
- What the sign-in screen says when the server answers 429.

Update 2026-11-11 (trusted proxies, built): the trusted-proxy list is ONE environment setting, `BREAKER_TRUSTED_PROXIES`, not an admin setting: IPv4 or IPv6 literals or CIDR blocks, at most 20 entries, default empty (trust none), read at start; a bad value, a prefix length of 0 or a host name stops the start. A remotely editable trust list would be an attack surface, and there is no admin page yet; an admin route may follow when one exists. The key of a request is the socket peer, unless the peer is listed: then it is the right-most `X-Forwarded-For` entry that is not itself listed, written in its normalised form (an IPv4 mapped IPv6 address is its IPv4 address). A header that cannot be read (an entry that is not an IP literal, more than 20 entries, an entry over 45 characters) never decides a key: the peer does. Behind an unlisted proxy every client looks like the proxy. No migration.
Update 2026-11-11 (sync push, built): `POST /v1/sync` is limited per ACCOUNT, not per address: route `sync`, key `acct:<account id>`, 600 pushes in the fixed 60 second window, checked after the session check and before the body is read, with the same switch, failure rule and refusal as the other limits. There is NO global counter on this route: one busy account must not stall every other account (decision 7), which is the one exception to decision 2's backstop. The number 600 is a bound on a replaying phone (a push per queued row); only a measurement of a real replay could change it.
Update 2026-11-11 (register, built): `POST /v1/auth/register` is limited per source address (counted under the route name `register`), 10 per fixed 60 second window, plus a global backstop of 120 per 60 seconds under the same admin switch. The same switch, failure rule and refusal apply (429 + Retry-After 1..3600 + fixed JSON body). The number 10 derives from the PBKDF2 measurement: one register costs one 600k-iteration hash (about 0.1 s on one core), so 10/min uses under 2% of one core and an honest person registering a few times never reaches it.
Update 2026-11-11 (salt, built): `POST /v1/auth/salt` is limited per source address (route name `salt`), 60 per fixed 60 second window, plus a global backstop of 1200 per 60 seconds under the same admin switch. Salt does no slow hash; the limit protects the database and enumeration speed, not CPU.
Update 2026-11-11 (complete-reset, built): `POST /v1/auth/complete-reset` counts FAILED codes per source address only (route name `complete-reset`), 10 failed per fixed 60 second window, plus a global backstop of 120 failed per 60 seconds. A right code is never counted and never refused (it proceeds to the slow hash). Complete-reset is never keyed on the account name.
Update 2026-11-11 (phone, built): the phone's auth client reads a 429 and its Retry-After header as a rate-limited failure for register (ServerAuthServiceOps.kt line 202 in android/modules/auth-client), salt (ServerAuthReplies.kt line 33), sign-in (line 41) and the keys upload (line 53), so the step that Decision 6 named for the sign-in, register and salt calls is built. The complete-reset call reads a 429 the same way (completeReset in ServerAuthReplies.kt).
Update 2026-11-13 (phone worker, built): the app's background sync worker now waits the longer of its own backoff step (30 s, 1, 2, 4, then 15 minutes) and the server's Retry-After from a 429 before the next drain, so a limited phone does not retry early. The backoff step count advances as before, and a new save still starts a drain at once.
Update 2026-12-06 (login, accepted by the project owner on 2026-12-09, built): `POST /v1/auth/login` is limited per source address (route name `login`), 20 per fixed 60 second window, plus a global backstop of 240 per 60 seconds under the same admin switch, key rule and refusal (429 + Retry-After 1..3600 + fixed JSON body). The check runs before the body is read, so a known name, an unknown name and a malformed body count the same. Reason: every sign-in try runs one slow verifier hash (the decoy hash for an unknown name included), and the per-name wrong-password lock does not bound that, because an abuser sends a fresh name each time (the same reason decision 1 gives for register and salt). Numbers, from the register measurement (one 600k-iteration PBKDF2 hash, about 0.1 s on one core): the backstop of 240 a minute is at most about 24 s of hashing a minute, about 40% of one core; 20 a minute per address is four times the wrong-password lock's five tries, so an honest driver who mistypes never reaches it. Decision 7's test is built: one address flooding sign-in does not stop another address from signing in. On this route an IPv6 address is counted as its /64 network (the first 64 bits), because one host holds a whole /64 and could otherwise fill the shared row of all addresses with a new address on every try; an IPv4 address, an IPv4-mapped address and any text that is not an IP literal keep their own key. The register, salt and complete-reset routes keep the key of one address, and the sync and older-rows routes keep the key of one account; none of them is changed by this update: the project owner ruled on sign-in only, and moving the address keys needs its own ruling (a network of many users shares one bucket). A window that starts after the clock reading (the clock was set back) counts as expired, so a step back never freezes a counter.
Update 2026-12-14 (fail closed, accepted: the project owner's delegate accepted it on 2026-12-14 under the 2026-12-09 ruling, built): the limits fail CLOSED. Before, a failed switch read counted as off and a failed counter check let the request through uncounted. Now: (1) a switch that cannot be read counts as ON, the same rule as the wrong-password switch (decision 6 says the limits follow its pattern); an absent switch row reads ON, and only a stored integer 0 reads OFF; (2) on login, register and complete-reset, an address or counter store that fails answers the fixed 503 `unavailable` body, with no Retry-After, and counts nothing; on salt, sync and older a failed counter check lets the request go on and counts nothing; (3) when the counter table is full (10,000 rows), first every row that is not live is dropped (its window has expired, or it started after the clock reading), global rows excepted; if the table is still full, the one oldest row that is not a global row is evicted; the new key is always counted, and a global row is never evicted; (4) the per-name wrong-password lock stays fail-open: a lock read that fails counts as not locked and a counting write that fails is ignored, because its table cannot fill while the login limit holds (the login backstop of 240 a minute allows at most 3,600 tries in the 15-minute lock, which locks at most 720 names, far below the 10,000 cap); (5) every address-keyed route has a global backstop checked in the same transaction before a new row is written, so at most 1,680 new address rows are written per 60-second window (120 register, 1,200 salt, 240 login, 120 complete-reset), a row lives at most about 120 seconds, and the live address rows stay near 5,040, below the cap; the cap can fill only through rows the sweep failed to delete, or through many accounts on the sync and older routes, which have no global counter. The earlier sentence "a store error never blocks a user" lived on the sync-api module card, not in this ADR's decisions, and this update replaces it.
Update 2026-12-23 (setup, built): `GET /v1/auth/setup` (ADR-064) is limited per source address (route name `setup`), 60 per fixed 60 second window, plus a global backstop of 1200 per 60 seconds, the numbers of salt, under the same admin switch, key rule and refusal. It does no slow hash; the website asks once at load, at each end of a session and after a registration that shows an account. While it knows of no account it asks also at each change of the address in the page and at a return by the browser's back button, once each time and never by a timer. It fails closed: a limit that cannot be checked answers the fixed 503, and the website then keeps what it heard last, and while it has heard nothing it shows Log In with a link to the first sign-up. With this route at most 2,880 new address rows are written per 60 second window (120 register, 1,200 salt, 1,200 setup, 240 login, 120 complete-reset) and the live address rows stay near 8,640, below the cap of 10,000.
