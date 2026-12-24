# ADR-054: The phone speech model is optional outside Local mode; downloads ask first on mobile data and resume

**Status:** accepted, amended 2026-12-23
**Date:** 2026-12-06 (accepted 2026-12-14)

Read with ADR-013 (model hosting, whose first-run line this changes), ADR-050 (the two speech models and their pins) and requirement N8 (no silent cloud fallthrough). Issue #718.

## Context

The tile and the Home mic refuse to begin a take until the selected phone model (349 MiB for `small`, 466 MiB for `parakeet`) is installed and unpacked, in every mode. The first run can only be finished once that model is on the phone. ADR-013 says: "First-run onboarding includes the model download so fallback works immediately."

In Server mode the use case never reads the phone model: `DictateUseCase` sends every take to the server. A driver whose phone is on mobile data and who runs their own Breaker server is held behind a download the mode never uses. The download also starts on whatever network is up, and a download that breaks off starts again from zero.

## Decision

A. **Record gate.** Both tap gates ask one record gate (`android/app/.../wiring/RecordReadiness.kt`, built in `TileHost`). A take with no phone model outside Local mode may start only when a server take can plausibly succeed:
   - Local mode: the phone model must be on the phone. Unchanged; N8 holds.
   - Server mode: an address must be set, and then either the phone model is on the phone, or the server answered "up" recently AND the user is signed in.
   - Auto mode: the phone model is on the phone, OR an address is set and the server answered "up" recently AND the user is signed in.
   "Recently" is the connection check's own cached answer, inside its time to live (30 seconds): an unknown, stale or "down" answer is not recent, so such a take is refused up front. "Signed in" is the in-memory session flag the app already keeps (never the stored file).
   Every reader is a cache read; the gate never dials and never reads a file. A refusal says the same no-model sentence as before, raises the same notification, and asks for a fresh check in the background so the next tap sees a new answer. A refusal with no address at all says "Set your server address in Breaker first." A reader that throws answers on the safe side: refuse.
   Known limit: with no phone model, a take is refused once when the server answer is older than the probe's time to live; the refusal starts a refresh, so the next tap goes through.

B. **First run.** The model download page offers a "Later" button under the model buttons, with the line "Using your own server? You can download this later in Settings." Later ends the first run (the done marker is written) without the model. The model buttons stay first (ADR-050 C).

C. **Say what is missing.** In Auto mode with no phone model, a failed take adds "There is no phone model to take over." to its line; when the phone's own answer was "no model", the line is "The server is out of reach and there is no phone model." The fallback itself belongs to the core use case (issue for the Auto fallback, ADR-053).

D. **Mobile data.** On a metered network (`ConnectivityManager.isActiveNetworkMetered`, which needs the normal `ACCESS_NETWORK_STATE` permission and asks the user nothing) a model download starts nothing and shows "You are on mobile data. Tap Download again to use <n> MB." A second request for the same model goes ahead. A caller that asked the driver itself may pass `allowMetered`. A reading that fails counts as metered. No setting is stored.

E. **Resume.** A download that breaks off keeps its partial file and a small sidecar with the reply's validator (ETag or Last-Modified) and total. The next fetch of the same model asks for the rest (`Range` with `If-Range`) and appends only a 206 whose `Content-Range` starts where the file ends and whose total is the pinned size. Any mismatch, a cap or host refusal, a write error, or a digest or size mismatch deletes the partial. The whole file is still checked against its own SHA-256 and byte-size pin before it is unpacked (ADR-050); a partial is never loaded.

F. **Keep and retry** (amended 2026-12-23: Server mode keeps whatever the phone has, the tile offers a take of Home, nothing of Local mode is kept). In Server mode a take that fails always has its audio kept, with or without a phone model, because the phone never takes over there (ADR-053). In Auto mode it is kept only when the phone has no model to take over. Nothing recorded in Local mode is kept, also when the mode changes before the take fails. The audio is kept in memory only: one slot, the audio of the last failed take, never written to a file, a saved state, the history or the sync queue, and never logged. It is kept for at most 5 minutes and only if the take was at most 120 seconds long (a longer take is not kept; the tile says so for a take of its own, and nothing says so for a take of Home). The tile shows "Sending to the server failed. Tap here to send your last recording again."; a tap on the failed tile asks the record gate again (a refusal is shown and the audio stays kept) and, when it allows, sends the same audio through the same path, clearing the slot before the text is sent. A press of the microphone is always a new recording and never sends old audio. The kept take is dropped and overwritten with zeros when a newer take begins, a retry succeeds, the take is cancelled, the service goes off, the user signs out, the routing mode changes, or its age passes 5 minutes. A failed retry keeps the same audio. A kept take that failed from the Home microphone is offered by the tile, its text goes where a take of the tile goes, and the failure line on Home names the tap only while the recording is kept and the tile is on the screen and idle. Known limit: Home has no control that sends a kept take, so with no tile on the screen nothing offers it.

G. **Dependency.** Resume of a broken download (E) is part of this decision: a driver on mobile data with no phone model who later chooses to download it must not start again from zero. It is already built.

## Reasons

- Server mode never uses the phone model, so forcing it costs a driver on mobile data hundreds of MB for nothing.
- Local mode keeps the hard requirement: a phone told to work locally with no model must say so, never reach for the server (N8).
- Auto mode keeps working with no model while the server is in reach; with no model the driver is told what that costs instead of the take failing silently.
- Asking on mobile data costs one extra tap and stores nothing; a stored "Wi-Fi only" switch would need a new settings field and can follow if the owner wants it.
- A take with no phone model is only worth starting when a server take can plausibly succeed; refusing up front keeps the audio the driver would otherwise lose, and keeping the audio of a take that fails anyway means a short outage costs one tap, not a repeat of the dictation.
- Resume saves a driver from re-downloading 466 MiB after a tunnel; the pin check on the whole file keeps the integrity rule exactly as it is.

## Consequences

Rules in: the record gate is the one place that decides whether a take may begin; Local mode still needs the model; every model download (the speech models and the keyword model) asks first on mobile data; a resumed file is checked whole against its pin.

Rules out: recording in Local mode without a model; starting a no-model take on an unknown, stale or down server answer or with nobody signed in; writing the kept audio anywhere but memory; sending kept audio from a press of the microphone; a gate that dials the network on the main thread; loading or unpacking a partial or unchecked file; starting a large download on mobile data without the driver's tap.

ADR-013's line "First-run onboarding includes the model download so fallback works immediately" is amended by this ADR: the first run offers the download and lets the driver leave it for later.

## Amended 2026-12-24: the voice phrases ask in Settings

The keyword model hears the two voice phrases. The app downloads it by itself, and on a metered network it starts nothing, so a person who switches Voice control on there needs to be told and asked.

- While Voice control is on, Settings shows one row directly under the switch: the phrases are ready, downloading, or missing. A phone with a model the person trained is ready too.
- On a metered network the row is the question of part D: "Download the voice phrases (about 18 MB) on mobile data?" with the button Download phrases. On another network a missing model is named as missing, with the same button. The size comes from the registry.
- The press is the yes, for that one download. It starts at once and is not stopped because the network is metered. Nothing is stored, and the next automatic start asks for an unmetered network again.
- The automatic download never uses a metered network. It starts when the service goes on, when Voice control is switched on, when the app is opened and after a speech model download ends, and it stops when the network turns metered.
- No notification is added.
