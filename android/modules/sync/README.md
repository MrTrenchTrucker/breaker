# sync — README

Keeps every transcription in step with the server (F13). Dictation made offline waits in a queue on the phone and is sent when the server is reachable, even in local-only mode, so nothing is lost. Sync stays off in release builds until Phase 19 (encryption by default). A password change and the re-key finish are the exceptions, in a release build too: right before its request a password change saves the waiting agent results as sealed history rows, and the finish seals the account's older rows on the server again with the current key.

## How it works

- `QueuedSyncService` implements `core.SyncService`. Build it once per process with `QueuedSyncService.create(context, uploader, probe, pullTransport, pullSink)`; the two pull arguments are optional. It also has `pendingCount()` and `close()`, plus `isDeleteQueued(clientId)`, `clearPullCursor()` and `convertWaitingCopies(transport, keys, uploader)` for the app layer.
- `enqueue` stores one row in a private SQLite file on the phone and returns once it is committed. The row holds the transcription id, the text, the source (`local` or `server`), the model, the duration and the time the transcription was made. Audio is never stored here. Queuing the same transcription id twice keeps the first copy. A save of an id that is queued as a delete replaces the delete: the latest local action wins, one row, the save.
- `pushPending` asks the `ConnectivityProbe` first. When the server is not reachable it does nothing. Otherwise it sends the rows queued when the drain started, oldest first, in the order they were queued, and returns a `SyncReport`. A row queued during the drain waits for the next drain. Only one drain runs at a time: a second call made meanwhile returns `SyncReport(0, 0)`.
- With a port (an optional last argument, `recordKeys`), the port seals the body bytes at its current key version and the module sends the sealed text as it is. With no port at all - and with a port without keys - the drain stops and the rows stay queued, so nothing is pushed in plain form. A 409 on a push parks that row like a 400 or 413 and the drain goes on. A pulled row at `key_version` 1 or higher is opened through the port. A delete row is never sealed and never consults the port.
- A pulled server delete wins over an unsent local edit: the applier drops that id's queued SAVE and resave mark (without inserting a delete row), so the next drain cannot push the save and resurrect the item.
- The push of one row (build, send, sort the answer) is done by `PushRow`, an internal class the drain calls for each push row; it parks a row refused for good (a 400, 409 or 413) and tells the drain how to go on. The drain itself keeps the counts, the removal of a confirmed row and the delete rows.
- With a port and a pull transport, each drain ends with one bounded migration pass: it lists the account's own records (without touching the stored pull cursor) and, for each live record stored below the port's current key version that is not waiting in the queue, asks the port to re-seal it and pushes the result at the same client id and the new key version. At most 50 records a pass; a record the port cannot convert is counted and left alone; a 400, 409 or 413 is counted and the pass goes on. The numbers (`replaced`, `unconvertible`, `failed`) never carry an id or a text. One such re-seal pass can also be run on demand through `QueuedSyncService.finishRekeyPass()`, or with no queue service and with sync off too through `AccountReseal.pass()`, which the app's re-key finish uses; both answer a `RekeyPassCounts` (`converted`, `left`) or null.
- With a port and a pending transport (a last optional argument, `pendingTransport`), each drain also ends with one bounded pending-sealed pass: it fetches the owner's still-sealed agent results, strictly decodes the list (only a structural fault refuses the whole list; a bad row is skipped and counted once), skips a row whose id waits in the queue, asks the port to convert each box (at most 50 a pass) and pushes the result as a new record under the row's id. A row the port cannot convert, or whose upload is refused for good, is counted and left on the server, and it is not tried again until the key version changes. The numbers (`converted`, `unconvertible`, `failed`, `skipped`) and the positions of skipped rows never carry an id or a text.
- Right before a password change, which deletes every waiting copy on the server, `convertWaitingCopies` tries every waiting copy, with no limit and with sync on or off. It answers how many can never be saved (a malformed entry, a copy that does not open, a wrong form, a body that is too large, an upload refused with 400 or 413) and would be lost by the change, or null to stop the change for a fault that can pass: no keys, a list that cannot be read, or an upload that does not go through.
- The uploader answers `CONFIRMED` (the row is removed), `UNREACHABLE` (the drain stops quietly) or `FAILED` (the drain stops and counts one failure). A row is removed only after `CONFIRMED`, and the drain removes its own row by the `seq` it read - so a delete queued mid-drain is never removed by a save's confirmation.
- The uploader reports a refusal about the row itself by throwing `PermanentRefusalException(status, reason)`. A 400 or 413 is permanent (ADR-038), and so is a 409 on a save: the module parks the row (a delete answered 400 or 413 is parked like a refused save). A parked row stays in the queue file with its reason (cut to 200 characters), no drain retries it or removes it, the drain goes on to the next row, and `SyncReport.parked` counts it in that drain. A delete answered 409 is not parked: it is `FAILED` and stops the drain. Any other status, or any other exception, is `FAILED` as before. The app's uploader reports a push's 409 as `PermanentRefusalException(409, ...)` and the drain parks that save row (ADR-039 update, proposed). `pendingCount()` leaves parked rows out; `parkedCount()` and `parkedReason(clientId)` read them. Saving a parked id again unparks and replaces the row and keeps its place in the queue.
- A save answered 409 is parked with the reason `conflict at key version <n>`, where `n` is the key version of that push. `requeueKeyConflicts()` (`KeyConflictRows.kt`) puts every such save with `n` below the port's key version back in the queue, once per newer key version; a save parked with the bare word `conflict` goes back too. A row parked for any other reason is not touched. The resave mark of a save survives a 409, because the server answers a push for a deleted id without the mark as done and does not store it. `waitingTakes()` counts the saves that are not on the server and can be sent (live saves and key conflicts), and `conflictTakes()` counts the key conflicts.
- A row the module cannot push is skipped: its stored source is not `local` or `server`, its client id is not a lowercase canonical UUID, or the codec refuses its body. The row stays queued, the drain goes on to the next row, and the drain counts the row in `failed`.
- Each push carries a `client_id` (the transcription id) and a `key_version` of 0. The server dedupes on that pair (ADR-006), so a retry never duplicates.

## What the app supplies

The module has no HTTP client. The app supplies the `SyncUploader` and the `ConnectivityProbe`. A class that implements `SyncUploader` also needs api-contracts on its own classpath (the app declares it when it wires). The uploader sends the `SyncPush` it is given to `POST /v1/sync` with the user's token; that transport is not built here. The wire types come from api-contracts (ADR-017).

## When the drain runs

The drain runs only while the app process is alive: the scheduler and its backoff timer live in memory, and nothing is in flight when the process dies. The queue is durable in SQLite, so nothing is lost - a saved transcription waits there until the next drain. When the enqueue throws, the text is saved and the row is not queued, and nothing queues it later.

## Built: the pull and the deletes (ADR-035)

The pull (ADR-035) is wired. `QueuedSyncService` builds a `PullTrigger` when the app gives it both a
`PullTransport` and a `PullSink` (the app's `wiring/PullChainWiring.kt` builds `PullHttpTransport`),
and `pushPending` runs one pull cycle after a finished drain, under the same drain mutex. PullRun
(sync/PullRun.kt, #441) runs one pull (a 410 lists again once); PullSink (core/port/PullSink.kt, #442)
is the port history implements, with applyRemoteRow (#444) and applyRemoteDelete (#442)
in history/SqliteHistoryStore.kt; the pull cursor store (#446) and isQueued/queuedIds (#447) in
sync/SyncQueueDatabase.kt; PullApplier (sync/PullApplier.kt, #448); PullCycle (sync/PullCycle.kt,
#450), which reads the stored cursor, pulls, applies, then saves the cursor, and pulls once more after
a full list. A failing pull never crashes the worker and never saves a cursor; the next drain retries.
A local delete goes by the DELETE route, and a save after the phone's own delete carries `resave` on
its first push.

Code anchors on main: `sync/PullCycle.kt:14`, `sync/PullRun.kt:28`, `sync/PullLoop.kt:57`, `sync/PullApplier.kt:15` (a pulled delete reaches history's `applyRemoteDelete` at `:46`, before the `isQueued` check at `:49`), the cursor store and `isQueued` in `sync/SyncQueueDatabase.kt:108,112,115-121`, and the queued delete row at `sync/SqliteSyncQueueDatabase.kt:58`, which the drain sends with `uploader.delete` (`sync/QueuedSyncService.kt:166`).

## Not built yet

- Sync in release builds: it stays off until the Phase 19 gate is signed off (`docs/04-build-order.md`). The app wires the port (the crypto module's `RecordKeysImpl`) and the pending transport whenever sync is on, so a debug build pushes sealed rows only; built and unit-tested, not tried on a phone.

## Build and test

- Unit tests run on the JVM: `./gradlew :android:modules:sync:test`.
- The Android SQLite adapter, `SqliteSyncQueueDatabase`, cannot run on a JVM, so a test reads its source text and checks it against `SyncQueueSql`.

Full module card, including how to run its tests: `AGENTS.md` in this folder.
