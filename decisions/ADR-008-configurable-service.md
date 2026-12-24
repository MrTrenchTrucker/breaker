# ADR-008: Admin-configurable transcription service

**Status:** accepted, amended 2026-12-23 (which setting counts, switched off, the key, the address check, the way back)
**Date:** 2026-09-29

## Context
Every self-hoster has a different setup (Docker network, IP, external URL).
The endpoint must not be hardcoded.

Amended 2026-12-23: the first text did not say which setting counts when the admin page and the
server's environment both name a service, what a switched-off service means, or where a stored key
may go. Points 1 to 9 below say it.

## Decision
Admins configure the transcription service endpoint in the web FE (name, base
URL, optional API key, enabled) with a **Test connection** button. The server
proxies audio to it; for transcription the Android app always talks to the
Breaker server, so transcription-service API keys never reach phones. Admin-only with URL validation (SSRF
guard).

1. **Which setting counts.** A saved service wins. `BREAKER_WHISPER_FORWARDER_URL` counts only while
   sync-api answers that none is saved. whisper-server never goes back to it by itself: the audio
   would go to a service the admin has replaced.
2. **When it is read.** whisper-server asks sync-api on the internal listener, with the service key
   (ADR-015, point 5), before each job and each check, and keeps the answer for 10 seconds. Test
   connection reads it fresh. A job that runs ends where it began.
3. **No answer from sync-api.** The last known setting goes on. With none known the jobs wait, and
   `GET /v1/status` says why (ADR-044).
4. **Switched off.** A new dictation is refused with 503 and a reason of its own. Jobs that wait stay
   in the queue and go when the service is on again.
5. **The key** goes only to the address saved with it. When scheme, host or port change and no key is
   given, the stored key is deleted. No answer to a page or a phone and no log carries it.
6. **The way back.** `DELETE /v1/admin/transcription-service` deletes the saved service and its key.
7. **The address.** For a saved service whisper-server checks the address a name leads to when it
   connects, for jobs and for the check, and connects to exactly that one. Link-local and 0.0.0.0/8
   are refused; private and loopback are allowed for home labs. The address of the environment line
   is not checked: whoever writes that line owns the machine, and two machines joined by one cable
   use link-local addresses. The check asks `/health`, and only after a 404 `/v1/models`.
8. **The model name** is one optional environment line, `BREAKER_WHISPER_FORWARDER_MODEL`, default
   `whisper-1`, sent to every service. A field on the page needs a schema change and is not part of this.
9. **A row from another version.** Save also stores a number made from the scheme, host, port and key
   (`transcription_service_in_use` in `server_settings`; it stands in no answer and no log). A row
   counts, and its key may be used, only when the number fits the row. A row saved while the server
   ran a version that ignored the page has none, and a server or a key changed by such a version after
   a rollback does not fit: it reads as nothing saved, its key is handed to nobody, and the page asks the admin
   to save it again.

## Reasons
- Keeps keys server-side, keeps the FIFO queue service-agnostic, and matches
  "each user's server is different."

## Consequences
Rules in: `/v1/admin/transcription-service`, `/v1/admin/test-service`,
last-write-wins multi-admin edits. Rules out: hardcoded endpoints, per-user
service config, a silent way back to the environment line, a key sent to an
address it was not saved with.
