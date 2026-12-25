# Api Contracts — README

OpenAPI 3 spec (`openapi.yaml`) and its Kotlin request and response types: the one contract the
phone, the website and the server services (`sync-api`, `whisper-server`) share (ADR-017).

**Status:** 54 operations on 47 paths. `tests/unit/shared/api-contracts/test_route_spec_drift.py`
checks that every server route is in the spec and every spec operation has a route.

- **jobs** (whisper-server)
  - `POST /v1/audio/transcriptions` — enqueue a transcription job
  - `GET /v1/jobs/{job_id}` — poll job status and result (`?format=json|srt|vtt`)
  - `GET /health` — service health check (sync-api answers it too)
- **auth**
  - `POST /v1/auth/register` — register an account (never a password, never a DEK — the client derives the KEK and sends the verifier; first account = admin)
  - `GET /v1/auth/setup` — says, without a sign-in, whether the server waits for its first account and whether registration is open (two booleans, nothing else)
  - `POST /v1/auth/salt` — returns the salt and KDF parameters for an account (no decoy: an unknown username gets an honest "no such account")
  - `POST /v1/auth/login` — log in with username and auth_verifier; returns a session token and the account's wrapped keys (null together for a keyless account)
  - `POST /v1/auth/logout` — revoke the presented session token
  - `POST /v1/auth/keys` — store the account's wrapped keys, once, while it has none
  - `POST /v1/auth/change-password` — change the password; every call re-keys
  - `POST /v1/auth/complete-reset` — finish an admin reset with the one-time reset code
  - `GET /v1/auth/devices` — list the caller's signed-in devices
  - `PUT /v1/auth/devices/{id}` — rename one of the caller's devices (name 1-64 code points, no controls, no surrogates)
  - `DELETE /v1/auth/devices/{id}` — sign out one of the caller's devices
  - `POST /v1/auth/devices/sign-out-all` — sign out every device of the caller
  - `POST /v1/auth/handoff/start` - the website, with a user session token, creates a one-time sign-in code (valid 5 minutes, usable once) and stores the sealed key package; an agent token is refused
  - `POST /v1/auth/handoff/exchange` - the app trades the code and its secret for its own session token and the sealed package (no token sent; one 401 refusal for every failure)
- **sync** (user session token only)
  - `POST /v1/sync` — push a transcription (idempotent on the client_id /
    key_version pair; at key_version 0 the encrypted text is the base64 of the R1 body, see AGENTS.md); the optional boolean `resave` marks a re-save of an id the phone itself deleted
  - `GET /v1/transcriptions` — pull the account's transcriptions in pages (`since` cursor, at most 100 records or 4 MiB a page, delete records included)
  - `GET /v1/transcriptions/older` — page back through older transcriptions (`older_than`)
  - `DELETE /v1/transcriptions/{client_id}` - delete a transcription (204 also for a repeat or unknown id)
  - `GET /v1/sync/pending-sealed` — the owner's still-sealed agent-token results
- **admin**
  - `POST /v1/admin/agent-tokens` — create an agent token (the token value is returned only here)
  - `GET /v1/admin/agent-tokens` — list agent tokens (ids, names, owners, scopes, expiries - never the token values)
  - `DELETE /v1/admin/agent-tokens/{id}` — revoke an agent token
  - `DELETE /v1/admin/sessions/{id}` — end a user session
  - `POST /v1/admin/roles` — grant or revoke an account's admin role
  - `GET /v1/admin/health` — the server's health and the released GIT tag (admin only)
  - `POST /v1/admin/reset-account` — reset an account: the server deletes its keys, transcriptions, unfetched pending-sealed rows and revokes its tokens, and issues a one-time reset code
  - `POST /v1/admin/clear-store` — clear the transcription store for one user or all users (confirm required)
  - `POST /v1/admin/delete-account` - delete another user's account and everything it holds on every server part (the name is sent twice to confirm)
  - `GET` / `PUT /v1/admin/wrong-pw-limit` - read or set whether sign-in is locked after five wrong passwords
  - `GET` / `PUT /v1/admin/rate-limits` - read or set whether the rate limits are on, those on register, salt, login and setup among them
  - `GET` / `PUT /v1/admin/registration-open` - read or set whether new accounts may register
  - `GET` / `PUT` / `DELETE /v1/admin/transcription-service` (read, set or delete the saved transcription service) and `POST /v1/admin/test-service` (check the one in use)
- **status and updates**
  - `GET /v1/status` - which services are up, names and up/down, and for the speech service one word that says why it is down (any signed-in user)
  - `GET /v1/updates/latest.json` — the update manifest (served by sync-api from a release manifest file)
- **models** (sync-api; no sign-in, limited per address)
  - `GET /v1/models/manifest.json` - the model copies this server keeps and the downloads it is running
  - `GET /v1/models/files/{sha256}` - one archive by its SHA-256, whole or from a byte on (one open range)
- **training** (ADR-051; the training service serves it and the phone's training client calls it)
  - `PUT /v1/training/samples/{kind}/{sample_id}`, `DELETE /v1/training/samples`
  - `POST /v1/training/jobs`, `GET /v1/training/jobs/{job_id}`, `GET /v1/training/jobs/{job_id}/model`
  - `DELETE /v1/training/model`

Kotlin helper for the sync body in package `dev.breaker.shared.api.sync`: `RecordFrame` joins and splits
the `encrypted` text of a record at key_version 1 or higher and builds its associated data (no
cryptography; vectors in `examples/record_frame_vectors.json`).

Full module card: `AGENTS.md` in this folder.
