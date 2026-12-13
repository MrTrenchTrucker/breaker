# 00 — Executive Summary

**Breaker** is an open-source, privacy-first dictation system that replaces the
paid Whisper Flow — a **phone app + self-hosted server** that turns speech into
Whisper Flow-style formatted text, with CB-slang voice control.

**Status on main:** this summary describes the target system, not only what is
built today. Not built yet: server `training` and the phone's
`training-client` (each holds only a card, a README and a build file); part of `deploy`
(its eight scripts and their shared helpers, image recipes, compose file, env example and
secrets gate are built; the APK build + sign + serve step, the release manifest writer and
the key rotation are not); the web front end
beyond its sign-in page (no history view, APK or model hosting, or admin panel);
encryption of synced text (the app wires the `RecordKeys` port and seals every push
at the account's key version through it; Phase 19 gate not passed); on the
server, the transcription-service route; and wiring the server formatter into the
app (the sync queue is wired, but only in a debuggable build). The server's updates,
admin-roles, clear-store and agent-token create routes and its 90-day retention
purge are built. `docs/04-build-order.md` and each module card say what every
piece does today.

**Server-first (primary):** transcription AND formatting run on Local Server — the
user's already-operational CPU Whisper + LLM pipeline — over a VPN. The
app talks to Breaker's own `whisper-server` container (async job queue), which
forwards audio to the admin-configured transcription service — by default the
existing Whisper X container, which Breaker does not modify.

**On-device (fallback):** when the server is unreachable, sherpa-onnx
transcribes locally with a rule-based formatter — dictation never stops, and
everything syncs to the server when connectivity returns.

**Voice control:** "Breaker Breaker" wakes + auto-records; "And I'm Gone" sends.
Per-user trained KWS models (recorded in your own environment) are the upgrade
path. Shake and tap remain the manual fallbacks.

**Multi-user + web:** every user on the VPN gets an isolated account (first
account registered = **admin**). Every transcription syncs to the server —
encrypted at rest, so a passive admin browsing the database sees ciphertext,
not another user's notes — and is viewable/searchable/copyable from the web
front end on any device. That is the encryption-at-rest guarantee, not a
claim that no admin action or server compromise could ever expose a note;
see ADR-006 and ADR-018 for the limits that come with an admin's actual
capabilities (a forced account reset, control of the web FE's served code).

**Distribution:** the server hosts the Android APK and the on-device model, and
serves plain HTTP; TLS is the admin's choice via any reverse proxy (ADR-034). Updates check **once a day** for tagged releases (the
update endpoint reads a release manifest file), with an admin force-check button and signed-APK
verification.

**The look:** a **Trucking** design language — white/black/green, light + dark
modes, CB mic motif with a digital Cobra-style LED bar meter for state. The web
FE and Android app share one token set and look identical.

**Security (Security Review, two audits):**
- Base repo: **clean bill of health** with 4 fixes (no silent cloud fallthrough,
  delete the in-app updater, change package ID, pin Gradle SHA-256) + NOTICE
  file (licensing) [1].
- sherpa-onnx: **safe with 3 mitigations** — name models by release-asset id (upstream can re-point an id, so our own pin is the check) + verify our own SHA-256 pin and byte size — ADR-050: built, unit-tested, not tried on a phone, in the speech module and the registry; upstream's checksum.txt is advisory and never fetched on install; track decoder bug #3983; keep sherpa-onnx
  off the server's network-exposed path [2].
- Honest caveat: the forked base app has not passed its build and smoke test
  yet — Phase 0 is that gate [1][2].

**Key decisions (see 05):** Kotlin/native Android · swept OpenWhispr fork ·
sherpa-onnx on-device · reuse the existing server pipeline · server-primary with
local fallback · accessibility-service text insert with clipboard fallback · LLM + rule-based
formatting · FIFO transcription queue · encryption by default (per-user DEK,
password-wrapped) · admin-configurable transcription service · agent tokens ·
3-month retention · Trucking UI.

**Read next:** `01-requirements.md` → `02-system-overview.md` →
`ARCHITECTURE.md` → `07-ui-ux-look-and-feel.md`.
