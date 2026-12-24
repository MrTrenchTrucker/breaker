# ADR-066: An admin can delete an account, and the delete removes everything the account holds on every server part

**Status:** accepted
**Date:** 2026-12-24
**Approved by:** the owner (typed 2026-12-24: "Ok so thats a bug if you can't use youre admin token to delete an account. Oh! I can't either! Thats a bug. Admins absolutely need the power to delete accounts."; later: "Option B" = the whole delete).

## Context

Measured at main 673b46fe:

- No route deletes an account, neither for an admin nor for the user (sync-api routes listed; ADR-064 says "no route deletes an account").
- ARCHITECTURE.md (F33 at line 161, Account management at 767-772), docs/01-requirements.md:86, docs/02-system-overview.md:82, docs/05-decisions-and-risks.md:187 (D30) and docs/07:99 describe a delete that was never built.
- Measured: the speech queue (whisper-server) keeps jobs and sealed results per account, and the training server keeps voice recordings and trained models per account; neither is told when an account goes away.

## Decision

1. An admin (an admin session, or an agent token with the admin scope whose owner is an admin) deletes an account by user name through a new sync-api admin route.
2. The delete removes, for that account: the account row, its wrapped key, its password check, its sessions, the agent tokens it owns, its transcriptions and their delete records, its devices, its rate counters; and, by calls sync-api makes to the two other server parts, its jobs and sealed results in the speech queue and its voice recordings and trained models on the training server. The outcome of each part is reported.
3. Refused: deleting your own account; deleting an admin (take the role away first, so the last admin can never be removed); an unknown user name (404); a caller who is not an admin (403).
4. The website's Admin > Users gets a Delete account control with its confirm under it: "Delete the account {name} and everything it holds on the server? This cannot be undone. What is on their phone stays there."
5. A phone of a deleted account is signed out at its next call; its local History stays on that phone.
6. Self-delete by a user (the rest of F33) is not part of this decision.

## Consequences

- ADR-064's sentence "no route deletes an account" no longer holds for admins; the last admin still cannot be removed (rule 3).
- The six documents that claimed deletion are corrected to this decision in the same work.
- Deleting is permanent; there is no undo and no backup kept by the route.

## Rules out

- A delete that leaves voice recordings or trained models behind.
- Deleting the last admin.

## Amendments

2026-12-24: also when there never was a recording, the delete first makes one erase call to the training address; it goes on only when nobody is there or the answer says that all is erased.

2026-12-24: with training switched off, the delete is refused unless the server can know that there never was a recording. The deploy scripts hand this to sync-api before each start.

2026-12-24: a delete that fails can leave the account signed out with its data on the server parts already removed; pressing Delete again finishes it. A backup made before the delete still holds the account.

2026-12-24: at the first start on a database from an earlier release, sync-api writes the file anew once, so that rows deleted earlier do not stay readable; when it can not, it starts all the same and tries again.
