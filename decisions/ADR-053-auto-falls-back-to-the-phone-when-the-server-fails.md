# ADR-053: In Auto mode the phone takes over when the server attempt fails

**Status:** accepted
**Date:** 2026-12-06
**Approved by:** project owner (typed, 2026-12-09)

## Context

In Auto mode `DictateUseCase` chooses the engine once, before the attempt, from the connection probe (a TCP connect, cached for 30 s). The core card and the use case's own documentation say: "the fallback decision belongs to the probe, made once, before the attempt". So when the probe finds the server but the server attempt then fails, the take ends as a failure and the recording is lost. That happens when the server cannot be reached after all, is busy (429, 5xx), runs out of time, the driver is not signed in ("The server key is not set."), the key is refused, or the job fails. The phone still holds the same audio.

The requirements already ask for more. F3 says "Dictation never stops". F36, ARCHITECTURE section 11 and docs/07 section 4 say orange means "server path failed; local phone model succeeded". Today the orange state (`TileState.SENT_LOCAL`, fed by `Transcription.serverPathFailed`) appears only when the probe found no server. Issue #721.

The stt-server engine reports several of these failures with the same kind, `SttError.OTHER`: a missing key, a refused key, a 413, a bad answer and a failed job. The kind alone cannot pick out the ones worth a phone attempt.

## Decision

In Auto mode only, when the probe chose the server and the server attempt fails, `DictateUseCase` hands the same request (the same audio) to the on-device engine once. This covers a `SttResult.Failure` of any kind and a server engine that throws a `RuntimeException`. A checked exception or an interrupt still ends the take as a failure, as before.

- If the phone succeeds, the transcript is recorded with source LOCAL and `serverPathFailed = true`. The app already shows that as SENT_LOCAL (orange). Formatting follows the route actually taken: the phone formatter only, never the server formatter (`LocalModeEgress`).
- If the phone fails too, the result is the server's failure (its error and its sentence). That is the root cause, and its sentence tells the driver what to do. The app may add a "no phone model" hint to that line, decided on the app side from model readiness.
- If the thread is interrupted after the server attempt, there is no phone attempt. The real server engine answers an interrupt with a failure and re-arms the flag, and an interrupt means stop.
- Server mode is unchanged: a server failure is shown and never retried on the phone. Local mode is unchanged: it never reaches the server, and `LOCAL_MODEL_MISSING` is reported as before.

The constructor and the ports do not change.

## Reasons

- Auto mode means "the server when it can, the phone otherwise". A server that fails after the probe is the "otherwise" case, so losing the take is a gap and not a choice.
- The move goes only from server to phone. Audio and text never leave the phone because of it, so the no-fallthrough rule [1] still holds.
- Falling back on every failure kind keeps the rule simple and needs no change to the stt-server error kinds.
- Showing the server's reason when both fail keeps the actionable sentence (sign in, server busy) in front of the driver.

## Consequences

Rules in: one phone attempt after any failed server attempt in Auto mode, recorded as a fallback (orange). The core card's "fallback decision belongs to the probe, made once" now holds only for which engine goes first.

Rules out: retrying the server, re-probing in the middle of a take, and any phone-to-server move. A server failure in Server mode stays a failure. The driver may still wait the server budget before the phone starts. That budget is the server wait setting (default 10 s, 3 to 60 s allowed). The phone decode may use what is left of that wait plus 60 s, counted from the start of the failed server attempt, and no phone attempt starts once that time is gone. A user cancel interrupts the take, and an interrupted take gets no phone attempt. Marking the probe stale after a failed attempt is still left to the stt-server and transport modules.

## Amendment (2026-12-14): a server that keeps failing

In Auto mode only, after a failed server attempt the server is skipped for 5 minutes. After 3 failures in a row, Auto stops choosing the server until a take in Server or Local mode, or a change of the server address list, clears the stop. A success resets the count. The count covers the whole address list, not each address. The count and the stop are kept in memory only, so a restart tries the server again. A wall clock that steps back ends the 5 minutes early; it never clears or extends the stop. The skip applies only when the phone has its own model. A failed Auto server attempt counts only when the phone took the take over and did not answer that no model is installed. With no phone model, or when the phone cap left no time for a phone attempt, Auto keeps trying the server as before and nothing counts. A take whose phone answers that no model is installed clears the count. The skip is built on "the phone took over", not only on "the server failed".

This is not a retry. It adds no second server attempt inside a take. It does not count Server mode, Local mode, an interrupted attempt, a take that skipped the server, or a probe answer that said no server. It saves no state and adds no new word on screen.

The probe invalidate after a failed Auto attempt stays as built.

Known limit: the user is not told that Auto has stopped using the server; the tile shows the same orange phone state as for any fallback, and whether and how to tell the user is left to the project owner.

Known limit: if the phone model is removed after strikes were counted, the one take that hits the skip is sent to the phone and fails; the next take reaches the server.

## Amendment (2026-12-24): the wait grows with the recording

**Decided 2026-12-24** by the project leader under the owner's delegation. The wait for one server attempt is the server wait setting (default 10 s, 3 to 60 s allowed) plus the length of the recording, at most 300 s. The phone decode may use what is left of that wait plus 60 s, counted from the start of the failed server attempt. The other rules stand.

**Why.** The setting alone was the whole time for sending and transcribing, however long the recording was. Measured on 2026-12-24 with public speech, sent to a speech service one clip after the other, without the phone's upload, the server's queue and the pauses between two questions:

| Recording | The speech service needs |
|---|---|
| 10 s | 2.4 s |
| 30 s | 4.3 s |
| 60 s | 7.8 s |
| 90 s | 10.6 s and 11.3 s |
| 180 s | 23.2 s |

A recording of 90 seconds could not be done in 10 seconds, so in Auto the phone took over and in Server mode the dictation failed.

**One value for both sides.** The engine ends its attempt and the app counts the phone's time by the same function, `serverWaitMs` in core. Counted from the setting alone, a long recording would use up the phone's time while the server still works.

**What it costs.** A server that takes the recording and then does not answer holds the phone back for the length of the recording longer than before. A server that cannot be reached still fails fast: the limits for connecting and for one answer are unchanged.
