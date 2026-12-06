# ADR-054: The phone speech model is optional outside Local mode; downloads ask first on mobile data and resume

**Status:** proposed
**Date:** 2026-12-06

Read with ADR-013 (model hosting, whose first-run line this changes), ADR-050 (the two speech models and their pins) and requirement N8 (no silent cloud fallthrough). Issue #718.

## Context

The tile and the Home mic refuse to begin a take until the selected phone model (349 MiB for `small`, 465 MiB for `parakeet`) is installed and unpacked, in every mode. The first run can only be finished once that model is on the phone. ADR-013 says: "First-run onboarding includes the model download so fallback works immediately."

In Server mode the use case never reads the phone model: `DictateUseCase` sends every take to the server. A driver whose phone is on mobile data and who runs their own Breaker server is held behind a download the mode never uses. The download also starts on whatever network is up, and a download that breaks off starts again from zero.

## Decision

A. **Record gate.** Both tap gates ask one record gate (`android/app/.../wiring/RecordReadiness.kt`, built in `TileHost`):
   - Local mode: the phone model must be on the phone. Unchanged; N8 holds.
   - Server mode: a server address must be set. The phone model is not needed.
   - Auto mode: the phone model is on the phone, OR an address is set and the last cached connection check did not find it down. An unknown answer lets the take run (the use case checks on the take worker, as before). An Auto refusal starts a fresh check in the background.
   The gate reads caches only and never dials. A refusal in Server mode says "Set your server address in Breaker first." and raises no missing-model notification.

B. **First run.** The model download page offers a "Later" button under the model buttons, with the line "Using your own server? You can download this later in Settings." Later ends the first run (the done marker is written) without the model. The model buttons stay first (ADR-050 C).

C. **Say what is missing.** In Auto mode with no phone model, a failed take adds "There is no phone model to take over." to its line; when the phone's own answer was "no model", the line is "The server is out of reach and there is no phone model." The fallback itself belongs to the core use case (issue for the Auto fallback, ADR-053).

D. **Mobile data.** On a metered network (`ConnectivityManager.isActiveNetworkMetered`, which needs the normal `ACCESS_NETWORK_STATE` permission and asks the user nothing) a model download starts nothing and shows "You are on mobile data. Tap Download again to use <n> MB." A second request for the same model goes ahead. A caller that asked the driver itself may pass `allowMetered`. A reading that fails counts as metered. No setting is stored.

E. **Resume.** A download that breaks off keeps its partial file and a small sidecar with the reply's validator (ETag or Last-Modified) and total. The next fetch of the same model asks for the rest (`Range` with `If-Range`) and appends only a 206 whose `Content-Range` starts where the file ends and whose total is the pinned size. Any mismatch, a cap or host refusal, a write error, or a digest or size mismatch deletes the partial. The whole file is still checked against its own SHA-256 and byte-size pin before it is unpacked (ADR-050); a partial is never loaded.

## Reasons

- Server mode never uses the phone model, so forcing it costs a driver on mobile data hundreds of MB for nothing.
- Local mode keeps the hard requirement: a phone told to work locally with no model must say so, never reach for the server (N8).
- Auto mode keeps working with no model while the server is in reach; with no model the driver is told what that costs instead of the take failing silently.
- Asking on mobile data costs one extra tap and stores nothing; a stored "Wi-Fi only" switch would need a new settings field and can follow if the owner wants it.
- Resume saves a driver from re-downloading 465 MiB after a tunnel; the pin check on the whole file keeps the integrity rule exactly as it is.

## Consequences

Rules in: the record gate is the one place that decides whether a take may begin; Local mode still needs the model; every model download (the speech models and the keyword model) asks first on mobile data; a resumed file is checked whole against its pin.

Rules out: recording in Local mode without a model; a gate that dials the network on the main thread; loading or unpacking a partial or unchecked file; starting a large download on mobile data without the driver's tap.

ADR-013's line "First-run onboarding includes the model download so fallback works immediately" is amended by this ADR: the first run offers the download and lets the driver leave it for later.
