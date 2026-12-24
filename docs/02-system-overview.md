# 02 — System Overview

## Server-primary with automatic local fallback + sync + web + training

Status: this is the target design, not a list of what is built. The status
paragraph in `docs/00-executive-summary.md` names what is not built yet, and
`docs/04-build-order.md` and the module cards give the status of each box below.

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
│  crypto ──keys+DEK (Argon2id+HKDF, AES-GCM) ──▶ encrypt before upload         │
│  training-client ──record samples──▶ upload──▶ download trained model         │
│  auth-client ──login/register──▶ token + role for sync/training/STT           │
│  updater ──daily check + admin force-check──▶ signed APK install              │
└────────────────────────────────────────────────────────────────────────────────┘
                              |  VPN (plain HTTP on Local Server; TLS only if an admin adds a reverse proxy - ADR-034)
                              ▼
┌─── Local Server ───────────────────────────────────────────────────────────────────┐
│  whisper-server ── /v1/audio/transcriptions + FIFO queue                     │
│                   ──▶ forwards to admin-configured service (Docker/IP/ext)    │
│  sync-api ── /v1/sync + /v1/auth (users, roles, agent tokens) + updates      │
│  web-fe ── Debian container: website (client-side decrypt) + APK +           │
│            model hosting + admin panel (service config, store clear)         │
│  training ── per-user voice phrase model training (CPU; GPU via Local Inference)   │
│  deploy ── git pull (latest tagged) · docker-compose · APK signing           │
└────────────────────────────────────────────────────────────────────────────────────┘
```

## Data flow (happy path — voice, server primary)
1. Idle: streaming ASR listens for "Breaker Breaker".
2. Wake phrase → tile appears + recording starts automatically.
3. User dictates. "And I'm Gone" detected → stop + trim at phrase onset.
4. Transport probes Local Server → audio → POST /v1/audio/transcriptions (enqueue) → poll GET /v1/jobs/{id} → raw text →
   formatter (existing LLM) → formatted text.
5. CommitService: accessibility insert into the focused field, else clipboard.
6. Transcription row written to history, and queued for sync.
7. Sync queue pushes to `/v1/sync` → server stores under the user's namespace.

## Data flow (fallback — server down)
Same, but local sherpa-onnx + rule-based formatter. Transcription saved locally
and queued for sync; **pushed to the server when connectivity returns**
(F13). The text stays on the phone until then; sync sends it by itself, sealed.

## Multi-user
Each user registers once (username/password). All data — transcriptions, trained
phrase models, settings — is scoped by user_id server-side (N13). The web FE
shows only the logged-in user's transcriptions.

## Key invariants
- Audio is captured once, in one format (16 kHz mono PCM), and either transcribed
  locally or uploaded — never both.
- Every transcription is stored in history regardless of source, and syncs when possible.
- Mode is decided per-dictation (probe result TTL-cached, never assumed).
- No silent cloud fallthrough, ever.
- Formatting is non-destructive (N9). The send phrase never appears in the text (F9).
- Sync is idempotent (N12). Isolation is server-enforced (N13).
- **Encryption:** transcriptions are ciphertext at rest; the server cannot decrypt
  without the user's password (F24). Search is client-side. Each decrypted row is
  read with the writer's strict R1 body check (`isStrictBody`, shared from
  `conversion-encrypt.js`): rows whose plaintext is not a valid R1 body show as
  unreadable; the writers only produce R1. The app wires the `RecordKeys` port and
  seals every push at the account's key version through it; a port with no keys stops
  the drain. After a delete reloads the list, the view re-applies the current search
  term, so the rows shown still match what is typed.
- **Retention:** transcriptions auto-delete after 3 months; audio deletes on job
  completion (F28).
- **Queue:** transcription jobs are strict FIFO — one at a time by default (`BREAKER_WHISPER_WORKERS=1`), admin may allow up to 16; never two jobs of one account at once; `queue_position` only when room is one (default), capped at 1000 ahead; restart-safe (F23, ADR-052).
- **Roles:** first account = admin; an admin deletes another account, never an admin's, so the last admin stays; nobody deletes their own (F33, ADR-066).
