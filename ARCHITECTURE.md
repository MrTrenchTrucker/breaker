# Breaker — Master Architecture

**Status:** Draft v0.5 · **Date:** 2026-09-29 · **Base:** swept OpenWhispr Android fork (com.edib.openwhispr)

---

## Executive Summary

Breaker is a privacy-first, open-source Android dictation app that replaces
**Whisper Flow** — with Whisper Flow-style formatting, hands-free CB-slang voice
control, and a self-hosted web frontend.

**Server-first (primary):** transcription AND formatting run on **Local Server** — a
100% operational CPU Whisper + LLM pipeline — over a VPN. The app points
at the existing **Whisper X** container. **On-device (fallback):** when the server
is unreachable, sherpa-onnx transcribes locally so dictation never stops.

**Hands-free voice control:** "Breaker Breaker" wakes + auto-records; "And I'm
Gone" sends. v1 uses streaming ASR + phrase matching; a per-user trained KWS
model (recorded in your own environment) is the upgrade path.

**Multi-user + sync + web:** every user on the VPN gets an isolated account.
Every transcription syncs to the server (even local-only mode) and is viewable,
searchable, and copyable from a **web frontend** on any device. The server also
hosts the Android APK, serves plain HTTP; TLS is the admin's choice via any reverse proxy (ADR-034), and pulls the latest tagged release from the user's local GIT server.

The codebase is a **modular monorepo** forked from the swept OpenWhispr Android
fork, rebuilt in **Kotlin / native Android**, with the Security Review's four security
fixes applied in Phase 0 [1]. Every module ships an `AGENTS.md` so the user's
agent lanes (Bug Hunt, Orchestration, Coding) can build each piece independently.

**Target device:** Samsung Galaxy S25 Ultra (16 GB RAM) - `small` model on-device (labelled Good). Parakeet (labelled Better) is decided as a second choice the user picks, built, unit-tested, not tried on a phone (ADR-050). `medium` possible. **Power:** high-power mode, phone plugged in (battery non-issue).

**Updates & admin:** the app checks **once a day** for newer tagged releases (the
update endpoint reads a release manifest file, `BREAKER_SYNC_API_MANIFEST_FILE`),
with a **force-check button** for admins. The **first
account to register** on the web FE is **admin by default** and can assign other
admins.

---

## Table of Contents

1. [Requirements](#1-requirements)
2. [System Overview](#2-system-overview)
3. [Repository Layout](#3-repository-layout)
4. [Android App Architecture](#4-android-app-architecture)
5. [On-Device STT Engine](#5-on-device-stt-engine)
6. [Server Transcription Service](#6-server-transcription-service)
7. [Transport & Fallback](#7-transport--fallback)
8. [Gesture, Voice Phrases & Overlay](#8-gesture-voice-phrases--overlay)
9. [Formatting](#9-formatting)
10. [Text Commit (Accessibility Service + Clipboard)](#10-text-commit-accessibility-service--clipboard)
11. [History, Sync & Web Access](#11-history-sync--web-access)
12. [Multi-User & Auth](#12-multi-user--auth)
13. [Voice Phrase Training](#13-voice-phrase-training)
14. [Distribution: APK, Certificates & Sideload](#14-distribution-apk-certificates--sideload)
15. [Deployment & Git](#15-deployment--git)
16. [Security & Threat Model](#16-security--threat-model)
17. [Build Order for Agents](#17-build-order-for-agents)
18. [Decisions & Risks](#18-decisions--risks)

---

## 1. Requirements

**Functional**
- F1. Dictate speech → **formatted** text. Server path is primary; on-device is fallback.
- F2. Server-first: when Local Server is reachable over a VPN, transcribe + format there.
- F3. On-device fallback: when the server is unreachable, transcribe locally (with
      rule-based formatting) so dictation never stops.
- F4. **"Breaker Breaker"** (voice phrase) → floating tile appears AND
      **recording starts automatically**. A **shake** only brings the floating tile
      up: it never starts recording and never opens the microphone, so a bump in a
      moving vehicle cannot start a recording. A tap on the tile starts recording.
      A shake works from any app and with the keyboard open, and keeps working
      whether or not the tile is on screen, for as long as dictation is switched on.
      A shake obeys the Wake Gesture setting: with it off, a shake brings nothing up.
      The setting has three choices: Keyboard only, Always, Off.
- F5. **"And I'm Gone"** (voice phrase) OR tap tile → stop + send → commit text to
      focused field.
- F6. If no text field is focused, or the accessibility insert is refused →
      copy to clipboard, with a confirmation: our toast on Android 12 and
      below, the system's own copy confirmation on Android 13+.
- F7. In-app transcription history with one-tap copy.
- F8. Whisper Flow-style formatting: numbered lists, punctuation, filler removal.
- F9. The send phrase "And I'm Gone" is excluded from the transcription (audio
      trimmed at phrase onset).
- F10. Settings: mode, model size, **one to three server addresses** (an
      ordered list, ADR-042, built; the phone holds no service API key, ADR-008), voice phrases on/off,
      shake on/off, formatting on/off, tile position, language.
- F11. On first open, the app shows a short welcome (its content is not fixed
      here), then asks for each permission it needs (microphone, display over
      other apps, notifications, accessibility service) on a screen of its
      own that says why it is needed, with a button to grant it.
- F12. High-power mode: the app detects Android power-saving state and prompts
      the user to enable high-performance mode. The battery-optimization
      exemption that keeps wake listening alive while the phone sleeps is
      explained at first start and can be revoked any time in Settings; when it
      is off, the app says wake listening may stop while the phone sleeps. The app
      also tells the user to set its battery use to unrestricted (the system's
      wording differs by phone maker), because a phone can stop listening for a
      shake in the background otherwise; shown at first start and in Settings.
- F13. **Sync:** every transcription syncs to the server — even local-only mode —
      pushed when connectivity returns. No data loss on offline dictation.
- F14. **Multi-user:** username/password accounts; each user's data (transcriptions,
      trained phrases, settings) is isolated.
- F15. **Web FE:** a website on Local Server where a user logs in and views, searches,
      and copies their transcriptions from any device on the VPN.
- F16. **Voice phrase training:** in-app flow to record the wake/end phrases in the
      user's environment; the server trains a per-user model; the phone downloads it.
- F17. **APK hosting:** the server serves the Android APK so users can download and
      sideload it easily.
- F18. **Certificates:** ADR-034 decides Breaker serves plain HTTP; TLS is the admin's choice via any reverse proxy (ADR-034). ADR-032 is superseded.
      The app trusts the certificates of the system and the ones the user installed on the phone.
- F19. **Deploy:** the Breaker server stack pulls the latest tagged version from the
      user's local GIT server.
- F20. **Daily update check:** the app checks once a day for a newer tagged release
      (the update endpoint reads a release manifest file) and notifies the user when one is available.
- F21. **Force check (admin):** the first registered user is admin and has a
      force-check button that triggers an immediate update check.
- F22. **Registration + roles:** the web FE shows a registration card on first
      login; the **first account registered is admin by default**; admins can
      assign other admins.
- F23. **FIFO transcription queue:** the server queues transcription jobs
      first-in-first-out — concurrent requests never hammer the CPU Whisper
      pipeline; one job at a time by default; an admin may allow up to N;
      never two jobs of one account at once; order preserved, restart-safe
      (ADR-052).
- F24. **Encryption by default:** transcriptions are encrypted at rest with a
      per-user key; the server stores ciphertext only and cannot read any
      user's notes in plaintext.
- F25. **Theming:** the web FE and app share a **Trucking** design language —
      white/black/green palette, **light + dark modes**, shared theme tokens
      (supersedes the earlier CB Radio amber palette).
- F26. **Admin-configurable transcription service:** admins configure the
      transcription service endpoint (Docker network, IP, or external URL) from
      the web FE, with a connectivity test. The server proxies audio to it, so
      service API keys never reach phones.
- F27. **Agent tokens:** admins generate scoped API tokens for AI agents; agents
      transcribe through the same FIFO queue and read their own result via
      `GET /v1/jobs/{job_id}`, same as any caller (ADR-015). Separately, when
      the owner already has a box keypair, the server seals a copy of the
      result to the owner's public key (ADR-018) and queues it in the owner's
      account, so it syncs in as an ordinary transcription the next time the
      owner **logs in** on any device (not merely "online" — conversion
      happens at login, and only the device that logs in first converts it).
      No Android app needed.
- F28. **Data retention:** transcriptions auto-delete after **3 months** on the server
      and **30 days** on the phone (its delete notes too, one 30-day window); audio
      files delete immediately once transcription returns (success or final
      failure); failed transcriptions auto-retry **3× at 10 s intervals**.
- F29. **Admin store management:** the admin panel can clear the transcription
      store per-user or for all users.
- F30. **Model hosting:** the Breaker container hosts the on-device model
      (licensing permitting) for download by the phone app.
- F31. **Agent admin capability:** agents holding admin-scoped tokens can reset
      user passwords (admin-only endpoint).
- F32. **Log policy:** logs record events per-user only — never plaintext
      transcriptions.
- F33. **Account management:** every user can log out; an **admin can delete
      another user's account** from the FE, removing everything it holds on
      every server part (ADR-066); an admin account cannot be deleted until its
      role is taken away, so the **last remaining admin can neither be deleted
      nor demoted** (prevents admin lockout). A user deleting their own account
      is not built in 1.0.
- F34. **User transcription management:** each user can delete their own
      transcriptions one-by-one or via a delete-all button, on the FE.
- F35. **Responsive web FE:** the container website renders landscape and
      portrait layouts based on device size/resolution (mobile-first
      breakpoints), matching the Android app's look.
- F36. **State indicators:** the CB mic glyph + level meter show transmission
      state — **green** = sent (copy confirmed), **orange** = server failed →
      local fallback, **red** = complete failure. While recording, the level
      meter lights the mic's grille slots from left to right, and the X
      (cancel) and the check (send) sit either side of the mic, each drawn at
      90% of the mic's full width (side bar included), about 8 dp from it
      (ADR-024).
- F37. **Microphone sharing:** when any other app or a phone call wants the
      microphone, Breaker releases it at once, with no prompt. Wake listening
      starts again only after the microphone has been free for 30 seconds in a
      row; a recording is never restarted on its own. A recording cut this way
      is transcribed, saved to history and copied to the clipboard, never typed
      into the field (ADR-022).
- F38. **Close the tile by dragging:** dragging the small tile shows a close
      target (an X in a circle) near the bottom of the screen; dropping the tile on
      it hides the tile. Dictation stays switched on, so a shake brings the tile back,
      and "Breaker Breaker" brings it back and starts recording (F4); opening Breaker from its icon
      shows it again. Switching dictation off stays in the notification and the app.
- F39. **Busy cue:** from the check tap until the final outcome the tile shows
      that the text is being processed: the ring takes a colour of its own and
      pulses on its own rhythm; there is no spinner (ADR-024).
- F40. **Loudness bar:** while recording, the meter in the microphone's grille follows how
      loud the voice is; the app works out the level from the audio it already
      receives and passes it to the tile (ADR-024).
- F41. **Hide without a keyboard:** the tile comes up by itself when a keyboard opens over
      an editable text field, while dictation is switched on. It goes away when the keyboard
      that brought it up goes; with the Wake gesture setting on Keyboard only it goes with the
      keyboard whoever put it up (ADR-024). A tile the user closes while that keyboard is up stays closed
      until the next keyboard session, and a shake still brings it back (F4, F38).
- F42. **Normal-looking text:** a transcript the speech engine prints entirely in
      capitals is turned into lower case, with the capital "I" restored, before it
      is formatted (ADR-023).
- F43. **Say where the model comes from:** the model step says that the speech model
      comes from the user's Breaker server, or from GitHub (k2-fsa/sherpa-onnx) when no
      server is set, and that the file is checked before it is used. The download notice
      names the source of that download at its start, and the model's row in Settings
      names it until the app ends. The size in the model step comes from the registry, the
      size in the notice from the source that was chosen (ADR-025, ADR-068). Built,
      unit-tested, not tried on a phone.
- F44. **App menu:** the app opens on Home. A menu button (three lines) at the top
      left of Home opens a menu with Settings, History, How it works and About;
      each one opens as a screen of its own, and Back returns to Home. Settings
      holds only settings, including the speech model download (decided, built, unit-tested, not tried on a phone: a section that lists both speech models, with download, delete and use-this-one, ADR-050); the first-run
      walk-through is not repeated inside it, and History is reached from the
      menu, not from Settings.
- F45. **Home mic works like the tile:** the mic on Home is the floating tile's
      mic, drawn and driven by the same code, sized so the whole Home screen
      fits without scrolling (from 585 dp usable height; not yet checked on the owner's phone), and shown as a button. One tap records; while it
      records the grille follows the voice level and an X (left) and a check
      (right) sit beside it, as on the tile. The check, or a second tap on the
      mic, ends the recording; the text is saved to history and copied to the
      clipboard. The X cancels, saves nothing and releases the microphone
      (ADR-026).
- F46. **Full-screen pages:** every app screen fills the whole screen in its own
      background colour, in light and dark mode, with no strip of another colour
      at the edges, and its content stays clear of the status bar and the
      navigation bar.
- F47. **Speech model choice (decided, built, unit-tested, not tried on a phone, ADR-050):** two on-device speech models, Good (`small`, 1 of 3 truck emoji) and Better (Parakeet TDT 0.6B v3, 2 of 3 truck emoji). The user picks one on first run or in Settings; both can be downloaded and deleted, and the model in use cannot be deleted. Each model has its own pin and its own third-party notice.

**Non-functional**
- N1. Dictation starts < 1 s after wake phrase (models preloaded where possible).
- N2. No telemetry; the app's network calls are to the Local Server and, once per
      model, the model download from the Local Server or, with no server set or the server not answering, from GitHub (F43, N3; ADR-068 Amendment).
- N3. Model files are found **by archive name** and checked before use against the SHA-256 and byte size their source
      gives [2]. The registry's own pin (release-asset id, SHA-256, size; ADR-050) decides for a file that GitHub gives no
      digest for, and its SHA-256 and size are tried first for a copy on the phone without a usable install stamp. Built,
      unit-tested, not tried on a phone; upstream's checksum.txt is advisory and never fetched on install.
      **ADR-068 and its Amendment (built, unit-tested, not tried on a phone or against a real server):** two sources, one resolved pin. With a server address set (saved, or seeded once from the served APK), the phone downloads from the owner's server: the server part `server_model_mirror` checks the upstream release once a day BY ARCHIVE NAME, integrity only (GitHub's published sha256, and that it unpacks with the registry's files inside the registry's limits; no quality test), and sync-api serves the copy and a manifest with no sign-in, rate limited per address. With no address, or a server that does not answer or has no copy, the phone finds the archive itself BY NAME in the registry entry's GitHub release and checks it against GitHub's published sha256 (no digest: only the registry's known asset id, size and sha256). Either way the phone checks the bytes against the resolved pin, and the loader then trusts the install stamp's own digest, so a later pin change never deletes an installed model.
- N4. Battery-friendly: sensor + overlay listeners idle when not dictating.
- N5. Android 11+ (min SDK 30), arm64-v8a primary target.
- N6. Audio never leaves the device in local/fallback mode (except user-initiated sync).
- N7. Server API is OpenAI-shaped but **asynchronous**: `POST /v1/audio/transcriptions`
      enqueues and returns `{ job_id, status: "queued" }`; the client polls
      `GET /v1/jobs/{job_id}` for the result. The endpoint lives on **Breaker's own
      `whisper-server` container**, which forwards audio to the admin-configured
      transcription service (default: the existing Whisper X container, which is
      not modified).
- N8. No silent cloud fallthrough: local mode without a model errors clearly
      (Security Review fix #1).
- N9. Formatting must be **non-destructive**: same meaning, only reformatted.
- N10. Voice-phrase false positives measured on device (target < 1/day).
- N11. High-power mode expected: the app verifies power-saving is off and warns if not.
- N12. Sync is idempotent (retries safe; no duplicate transcriptions).
- N13. Multi-user isolation enforced server-side (no cross-user reads).

## 2. System Overview

```
┌─────────────────────────────── PHONE (Android) ───────────────────────────────┐
│  phrases ──"Breaker Breaker"──▶ tile + auto-record                            │
│  phrases ──"And I'm Gone"──▶ core: stop, trim, send                           │
│  gesture ──shake──▶ tile · overlay ──tap──▶ record / tap──▶ send              │
│                                                                               │
│  audio ──pcm16/16k──▶ core DictateUseCase ──asks──▶ transport (probe)         │
│     ├─ server reachable ──▶ stt-server (Breaker whisper-server, via VPN) ──▶  │
│     │                        format (server LLM) ──formatted text──▶ commit   │
│     └─ server down ──▶ stt-ondevice (sherpa-onnx) ──raw text──▶               │
│                          format (rule-based) ──formatted text──▶ commit       │
│                                                                               │
│  commit ──accessibility insert──▶ focused field                               │
│       └── no field / refused ──▶ clipboard                                    │
│  history ◀── every transcription (text, source, timestamp)                    │
│  sync ──queue──▶ push to server when reachable (even local-only mode)         │
│  training-client ──record samples──▶ upload──▶ download trained model         │
│  auth-client ──login/register──▶ token for sync + training + STT              │
└────────────────────────────────────────────────────────────────────────────────┘
                              │  VPN (plain HTTP on Local Server; TLS only if an admin adds a reverse proxy - ADR-034)
                              ▼
┌─────────────────────────────── Local Server ──────────────────────────────────┐
│  proxy ── the one published port: routes each path to a service (ADR-055)     │
│  whisper-server ── /v1/audio/transcriptions                                   │
│  sync-api ── /v1/sync (push/pull transcriptions) + /v1/auth (users, tokens)   │
│  web-fe ── Debian container: website (view/search/copy) + APK hosting         │
│  model-mirror ── checked copies of the speech models, served by sync-api      │
│  training ── per-user voice phrase model training container                   │
│  deploy ── git pull (latest tagged from local GIT) · docker-compose           │
└────────────────────────────────────────────────────────────────────────────────┘
```

## 3. Repository Layout

Fork the swept OpenWhispr Android fork (package `com.edib.openwhispr` → **new
package id**, Security Review fix #3) → rename `breaker/` [1]. Apply Security Review fixes in
Phase 0: delete the in-app updater (#2), change package id (#3), pin Gradle
SHA-256 (#4), add NOTICE file (licensing) [1].

```
breaker/
├── MODULES.md
├── ARCHITECTURE.md
├── docs/  (00 exec summary · 01 requirements · 02 system overview
│          03 security · 04 build order · 05 decisions & risks
│          06 sideload & install how-to)
├── android/
│   ├── AGENTS.md
│   ├── app/                    # Android entry, DI wiring, Gradle
│   ├── ui/                     # screens: dictation, history, settings, auth, training
│   └── modules/  (core, audio, stt-ondevice, stt-server, transport,
│                  format, phrases, gesture, overlay, commit, history,
│                  settings, sync, auth-client, http, training-client, updater,
│                  crypto)
├── server/
│   ├── AGENTS.md
│   └── modules/  (whisper-server · sync-api · web-fe · training · deploy · model-mirror)
└── shared/
    ├── AGENTS.md
    └── modules/  (api-contracts · model-registry · format-prompts · ui-tokens · info-pages)
```

## 4. Android App Architecture

**Stack:** Kotlin + native Android (base repo is Kotlin/Android already). Gradle +
Android SDK. **Gradle distribution SHA-256 pinned** (Security Review fix #4) [1].

**Layering (hexagonal):** `core` (pure Kotlin ports + use cases, no Android
imports) · `ui` (views) · `modules/*` (adapters).

**Threading:** ASR inference is blocking → it runs one decode at a time on a single-slot
coroutine dispatcher, never the UI thread (`AGENTS.md` section 6). Audio capture runs on its own
thread at default priority, and a second thread hands the frames to their consumer.
Home's mic runs begin, cancel and finish on the single take worker (`HomeTakeAdapter`).

**Views (ADR-027):** every custom View in the ui render layer measures itself (`resolveSize`).
A View re-added on a redraw is removed from its old parent first. A maybe-unset value
(`lateinit`, `lazy`) is never passed eagerly. No redraw re-parents a view mid-gesture.
**Insets (F46):** bars and cutout are margins on a screen's root; the 16 dp gutter is padding,
applied once (`wiring/Insets.kt`); one content edge for every screen.

**Device proof (ADR-027):** JVM tests cannot see Android layout or lifecycle. A UI change to
layout, Views, redraws or lifecycle is proven on an Android 16 emulator before an APK ships:
upgrade and fresh install; heights 1500/1800/2000/2400 px and 1440x3120 at 560 dpi;
background/foreground, rotation, dark mode; full Home, no crash. The debug hook that pushes a
recording state into the mic (the emulator cannot record) is PLANNED.

## 5. On-Device STT Engine (fallback)

**Engine:** the base repo's **sherpa-onnx** (vendored from XIAOMI CORPORATION,
upstream Apache-2.0 — verified by Security Review; credited in NOTICE) [1].
- Already in the swept codebase → zero new supply-chain surface.
- whisper.cpp AAR remains a fallback only if we need features sherpa-onnx lacks.

**Models:** on-device ASR models carry **their own upstream terms** (outside the
Security Review audit) — record per-model license in the registry [1]. S25 Ultra (16 GB):
`small` default, `medium` possible. Download once -> verify against our SHA-256 pin -> preload [2].

**Decided (ADR-050), built, unit-tested, not tried on a phone:** two speech models. `small` is labelled Good (1 of 3 truck emoji). Parakeet TDT 0.6B v3 (sherpa-onnx int8, offline) is labelled Better (2 of 3 truck emoji). Parakeet is decoded once after the user stops, as `small` is today. The first-run step offers both and downloads the one the user picks. Settings lists both, with download, delete (never the model in use) and use-this-one. Each model has its own registry pin (our SHA-256, byte size and asset id). Upstream checksum.txt is advisory. The wake and send phrases run on the separate keyword model and do not read this choice. The registry entry, the pin and the offline recogniser for Parakeet are built, unit-tested, not tried on a phone, in the registry and speech modules (the native binding is compiled by the project's CI build against the sherpa-onnx library; real-phone memory is not measured). Built, unit-tested, not tried on a phone: the first-run second button, the settings section, the ratings display and the notices (the `android/ui` and settings modules). The app offers `small` and `parakeet`, and the screens download, pick and delete models.

**Security Review's sherpa-onnx audit (2026):** safe to use with **three mitigations**
[2]. Clean of malware/backdoors/phone-home; the vendored Kotlin bindings match
upstream signatures exactly [2]. **Known bug:** GitHub issue #3983 — an OOB
write in the offline transducer greedy-search decoder, reachable via a tampered
.onnx (model metadata parses vocab_size with no upper bound) [2]. Mitigations,
all adopted: (1) treat every .onnx as untrusted - name each model by release-asset id + verify against our own SHA-256 pin and byte size [2] (amended by ADR-050: upstream checksum.txt is advisory and never fetched on install; built, unit-tested, not tried on a phone); (2) retain the
transducer path but track #3983 and adopt the upstream decoder fix when it lands
— revisit (beam-search / non-transducer models) only if the fix doesn't land in
a reasonable window [2]; (3) sherpa-onnx stays OFF Local Server's network-exposed
path (server transcription uses the existing Whisper X container) +
network-isolated containers [2]. Honest limits: nothing compiled/run; ONNX
Runtime + ONNX not individually audited [2].

## 6. Server Transcription Service (primary)

**Reality:** Local Server's pipeline is **already 100% operational** — CPU Whisper,
diarization, and an **LLM endpoint** (`/v1/chat/completions`). The Whisper X
container is not modified by Breaker; the app never talks to it directly.

**The one gap (Security Review):** the review found no OpenAI-shaped, queued,
multi-user-safe transcription endpoint. Phase 4 closes it with
**Breaker's own `whisper-server` container** (built), which exposes
`POST /v1/audio/transcriptions` (async job enqueue) + `GET /v1/jobs/{job_id}`
and forwards the audio to the admin-configured transcription service (default
target: the existing Whisper X container). This also serializes concurrent
callers, which is the whole reason F23 specifies a queue rather than a direct
pass-through: a single CPU-bound inference backend serving multiple user
accounts, plus any agent tokens (F27), needs one caller at a time, not a race.

**Formatting:** after transcription, the server path calls the **existing**
`/v1/chat/completions` LLM with a strict formatting prompt (temperature 0,
plain-text output, structured/JSON mode off) → formatted text.

**Transport:** Plain HTTP; TLS is the admin's choice through a reverse proxy
(ADR-034). Short timeouts (connect 1.5 s) so an unreachable server is found fast.

**FIFO transcription queue (F23):** the transcription service is CPU-bound, so
concurrent requests would contend. A queue serializes jobs:
1. `POST /v1/audio/transcriptions` → enqueue → `{ job_id, status: "queued" }`.
2. By default a single worker processes one job at a time (strict FIFO, fair
   across users), calling the existing CPU Whisper pipeline. An admin may allow
   up to N jobs at once (`BREAKER_WHISPER_WORKERS`, 1 to 16) for a downstream
   with more capacity; never two jobs of one account at once, so each account's
   jobs still start in order (ADR-052).
3. `GET /v1/jobs/{job_id}` → `{ status: queued|processing|done|failed, result }`;
   a queued job also carries `queue_position` (1 = next) **only when the room is one (default)**.
4. The Android client polls until `done`, then commits the text.
Jobs are persisted (SQLite) so a server restart doesn't lose queued audio. No
priority in v1 — strict FIFO with one worker. Timeouts + failure states surface in the app
("queued…", "transcribing…").

**Retry + audio lifecycle (F28):** a failed transcription job auto-retries
**3× at 10 s intervals** before failing; the queued audio is held in the job
store only while the job is queued or running and is erased when the job
finishes (success or final failure) — audio never outlives its job on the
server (ADR-010).

**Configurable transcription service (F26):** the transcription endpoint is
**not hardcoded** — admins configure it in the web FE (name, base URL, optional
API key, enabled). It can be a container on the same Docker network, a service
reachable by IP, or an external URL. The admin panel includes a **connectivity
test** that probes the endpoint and reports reachable/unreachable. The queue
forwards jobs to the configured service; for transcription the Android app
always talks to the Breaker server, so transcription-service API keys never
reach phones and the FIFO queue works
regardless of which service is configured. Audio format: **WAV 16 kHz mono PCM**
— native to Whisper/WhisperX (MP3 would only add a lossy decode step).

**Status:** main holds the whisper-server source, with a main function, and it imports nothing from sync-api.
Its settings are the `BREAKER_WHISPER_*` variables: HOST, PORT, DB, FORWARDER_URL and RESULT_TTL_S. The host defaults to 127.0.0.1.
FORWARDER_URL counts while no service is saved on the admin page: whisper-server asks sync-api for the saved one before each job (ADR-008).
How the sealed copy reaches sync-api is OPEN until Phase 19/20
(ADR-018); the registry lists no whisper-server -> sync-api edge today. The token check is an HTTP contract (ADR-015, amended), not an import.

## 7. Transport & Fallback

**Default mode: SERVER-PRIMARY.** Probe Local Server (TCP connect, 1.5 s timeout,
TTL-cached 30 s) → reachable = server; unreachable = on-device fallback.
Re-probe on demand.
When the probe chose the server and the server attempt then fails (any failure, or
the engine throws a RuntimeException), the phone takes over once with the same audio and the text is
shown as the fallback (orange); if the phone fails too, the server's reason is
shown. Server mode never falls back; an interrupted take does not either (ADR-053,
proposed). A take that fails in Server mode is kept in memory for a short time and the
tile offers to send it again (ADR-054 F).

**Modes:** `server-primary` (default) / `local` / `server`. Local without a model
→ clear `LOCAL_MODEL_MISSING` error, no server attempt (Security Review fix #1) [1].

**Audio queue:** the app records the whole clip before the probe's answer
routes it, so no audio waits on a probe and none is dropped (ADR-002).

## 8. Gesture, Voice Phrases & Overlay

**Gesture (shake-to-wake):** `SensorManager` accelerometer; shake = high-pass
filtered magnitude threshold crossings in a 500 ms window. The detector stays
registered for as long as dictation is switched on, whatever the tile shows and
whether or not the keyboard is up; a detection always means "show the tile" and never begins a recording (F4). Only
switching dictation off, or the system stopping the app in the background (F12),
ends it.

**Voice phrases (CB slang):**
- **v1 mechanism — streaming on-device ASR + phrase matching.** sherpa-onnx ASR in
  streaming mode matches "Breaker Breaker" / "And I'm Gone" in the text stream.
  No training, no new dependency.
- **Upgrade path — per-user trained KWS model** (see section 13): the training
  container fine-tunes a small KWS model from the user's own recordings.
- "Breaker Breaker" (idle) → tile + auto-record (F4). "And I'm Gone" (recording)
  → stop + **trim audio at phrase onset** (F9) + dispatch (F5).
- **Wake listening:** while Breaker is armed, the microphone stays open for the
  word stream only, so the wake phrase can be heard; nothing is stored or sent
  until the wake phrase starts a normal recording. The Voice control switch
  (Settings, off by default) turns the wake phrase and the send phrase on or off
  together: off, neither is heard and touch is the only way. Built: the send phrase
  during a take, and the wake phrase while idle with the idle microphone listening
  it needs (ADR-056, accepted; unit-tested on the JVM, not tried on a phone). The
  row says listening may stop while the phone sleeps. A take started by the wake
  phrase has no time limit and may be sent by voice, with no extra setting. Android
  shows its microphone indicator the whole time (ADR-022, amended 2026-10-09).
- **Voice control is experimental in 1.0 (ADR-062, amended 2026-12-24):** the
  Settings row reads "Voice control (experimental)". The standard phrases
  download on Wi-Fi by themselves and on mobile data after one press of
  "Download phrases"; Settings always says whether they are ready,
  downloading or missing.
- **Microphone sharing (F37):** Breaker never competes for the microphone. When
  any other app or a phone call wants it, Breaker releases it at once, with no
  prompt and no retry while it is in use. Wake listening comes back only after
  the microphone has been free for 30 seconds in a row (the count restarts if
  it is taken again). A recording is never restarted on its own; a recording
  cut this way is ended, not cancelled: what was captured is transcribed, saved
  to history and copied to the clipboard, never typed into the field.
  The busy face (the tile's microphone with a red circle and slash) is a live
  reading of the microphone, not a flag that waits for a tap: while it shows,
  the app watches for the other app to let go, and clears the face by itself
  (ADR-037, built; a tap, the next take or the switch going off still clear it too).
- **Permissions (F11):** after the welcome, one screen per permission:
  microphone, overlay, notifications and the accessibility service. A screen after the
  accessibility one explains the keyboard tile; it asks for no new permission and leads to the
  same accessibility settings. The
  accessibility service has no system dialog to request; its screen leads the
  user to its Settings toggle instead (ADR-022). **High-power mode (F12):**
  verify power-saving off.
- **Screens (F44):** Home (on/off card, the tile's mic (F45), last transcript), plus Settings,
  History, How it works and About, each its own screen opened from the Home
  menu; Back from any of them returns to Home.
- **Defects (ADR-026):** the X and check not tappable while recording (blocker) have a cause found (the page scroll took a long press on a Home that did not fit one screen) and are fixed in code by PR #608 and PR #610 (2026-11-13); Settings narrower than Home on the phone (not reproduced on the emulator); the Home mic is handed the stored theme (`setTheme`, called from `LauncherEntry.kt` and `ActivityHelpers.kt`). The Home mic's busy and sending faces and the new transcript on settle are built in code (PRs #203, #205, #215; not confirmed on a phone).
- **Spoken Send (F5, ADR-029), built; it follows the Voice control switch, which is off by default:** app class `PhraseSendHandler` alone owns detector
  start/stop, the audio tee and the one-Send-per-take gate; a hit submits `finish(trimBeforeMs)`
  to the take worker. The app -> phrases edge lands with that code.

**Overlay (floating tile):** `WindowManager` + `TYPE_APPLICATION_OVERLAY` with `FLAG_NOT_FOCUSABLE` (Android 11+). Tile has no long press: a tap starts dictation, a drag moves the tile or hides it (F38); tapping it starts dictation in place, on the tile — no Activity opens, so the app the user is typing in keeps focus and the user's own keyboard stays up (ADR-022). The tile IS the **CB mic glyph** — tap to talk. While recording, a **level meter** lights the mic's grille slots from left to right, and an X (cancel) and a check (send) sit either side of the mic, each 90% of the mic's size and about 8 dp from it; the check (or the send phrase) sends (F36). A notice on the tile (a sentence from the app, such as a missing speech model) widens it for a moment: it collapses back to the small tile on its own after 4 seconds, and a tap anywhere on it collapses it at once; the timer is the app's, the tile has no clock. Dragging the small tile shows the close target (F38). After the check tap the tile shows a busy cue until the outcome (F39), the level meter follows the voice level (F40), and the tile may hide while no text input is in use (F41, ADR-024). The overlay module also provides the same mic for an app screen, with no window, no drag and no notice strip; the app places it on Home (F45, ADR-026). Permission set: `SYSTEM_ALERT_WINDOW` (tile), mic, internet, foreground service, notifications (F11), plus the accessibility service — a Settings toggle onboarding leads the user to, not a runtime prompt (ADR-022) [1].

**Busy face (ADR-037, built):** when another app or a call holds the microphone, the tile shows the busy face (the microphone with a red circle and slash). The face is a live reading of the microphone, not a flag that waits for a tap. While it shows, the app watches for the other app to let go and clears the face by itself. The watcher is a port of the audio module, the app owns the face, and the overlay only draws it when the app asks, so the overlay does not change. The tap, the next take and the switch going off still clear the face as before. The watcher is proven on the JVM against fakes; the platform reading is not yet tried on a phone.

**Keyboard tile (F41, ADR-024):** the show and hide decision is the pure function `decision` in
`KeyboardTileDecision.kt`. It takes whether a keyboard window is open, whether an editable field
is focused, whether the session raised the tile, whether the user closed it during the session,
and two times, and returns Show, Hide or NoOp. A keyboard window with an editable focus shows the
tile unless the user closed it in that session; a keyboard window with no editable focus leaves it
as it is; no keyboard window hides the tile when the session raised it, and with the Wake gesture
setting on Keyboard only also a tile that the opened app or a shake put up. A reading within 250 ms
of the last acted change is held, and the newest held reading is acted on once when that window ends.
The readings come from the accessibility service on each window
event: the keyboard window is an input-method window in the window list, and the field is the
input-focused node's editable flag. No text is read. A keyboard show goes through the same check as a
shake (dictation switched on and no take in flight). A hide that comes during a take is held and
applied once when the take ends, if the keyboard is still gone. A keyboard show drops a held hide.
A reading held when a take starts is acted at once, and a hide it brings is held to the take end.
The bottom inset is not an input of the decision.

## 9. Formatting

**Whisper Flow-style formatting (F8):** raw dictation → clean structured text.
- **Server path:** existing LLM (`/v1/chat/completions`) with a strict
  non-destructive prompt (temperature 0, plain-text output — structured/JSON
  mode off, per shared/format-prompts). Prompt in
  `shared/format-prompts`.
- **Local path:** deterministic rule-based formatter (regex grammar for
  enumerations, casing, filler removal).
- Golden test: "I have 3 things... one is file a, two is file b, three is file c"
  → numbered list. Diff-check test enforces N9.

## 10. Text Commit (Accessibility Service + Clipboard)

**CommitService** — *text commit*, not "injection."
1. Focused editable field found → the accessibility service (`AccessibilityService`)
   inserts the text (`AccessibilityNodeInfo.ACTION_SET_TEXT` merging with the
   existing text at the cursor; `ACTION_PASTE` is not used, ADR-049).
   `ACTION_SET_TEXT` replaces the node's whole text, so the merge is the
   service's own job: read the current text + selection, build the new text,
   set it, then place the cursor after the inserted text.
2. No focused field, or the insert is refused → clipboard copy, with a
   confirmation: our toast on Android 12 and below, the system's own copy
   confirmation on Android 13+.
3. Optional preview before send.

## 11. History, Sync & Web Access

**History (Android):** SQLite through the history module's own adapter on the platform API (no Room). Rows: id, text, raw_text, source
(`local`|`server`), model, duration_ms, created_at, audio_path (optional). What
is still to push lives in the sync module's own queue, not on history's rows.
Tap-to-copy, search, delete.
List: cards newest first, Load more after 50, each folded to 6 lines; only a longer card gets
Show all / Hide (the first-card stretch is fixed in main: the render layer's empty views are platform Space views).
OPEN robustness defect H: a stored history row whose `source` is neither `local` nor `server`
makes `TranscriptionRow` throw `MappingFailure`, which crashes the activity at launch; where such a row
comes from is unknown.
**On-phone data (ADR-028, accepted):** model, settings and history are app-private; an update
must keep all three. An in-place 6 to 8 update keeps them (emulator test); APKs 1-5 had different signing keys, so 5 to 6 needed an uninstall (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`); APKs 6, 7 and 8 share certificate a8225bc3. The project owner's loss is not reproduced. An uninstall removes everything (project owner, ADR-028 Decision 2); the manifest change that stops Auto Backup restoring data is BUILT (`allowBackup=false` and rules files that exclude every domain).

**Sync (F13):** a sync queue pushes pending transcriptions to the server whenever
it is reachable — **even if dictation ran in local-only mode**. Idempotent
(N12): the server dedupes on the pair (client id, `key_version`) — a repeat of
the same pair is a no-op, and a re-key's higher `key_version` at the same
client id atomically replaces the stored record rather than being treated as
a duplicate push (ADR-006). No data loss on offline dictation. Auth via user
token (section 12). **Release APKs: sync is on** since Phase 19 was
signed off on 2026-12-24. Two steps run outside a sync run, whatever the switch
says: right before its request a password change saves the waiting agent results
as sealed history rows, and the re-key finish seals the account's older rows on the server again with the current key.

**Several devices (ADR-035): server side built, phone pull built and on in every build:** the server is the source of
truth for an account's transcriptions. Each device pushes its queue, then pulls
the rows the other devices recorded. A delete on any device reaches every
device, and a device applies a pulled delete through the history module. The
phone's sync module has the pull (`PullCycle` and its wiring in the app), and it runs after
each push drain, in every build.

**Web FE (F15):** a Debian container website where the user logs in and views /
searches / copies their transcriptions from any device on the VPN. Data is
pulled from the same sync store. This makes "copy what I said earlier" easy from
a computer — no phone needed. A take spoken on the website's own microphone is stored in
the user's History like an app take (sealed with the user's key in the browser,
ADR-067), and the page says whether the save worked. The website's How it works
page and the app's How it works screen read one shared source,
`shared/modules/info-pages` (ADR-065); the app plays the same GIFs (ADR-069). About is one shared structure
for the app and the website, all licensing only under its Open source licenses button (ADR-069). Decryption happens **in the browser** (client-side
JS) with a key derived from the user's password — the server stores no
plaintext and never receives the password or the KEK over the wire (F24,
ADR-006). That is not the same as "cannot decrypt under any circumstance",
and for the web FE specifically it is not the same as "a compromised server
can't get the password either" — that JS is **served by this same server on
every login**, so a compromised server can serve a version that captures the
password directly; see §12 and ADR-006 for the honest guarantee, which draws
that line explicitly. Queued audio, and a completed job's result until it is
fetched or 24 hours old, persist in `whisper-server`'s SQLite store (ADR-010
for the audio; ADR-018 for the result) — neither is "server memory only";
see ADR-018 for the full at-rest statement.

**Theming (F25):** the web FE and app share a **Trucking** design language —
white/black/green, modern but not futuristic, inspired by 18-wheeler door
logos. Light + dark modes. Shared theme tokens (CSS variables / plain Kotlin
values) live in `shared/ui-tokens`:
- **Light:** `bg #FFFFFF · surface #F4F6F4 · text #111417 · primary #1E7A46 ·
  danger #C0392B · trim black`
- **Dark:** `bg #0E1113 · surface #161B1E · text #F2F5F2 · primary #2E9E5B ·
  danger #E74C3C`
- **Type:** Anton/Oswald display (condensed, truck-lettering) · Inter body ·
  JetBrains Mono for IDs/timestamps
- **Responsive (F35):** mobile-first breakpoints; bottom nav on phones, sidebar
  on desktop; the Android app consumes the same tokens so both look identical.
- **CB mic motif + state colors (F36):** the CB mic glyph is the favicon, the
  floating tile, and the web FE's hero card (ComfyUI art: flat vector, white/green
  + black-outline variant). A digital Cobra-style **level meter** (segments
  filling with audio level, in the floating mic's grille on Android) shows
  state: **green** = sent (copy confirmed), **orange** = server failed → local
  fallback succeeded, **red** = complete failure. Full spec in `docs/07`.

**Retention (F28):** transcriptions auto-delete after **3 months** on the server and **30 days** on the phone; the phone keeps 30 days of its own delete notes (tombstones) too, sharing one 30-day window. The admin panel can clear the store per-user or for **all users** (F29).
Deletes are meant to propagate via tombstones so the phone and web FE stay consistent
(built; on the phone only while sync is on).

- History order (ADR-061): every History screen, in the app and on the website, shows the newest take first, by the time the take was spoken (the `created_at` stamp inside the encrypted body). The server list keeps change order for the sync cursor; the clients sort.

## 12. Multi-User & Auth

**Accounts (F14):** username/password registration (one-time). Any user on the
VPN can use Breaker. Each user gets an isolated namespace:
- Transcriptions (DB rows scoped by user_id)
- Trained phrase models (per-user files)
- Settings / API tokens

**Auth:** server issues a token (session/JWT) on login; the Android app stores it
in a file sealed under an Android Keystore key, built (never plaintext). The web FE uses the same auth. All
server APIs (sync, training, STT) require a valid user token. **Isolation is
enforced server-side** (N13) — never trust client-side scoping. The job
API (whisper-server) is ruled to ask sync-api whether a token is live and to fail closed
(R31, ADR-015). The sync-api token-check routes and the service key are built, and whisper-server's client is built and used by both job routes.

**Several devices and sign-in from the website (ADR-035, ADR-036; built: the sign-in hand-off routes on the server, the website page, and the device lists on the website and in the app):**
an account may use several devices. Signing in on the Breaker website hands the
login to the app automatically, and a new device gets its keys sealed from that
sign-in, so the password is typed once, on the website. The website lists the
devices with a sign-out for each one. A wrong-password limit (5 tries, then a
15-minute wait, which the admin can turn off) is built on the server (ADR-036).

**Session lifetime (ADR-031):** a session token expires 30 days after its last
use, and every authenticated use moves the expiry to 30 days from that moment.
An admin can still revoke a session at once. A user who loses a phone has to do
nothing: its credentials stop working after 30 idle days and the user signs in
again. Agent tokens keep their own optional expiry (F27).

**Signed out (ADR-033):** when there is no live session (a fresh install, an
expired or revoked session, or a key the server refused) nothing forces the
user anywhere. The app keeps working offline exactly as it does today, and the
Settings tab shows a quiet notice with a way to sign in.

**Onboarding:** register → download APK → sign in (on the Breaker website, which hands the login to the app: ADR-036, built) → train phrases → grant permissions → enable high-power mode → GTG.

**Roles (F22):** two roles — `admin` and `user`. The **first account to register**
is **admin by default**. Admins can: assign/revoke admin on other accounts,
trigger an immediate update check on their own device (Home menu → About → Check for updates — the same daily-poll endpoint, called on demand; this is not a push to other users' devices), and see server health. Users have
isolated data and no admin powers. Roles are stored server-side and enforced by
the API (N13). **Registration closes after the first account** (ADR-043). Built on the
server: while no account exists the first sign-up is taken without a code and becomes
the admin (ADR-064); after it, the admin's `registration_open` switch (default closed
once any account exists) decides, with a 403 `registration_closed` while it is off.
Until the first account exists, whoever opens the address first becomes the admin, so
the install script asks the owner twice to make it. The phone shows
"Registration is closed." on that 403 (built, not run on a device).

**Encryption by default (F24):** every transcription is encrypted at rest with a
per-user key — the server stores **ciphertext only**, so a passive reader of
the server (an admin browsing rows, an agent with server access, a database
snapshot with no cracking attempt behind it) cannot read another user's notes
in plaintext.
- **Registration:** the **client** derives one Argon2id output from the
  user's password and a random salt, and HKDF-splits it (distinct labels)
  into a KEK — which never leaves the client — and an auth verifier, the
  only password-derived value the server ever receives. **Registration
  itself creates no DEK and no box keypair**; the server never generates the
  DEK, never derives the KEK, and never sees the password. The DEK and the
  ADR-018 box keypair are generated only at the first-login bootstrap below,
  which is a separate step because it ships in a later phase (Phase 19 vs.
  Phase 11 for registration itself — docs/04) — see ADR-006.
- **First login after registration (bootstrap, ADR-006):** the client
  generates a random 256-bit DEK, wraps it with the KEK it just derived,
  generates an X25519 box keypair, wraps the box private key with the
  (unwrapped) DEK — not the KEK — and uploads all three wrapped/plain values
  once. The same step also migrates any transcription the account synced
  before this bootstrap ran (see the Sync note below) from server-side
  plaintext to ciphertext.
- **Login (phone or web FE), once keys exist:** the client asks for the
  account's salt + KDF parameters, re-derives the same KEK + auth verifier
  locally, and sends only the auth verifier. On success the server returns a
  token plus the account's wrapped keys (`wrapped_dek`, and the ADR-018
  `wrapped_box_privkey` + `box_pubkey`); the client unwraps the DEK locally
  with the KEK and encrypts/decrypts transcriptions with AES-256-GCM.
- **The honest guarantee (ADR-006) — different for Android and the web
  FE:** the server stores no plaintext and never receives the password or
  the KEK over the wire. For **Android**, whose key-handling code ships
  inside a signed APK, that means whoever obtains the stored verifier hash
  or a wrapped DEK (a DB/backup breach, a log line) can only test password
  guesses **offline**, one Argon2id run per guess, at the account's stored
  KDF cost. For the **web FE**, the browser downloads that same key-handling
  JavaScript from the server on every login, so a compromised server (or
  anyone with write access to the web-fe container) can serve a version that
  sends the password, the KEK or the unwrapped DEK home directly — no
  guessing required. Protection scales with the password's strength times
  Argon2id cost only against a passive reader of the server; it says nothing
  against a server that can change what it serves. This repo ships no rate
  limiting or account-enumeration defense to make guessing expensive either way (auth hardening is explicitly
  out of scope, except the sign-in limit of ADR-036: 5 wrong passwords, then a 15-minute wait, built on the
  server; docs/01, docs/05).
- **Tradeoff:** a password change re-keys every time — new DEK, new box
  keypair, new `key_version` — and the client re-encrypts and replaces every
  record still below that version (ADR-006). That bounds, but does not
  erase, exposure from an old database/backup copy that still holds the
  previous wrapped DEK and salt: cracking the old password from that copy
  still yields whatever it protected as of that copy, but it stops yielding
  anything synced after the account's next password change, because that
  change generates keys the old copy never saw. The cost is real too: every
  password change re-encrypts all of the account's stored transcriptions
  (bounded by the 3-month retention). An admin/agent-scoped reset without the
  old password deletes the account's existing transcriptions outright rather
  than pretending to recover them, and — because password change always
  re-keys — the account's very next password change afterward rotates the
  DEK and box keypair the same way any other password change does, rather
  than needing a special case to avoid leaving whoever completed the reset
  with permanent access — see Admin capabilities below and ADR-018.

**Agent tokens (F27):** admins generate scoped API tokens (name, optional
expiry, owner account) in the web FE. Agents use the token to call the same
transcription API — `POST /v1/audio/transcriptions` + `GET /v1/jobs/{id}` —
through the same FIFO queue, and read their own result exactly like any other
caller (ADR-015's job contract is unchanged). Tokens are revocable; leakage is
a documented risk (R23). **Token scopes (D29):** `transcribe` (default) or
`admin`.
Separately, because an agent token holds no password and so cannot derive the
owner's KEK/DEK, `whisper-server` also seals a copy of the completed result to
the owner's box public key (ADR-018) and hands it to `sync-api`'s
pending-sealed store — **only once the owner has one**; an owner who has
never bootstrapped (or is mid-reset, ADR-018) simply gets no sealed copy,
and the agent still reads its own plaintext result normally. The owner's own
client unseals it on next login, or right before a password change, re-encrypts it under the normal per-user
DEK, and uploads it through the ordinary sync path — that is how it "appears
in the web FE like any transcription." This protects a **stored** copy from
**read-only** exposure; it is not a defense against whoever controls the
running server or has database write access, who can also forge a sealed
row the owner's client will convert without review (ADR-018, T26).

**Admin capabilities (F31):** admins — including agents holding admin-scoped
tokens — can trigger an account reset (`POST /v1/admin/reset-account`). The
server deletes that account's keys, deletes its transcriptions outright (R20
— they cannot be decrypted by anyone once the keys are gone, so there is
nothing left to "recover"), deletes any still-unfetched pending-sealed rows
for it, revokes its tokens, and issues a one-time reset code (≥128 random
bits, single use, 24-hour expiry) for the admin to pass to the user out of
band. Whoever presents that code first to `POST /v1/auth/complete-reset`
chooses the new password and generates the fresh keys **on their own
device** — in the normal flow that is the user, and the admin does not set
the password, but the code itself cannot distinguish "the user, promptly"
from "the admin, before handing it over," so this repo does not claim the
admin can never be the one who completes it. What bounds that risk is not a
claim it can't happen: password change always re-keys (ADR-006) — there is
no lighter re-wrap path to carve a reset-specific exception out of — so the
account's very next password change, whichever one that is, generates a
**new** DEK and box keypair and re-encrypts whatever the account has synced
since the reset. Whoever held the reset-era keys loses access from that point
on only if the change is made by someone who does not pass the new password
back to them, in practice the user's own change; a change made by the admin
keeps the admin's access, and shows the user a "keys last changed" date they
don't recognise. "The old password stops working" fires on
every reset, legitimate or not, so it is not a signal a user can act on;
instead, the app and the web FE show "this account was reset on \<date\>" when
the account's `reset_at` is new to that device, and "keys last changed on
\<date\>" when its `rekeyed_at` is new, each on its own, because the server-side reset record is
something an admin can't quietly suppress the way a working old password
could imply "nothing happened." See ADR-018 for the full flow.

**Account management (F33, ADR-066):** any user can log out. An admin deletes another
user's account from Admin > Users (confirm under the button; it cannot be undone): sync-api
removes the account, its keys, sessions, tokens, transcriptions and devices, and asks the
speech queue and the training server to remove its jobs, recordings and models. Nobody can
delete their own account, and an admin cannot be deleted until another admin takes the role
away, so the **last remaining admin can neither be deleted nor demoted**. A phone of a
deleted account is signed out; what it holds locally stays on it. Each user can
delete their own transcriptions one-by-one or with a delete-all button (F34);
deletes are meant to propagate via tombstones (built; on the phone only while sync is on).

An account delete ends the account's sessions and tokens, asks the speech queue and the
training server to erase it (`POST /internal/v1/account-erase` on each, with the service
key), removes the account only when each asked part answers, and asks them once more; what
stays open is asked again every 5 minutes. With training switched off it is refused unless
there has never been a recording and the training address is silent or says that all is erased (`BREAKER_TRAINING`, `BREAKER_SYNC_API_TRAINING_URL`, and
`BREAKER_SYNC_API_TRAINING_DATA` from the deploy scripts). A backup made before the delete
still holds the account.

## 13. Voice Phrase Training

**Why server-side:** sherpa-onnx is inference-only — the phone can record but not
train a KWS model. The **training container** does the heavy lifting.

**Flow (F16):**
1. In-app "Train my phrases" flow: user records the wake phrase and end phrase
   (e.g., 10–20 samples each) in their current environment (car, home, noisy cafe).
2. Samples upload to the training container (with user token).
3. Training container fine-tunes a small per-user KWS model (sherpa-onnx KWS
   toolkit / k2-fsa training recipes).
4. Phone downloads the trained model, SHA-256 verified, and uses it for phrase
   detection (upgrade path in section 8). Until trained, or with no server, the default keyword model is used (ADR-051).

**Privacy:** voice samples are user-scoped and stored in the user's namespace;
deletable by the user.

**Compute (D26):** KWS fine-tuning is small — **CPU is the default path**;
confirm the model size in Phase 13. If GPU training is required, the training
container registers with the local inference engine and uses **Local Inference**
(FIFO multi-agent, Fast Lane priority) for GPU job management.

**Decision (ADR-051, accepted, partly built):** this section is accepted as the design for
training option A. ADR-051 adds the phone install and fallback (a verified user model is installed as
its own keyword model; any failure uses the default keyword model), the delete action, and the build
order: the phone side first, then the shared API contract, then the server container. The phone side,
the API contract and the server side are built, and one phrase training ran end to end between a phone
and a real server.

## 14. Distribution: APK, Certificates & Sideload

**APK hosting (F17):** the server serves the signed Android APK (built from the
latest tagged GIT release) so friends/family download it straight from the web FE.

**Certificates (F18, superseded by ADR-034):** ADR-034 decides Breaker serves plain HTTP; TLS is the admin's choice via any reverse proxy. ADR-032 is superseded. The app accepts a plain http address only for the configured server (built: cleartext is permitted in the manifest and the network config, and plain http to every other host is refused in code); it trusts the certificates of the system and the ones the user installed on the phone. The Settings screen stores the address and shows the settings line about plain http.

**Sideload (Android):** the user enables "install unknown apps" once (Samsung:
Settings → Security & privacy → Install unknown apps → allow from this source),
then installs the APK. Honest note: pairing is superseded by ADR-034; no certificate authority is needed; Android still shows a standard "unknown app" prompt on first install of a sideloaded APK - that's normal and expected for self-hosted apps.

**Full how-to:** `docs/06-sideload-and-install.md`.

**Update mechanism (F20, F21):** the app checks `GET /v1/updates/latest.json`
**once a day** (and on demand via the admin force-check button). The endpoint
reads a **release manifest file** named by `BREAKER_SYNC_API_MANIFEST_FILE`. When a
newer version exists:
1. The app notifies the user ("Breaker 1.2.0 is available — update?").
2. On confirm, it downloads the **signed APK**. For an https address the APK address is trusted by the phone's normal trust. ADR-034 decides that a plain http address is allowed too, because the update host is the configured server. The cleartext switch and the address rule are built, and so are the update check, the APK download with its SHA-256 check and the signature check; the install through the system installer, the daily timer and the app wiring are built as well. An update over an older app from inside the app ran on the emulator; none of it has run on a phone.
3. It verifies the APK **signature + SHA-256** (published on the endpoint).
4. Android installs over the existing app — same package ID + signature →
   treated as an update, **data/settings preserved**.

This is Security Review fix #2 done right: the broken updater (pointed at the original
author's releases, plaintext signing key) is deleted [1], and the new one points
at OUR server with the signing key stored securely (never in git) [1].

**Model hosting (F30; built, unit-tested, not run on a real server):** server/modules/model-mirror keeps
verified copies; sync-api serves them with no sign-in, rate limited per address; a phone with a server
address downloads from it, and a phone without one (or whose server does not answer) downloads from
GitHub by archive name against GitHub's digest (ADR-068 and its Amendment; ADR-025 amended 2026-12-24).
**Undoing a bad release (D28, superseded 2026-11-18):** the phone has no way back to an older build.
Decided 2026-11-18 by the project owner: no button and no action on the phone for it.
A bad release is undone by a server re-offer of an older build under a higher version
code; the phone takes it as an ordinary update. The phone code that held such an offer
is removed.

## 15. Deployment & Git

**Deploy (F19):** the Breaker server stack (docker-compose: whisper-server,
sync-api, web-fe, training) **pulls the latest tagged version from the user's
local GIT server** on deploy. Tagged releases → build → serve. Rollback = deploy
previous tag.

**Containers:** each service is a container; the web-fe is a **Debian-based**
**Bind rule:** the server container binds either the VPN interface address or
a private-network address (RFC 1918 IPv4 - 10/8, 172.16/12, 192.168/16 - the
100.64/10 carrier-grade NAT block, fd00::/8 IPv6 ULA, or loopback 127.0.0.1 / ::1).
It never binds a public address, and it never binds 0.0.0.0 / ::. (ADR-042.)
The server enforces part of this: sync-api refuses a wildcard on the internal host, and refuses
a public wildcard only when its port equals the internal port, but otherwise binds whatever
`BREAKER_SYNC_API_HOST` names (default 127.0.0.1); whisper-server binds 127.0.0.1 by default.
`vpn-bind.sh`, the verify-only check, is built, and `install.sh`, `update.sh` and `rollback.sh` run it.
Internal listeners (the token-check routes) bind to loopback or the stack's
internal network only, never the VPN interface. Breaker serves plain HTTP; TLS
is the admin's choice through a reverse proxy in front of it (ADR-034).
API keys + user tokens never in git.

**Mirror:** after a GitHub main merge, sync the private mirror's `main` only; a full mirror
force-resets its `module/*` branches holding unpushed work.

**APK signing (ADR-063, proposed):** a release uses two keys, never one, and each server has its own pair. (a) The Android APK signing certificate signs the APK; it is what Android checks when an update installs over an installed app. (b) The Ed25519 update-manifest key signs the update manifest, which the app verifies itself; android/modules/updater SignatureCheck pins a list of raw 32-byte public keys. The server makes both keys once, in `/etc/breaker/release-keys` by default, and they stay there; the project holds no key that a server or a phone trusts. The GitHub release of an app tag holds an APK without a signature and without an update key, plus its SHA-256. CI builds the APK on the tag with no restored build cache and publishes both files only while the tag points to the commit of the run; a published file is never replaced. At install and at update the server fetches it, checks the SHA-256, adds its own public key as `assets/update_keys.txt`, signs it, writes and signs the manifest, and serves both. The SHA-256 comes from the same place as the APK, so it proves an undamaged download and not who made it. The manifest carries only the digest and the signature. A phone takes updates only from the server it installed the app from; moving it to another server takes one uninstall and install. Lost keys cannot be made again. Procedure in the Release keys subsection of the deploy card.

**Update endpoint:** `sync-api` exposes `GET /v1/updates/latest.json` (sole registered owner per modules.toml/its own AGENTS.md — both `updater` and `web-fe`'s cards explicitly disclaim owning it), which reads a release manifest file named by `BREAKER_SYNC_API_MANIFEST_FILE` and returns version, version_code, APK URL, SHA-256, signature, and notes.

## 16. Security & Threat Model

**Security Review verdict (swept 2026):** base is safe to build on — no malware,
obfuscation, backdoor, hidden exfiltration, or prompt-injection; permissions
minimal; no hardcoded secrets; recordings app-private; provenance two real
developers over 6.5 months [1].

**Four fixes (Phase 0):** (1) no silent cloud fallthrough [1], (2) delete the
in-app updater [1], (3) change package id [1], (4) pin Gradle SHA-256 [1].

**Licensing:** NOTICE file crediting XIAOMI CORPORATION (vendored sherpa-onnx,
upstream Apache-2.0) + upstream OpenWhispr authors; state modifications; keep
Apache-2.0 — cannot relicense a derivative closed [1]. Runtime ASR models carry
their own upstream terms [1]. Decided (ADR-050), built, unit-tested, not tried on a phone: Parakeet TDT 0.6B v3 is CC BY 4.0, so its attribution text is in NOTICE item 11 and under About's Open source licenses button (ADR-069; About itself names the model only), and no terms of use may restrict the model files.

**Caveat (Security Review):** code was never built or run — Phase 0 includes a build +
smoke-test gate [1].

**New attack surface (multi-user + web + sync + training):**
- Cross-user data access → server-side isolation (N13), token auth.
- Training samples exfiltration → user-scoped storage, TLS, token auth.
- Sync replay/duplication → idempotent sync (N12).
- Web FE XSS → standard web hardening (CSP, escaping).
- T17. **Key management / DEK compromise** — DEK wrapped by a client-derived
      KEK (Argon2id, ADR-006); server never generates or stores a usable key.
      A stolen DB/backup still lets an attacker guess the password offline at
      Argon2id cost — that is the honest limit of ADR-006, not a gap unique to this
      threat (F24).
- T18. **Queue abuse / DoS** — FIFO worker and job size caps are built;
      per-user rate limits are built (T18): `BREAKER_WHISPER_USER_RATE_LIMIT_PER_MIN`
      optional, off when absent, whole number 1..10000, fixed 60 s window per account,
      429 with `Retry-After` before the upload is read (`UserRateLimit.kt`,
      `TranscriptionRoutes.kt`, `WhisperConfig.kt` in the whisper-server module).
- T19. **Agent token leakage** — scoped, revocable tokens (F27). An optional per-token
      request limit is built in whisper-server: off unless the admin sets it.
- T20. **SSRF via transcription service config** — admin-only config; URL
      validation on save, and for a saved service a check of the address its name
      leads to at the moment of the connection, for jobs and for the
      connectivity test (F26, ADR-008).
- T21. **Tampered model / transducer OOB write (#3983)** — models named by
      release-asset id, with our own SHA-256 pin and byte size verified (ADR-050; upstream's list is advisory and never fetched on install; built, unit-tested, not tried on a phone); from ADR-068 and its Amendment the phone takes the owner's server copy when a server is set (the server verifies upstream's published sha256 and the archive's file list and limits) and otherwise the GitHub asset found by name with GitHub's published sha256 (no digest: only the registry's known asset), and verifies the bytes against that resolved pin and unpacks within the registry's limits; track the
      upstream decoder fix [2].
- T22. **Plaintext leakage via logs** — log policy: events only, per-user, never
      plaintext transcriptions (F32).
- T23. **Store-clear abuse** — admin-only endpoints + confirmation; audited (F29).
- T25. **Offline password guessing (Android)** — the auth verifier hash and the wrapped
      DEK are both offline-guessable at one Argon2id run per guess (ADR-006
      parameters), for **Android**, whose key-handling code is in a signed
      APK the server cannot change. No account-enumeration defense is
      implemented beyond the per-address rate limits on the open sync-api
      routes (ADR-041, Updates of 2026-11-11), and brute-force protection
      is explicitly out of
      scope (docs/01, docs/05 — read as covering enumeration too, though
      neither list names it; session expiry is not out of scope any more,
      ADR-031) and T18's per-user rate
      limits do not apply to unauthenticated auth endpoints. ADR-036 plans a
      wrong-password limit on sign-in (5 tries, then a 15-minute wait); it is
      built on the server. Mitigations: an
      enforced Argon2id floor (server- and client-side, ADR-006) and a
      12-character minimum password. A raw (unhashed) leaked verifier is a
      stronger threat than guessing — see T27.
- T26. **Sealed-box owner-key substitution** — anyone with database write
      access (an admin, or an agent given server access) could replace an
      account's `box_pubkey` and silently redirect future agent-token
      results, or insert a forged row directly into the pending-sealed store
      that the owner's own client converts into an ordinary-looking
      transcription with no review (ADR-018). No integrity binding exists on
      the stored key in v1, so the swap cannot be prevented, only detected:
      at the account's next login the client recomputes the box public key
      from the unwrapped private key and treats a mismatch with the stored
      `box_pubkey` as tampering (ADR-018) — results sealed to the swapped key
      before that login are already exposed, and a forged row is not detected
      at all. This is the same trust the server already holds,
      since it processes every server-routed transcription in plaintext
      during the job itself (on-device transcriptions never reach it) —
      ADR-018.
- T27. **Served-JS key capture (web FE only)** — the web FE's Argon2id/
      HKDF/AES-GCM JavaScript is served by this same server on every login,
      with no signed-artifact pinning the way the Android APK has. A
      compromised server, or anyone with write access to the web-fe
      container's files, can serve a version that sends the password, the
      KEK, or the unwrapped DEK home at the user's next browser login — no
      guessing needed. This does not apply to Android. No mitigation exists
      in v1 beyond the general "don't let the server get compromised" (ADR-006).
      A raw, unhashed leaked auth verifier is also a direct login credential
      (immediate session + wrapped keys, and the ability to overwrite them
      via change-password) — not merely offline-guessing bait (ADR-006).
- APK tampering in transit → HTTPS + SHA-256 of APK published on the FE.
- See `docs/03-security-threat-model.md` for the full table (T1–T35).

## 17. Build Order for Agents

See `docs/04-build-order.md`. Summary:

| Phase | Deliverable | Lane |
|-------|-------------|------|
| 0 | Fork + **4 Security Review fixes** + NOTICE + build/smoke-test gate | Bug Hunt |
| 1 | Repo skeleton, Gradle, `core` ports + use cases | Orchestration |
| 2 | `audio` + `settings` + `history` | Coding |
| 3 | `stt-ondevice` (sherpa-onnx local mode, model registry) | Coding |
| 4 | **whisper-server (async queue) + VPN wiring** — Breaker's own container adds `/v1/audio/transcriptions` (async enqueue) + `/v1/jobs/{id}` (poll), forwarding to the admin-configured service (default: existing Whisper X container, unmodified). Absorbs former Phase 18. | Coding + Bug Hunt |
| 5 | `stt-server` client + `transport` (connectivity probe; core routes) | Coding |
| 6 | `overlay` + `gesture` | Coding |
| 7 | `commit` (accessibility + clipboard) | Coding |
| 8 | `format` (server LLM + rule-based) | Coding |
| 9 | E2E test, bench, security review | Bug Hunt |
| 10 | `phrases` — streaming ASR + phrase matching | Coding |
| 11 | `auth` + `sync` (server sync-api + android sync/auth-client) — ships ADR-006's client-side key derivation (Argon2id + HKDF split) so the password never leaves the device from the first login | Coding |
| 12 | `web-fe` (Debian container website) | Coding |
| 13 | `training` container + `training-client` | Coding |
| 14 | APK hosting + sideload docs (plain HTTP on Local Server; TLS is the admin's choice per ADR-034) | Coding + Bug Hunt |
| 15 | Git-pull deploy pipeline | Coding |
| 16 | `updater` (daily check + admin force-check) + `/v1/updates` + APK signing | Coding + Bug Hunt |
| 17 | FE registration + roles (registration card, first-account-is-admin, admin assignment) | Coding + Bug Hunt |
| 18 | *(absorbed into Phase 4 — see that row; kept as a numbered slot so Phase 19-22 references elsewhere don't shift.)* | — |
| 19 | `crypto` — DEK generation/wrap/unwrap, AES-256-GCM, and the ADR-018 X25519 box keypair + sealed-box unseal (Android + web FE); the `key_version` field and the atomic-replace path it drives on `POST /v1/sync` (ADR-006). Accounts with no keys yet (created in Phases 11–18, or just reset) get theirs at their next login, which also migrates any transcription they synced before this phase from server-side plaintext to ciphertext. `change-password` ships here too and re-keys on every call — new DEK, new box keypair, new `key_version` — with no lighter re-wrap path and no special case for a reset (ADR-006) | Coding + Bug Hunt |
| 20 | Admin config: transcription service (endpoint + connectivity test) + agent tokens + the owner's sealed copy of agent-token results (ADR-018) + admin account reset (`reset-account`, `complete-reset`) | Coding + Bug Hunt |
| 21 | Data lifecycle: retention TTL (3 months), audio delete-on-success, 3× retry @10 s, store clear (per-user/all), log policy | Coding + Bug Hunt |
| 22 | UI/UX: Trucking theme (white/black/green, light/dark), responsive FE (landscape/portrait), account management + user transcription delete screens | Coding |

## 18. Decisions & Risks

The decisions (D1 and up), the risks (R1 and up) and the deferred items are kept in one place:
`docs/05-decisions-and-risks.md`. Cards cite them by id (D..., R...).
