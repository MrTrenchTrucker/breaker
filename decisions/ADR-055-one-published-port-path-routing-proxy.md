# ADR-055: One published port: a path-routing proxy in front of the stack

**Status:** proposed
**Date:** 2026-12-06

See ADR-034 (plain HTTP; TLS is the admin's choice) and ADR-042 (VPN or private bind only), which this ADR keeps as they are.

## Context

The phone stores one server address (F10; `EffectiveAddress.serverUrl` in `android/app`) and uses it for everything: transcription (whisper-server, `/v1/audio/transcriptions`, `/v1/jobs/{job_id}`), sign-in, sync, history, devices and the update manifest (sync-api, every other `/v1/` path). The website's own pages call `/v1/...` on the address they were loaded from (`signin-page.js` passes `baseUrl: ''`).

`server/modules/deploy/docker-compose.yml` published three ports, one each for sync-api, whisper-server and web-fe, and web-fe's nginx forwarded nothing. So on a stock install one address could reach only one service: pointing the phone at the sync-api port broke transcription, pointing it at the whisper-server port broke sign-in and sync, and the website's sign-in page reached no `/v1` route at all (issue #720).

The routes of the three services do not collide (checked against `openapi.yaml` and the Ktor route literals), except `/health`, which all three serve.

## Decision

1. The compose file has a fourth default service, `proxy` (image recipe `server/modules/deploy/images/proxy/`: nginx-light on `debian:trixie-slim`, uid 10001, `cap_drop: ALL`, `no-new-privileges`, a curl health check on its own `/health`). It is the ONLY service that publishes a host port: `${BREAKER_BIND_ADDR}:${BREAKER_PROXY_PORT}:${BREAKER_PROXY_PORT}`. sync-api, whisper-server and web-fe publish nothing and are reached on the compose network.

2. The proxy routes by path (exact match first, then the longest `^~` prefix; no regex location):

   | path | goes to |
   |---|---|
   | `/health` | the proxy's own `{"status":"ok"}` |
   | `/health/sync-api`, `/health/whisper-server`, `/health/web-fe` | that service's `/health` |
   | `/internal/` | `404`, never forwarded |
   | `/v1/audio/transcriptions`, `/v1/jobs/` | whisper-server |
   | `/v1/training/` | training, when the stack's training switch is on (`BREAKER_PROXY_TRAINING=on`, forwarded to `BREAKER_PROXY_TRAINING_UPSTREAM`); otherwise a fixed `503 {"error":"training_not_running"}` with no upstream connected |
   | any other `/v1/` | sync-api's public port (never its internal port) |
   | anything else | web-fe (the website and `/releases/`) |

   The request line reaches the service as the client sent it. Audio uploads accept up to 26 MiB (whisper-server's 25 MiB limit plus the multipart framing); other bodies 2 MiB; each service still enforces its own limit.

3. Each upstream is an IPv4 literal and a port from the stack's fixed addresses (`BREAKER_PROXY_*_UPSTREAM`). The entrypoint refuses a missing or malformed setting, and a listening port outside 1025-65535, before nginx starts.

4. The proxy REPLACES `X-Forwarded-For` with the peer it saw, and sync-api lists the proxy's address in `BREAKER_TRUSTED_PROXIES`, so its rate limits key on each client (ADR-041) and a client-forged header never reaches a service. Appending was rejected: under rootless podman every peer reaches the proxy as its own address, so an appended forged entry would have become the client's rate-limit key (found on the real-stack run). The cost: an admin's own TLS proxy in front counts as one client; trusting it too is a later, optional setting.

5. The access log holds the peer, the time, the method, the path without its query string, the status, the size and the duration: no header, query string or body (F32).

6. Plain HTTP only. TLS stays the admin's choice in front of this proxy (ADR-034). The bind rule is unchanged (ADR-042): the one port binds `BREAKER_BIND_ADDR`, and `vpn-bind.sh` checks that one port.

7. `deploy_health_urls BIND PROXY_PORT` gives the four health URLs through the one port, and install, update and rollback check them and run `vpn-bind.sh --ports PROXY_PORT`.

8. One definition, one switch. The `training` and `trainer-runner` services are defined once, in `docker-compose.yml`, with their hardening, behind the compose profiles `training-service` and `training`; the install, update and rollback scripts select both profiles together when `BREAKER_TRAINING=on`, and neither otherwise, and build the two training images from their own recipes because the compose file gives them no build block. There is no second compose file for training: two definitions of one service would let compose merge one over the other, so the next edit to either file would silently change the hardening. The cost of profiles is that a profile-gated service still has its variables interpolated, so the training address and port are required names even with training off. The proxy reads the same switch, defaulting to off: on forwards `/v1/training/` to training's one address and port; off, empty or unset answers the fixed 503 without connecting anywhere; any other value stops the proxy before nginx starts.

## Reasons

- One address is what the phone and the website already assume; changing the stack fixes every client without touching phone or website code.
- A separate proxy keeps the API up when the website container is down, and keeps API routing out of web-fe's site config.
- Path prefixes are enough: the three route sets are disjoint, and a test resolves every documented path against the rendered config.
- One published port is one port for `vpn-bind.sh` to check and one for the admin to firewall or put behind TLS.
- Fixed IP upstreams match the stack's fixed addresses (ADR-042 option A) and let nginx start when training is absent.

## Consequences

Rules in: one published port, the proxy's; path routing as in the table above; sync-api trusting the proxy for X-Forwarded-For; the proxy never forwarding `/internal/`; health checks and the bind check through the one port; training defined once, behind compose profiles, with one switch the scripts and the proxy both read.

Rules out: publishing sync-api, whisper-server or web-fe on the host; API routing inside web-fe's nginx; TLS or certificates in the proxy (ADR-034); a host-name upstream; a regex location in the proxy.

Honesty: built and tested in the Python tier (`tests/unit/server/deploy/test_compose.py`, `test_images.py`, `test_proxy_routes.py`, and the script tests). The tests run the real entrypoint and read the config it renders. They run no nginx. A real-stack run is recorded in the deploy card when it is done.
