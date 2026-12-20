# ADR-061: The History list shows the newest take first, by the time it was spoken, on the website and in the app

**Status:** accepted
**Date:** 2026-12-20
**Approved by:** the owner (typed 2026-12-20: "It should be newest first. Oldest first does not really make sense.")

## Context

Measured at main 5c4ba6ab:

- The app's History list shows the newest take first, and each row shows when the take was spoken.
- The website's History list (`#history`) draws the rows in the order the server returns them. `GET /v1/transcriptions` answers in change order, oldest first (`server/modules/sync-api/AGENTS.md`, the `GET /v1/transcriptions` line "in change order"; the read is `ORDER BY change_no` in the server's page reader). The website therefore shows the oldest take on top.
- The website shows the time the server stored the row (`stored_at_ms`), which is when the take was pushed. The app shows the spoken time. The same take carries two different times on the two screens, and a take made offline and pushed later sits out of order.
- The spoken time is inside the encrypted body of every row, the `created_at` member of the version 1 body (`web/js/conversion-encrypt.js`, `BODY_KEYS`, and the phone's `SyncBody` field `createdAtMs`). The website decrypts the body already to read `text` (`decryptRowText`, `web/js/transcriptions.js`) and ignores the rest.

## Decision

1. **Newest first, everywhere.** Both History lists show the take with the latest spoken time on top.
2. **The sort key is the spoken time**: the `created_at` stamp inside the decrypted body. The shown time is the same stamp. Ties and equal stamps order by change number, the higher one first.
3. **A row whose body cannot be read** has no spoken time. It sorts by its stored time (`stored_at_ms`) and shows that time with the existing "cannot be read" words. It keeps its place among the rows; it is never dropped.
4. **The server API does not change.** The change order of `GET /v1/transcriptions` and `GET /v1/transcriptions/older` stays: the sync pull cursor depends on it. The clients sort what they hold. A page of older rows loaded by the website is merged into the same sorted list and lands below the rows already shown.
5. **A refreshed list puts a new take on top** without a reload of the page. Search, copy and delete act on the rows as drawn and keep working.

## Consequences

- Website: `js/transcriptions.js` holds the one sort (a pure function over the decoded rows: key spoken time, then change number, both descending, unreadable rows by stored time); `js/transcriptions-view.js` draws the spoken time. No other module sorts. Its tests pin: newest on top, an equal stamp ordered by change number, an unreadable row placed by its stored time, an older page merged below, and a new take placed on top.
- App: no change in behaviour; a test or source gate must keep it newest first so the two screens cannot drift apart again.
- Server and sync: unchanged.
- The module cards of `web-fe` and `sync-api`, `ARCHITECTURE.md` (History, Sync & Web Access) and the web-fe README say the same thing in the same words.

## Rules out

- A new sort or order parameter on the server list routes.
- Showing the pushed time instead of the spoken time on the website.
- Oldest first on any History screen.
