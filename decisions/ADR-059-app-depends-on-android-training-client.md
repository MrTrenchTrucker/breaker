# ADR-059: App depends on android_training_client  -  registry edge added with the training server adapter

**Status:** accepted
**Date:** 2026-12-14

## Context

The training client module (`android/modules/training-client`) holds the phone side of per-user phrase training
(ADR-051): the recorder, the sample store, the client and the typed server port `TrainingServer`. It depends on
`android` and `android_core` only (modules.toml). It holds no token and no HTTP transport, and it never imports
`auth-client` or `http` (its card, Known Gotchas). ADR-051 J left open how the real network client reaches that
port.

The app already implements ports of other modules over its own wiring: the sync uploader over `HttpTransport` and the
addressed session, and the auth port. The app is the one place that sees the session, the transport and the module
together.

## Decision

1. The real `TrainingServer` is implemented in `android/app`, in `wiring/HttpTrainingServer.kt`, over `HttpTransport`
   and the addressed session read for each call. The training client module stays pure: its `depends_on` does not
   change.
2. `android_training_client` is added to `[module.android_app] depends_on` in modules.toml, with the code that uses it
   (as ADR-046 did for `android_phrases`), and `android/app/build.gradle.kts` gets
   `implementation(project(":android:modules:training-client"))`.
3. The edge points from the composition root to the module. The module needs only `core`, so it makes no cycle.
4. `android/app/AGENTS.md` names the edge and its reason under Depends On.

## Reasons

- The module's own rule (no token, no transport) keeps secrets and network code out of a module that records the
  user's voice.
- The app already composes ports this way, so the new adapter follows a pattern that is tested.
- The edge lands with the code that uses it, so the app never depends on a module it cannot yet call.

## Consequences

Rules in: `modules.toml` `[module.android_app]` lists `android_training_client`; the app build file has the training
client implementation line; the app card names the edge; the adapter reads the address and the bearer from one
addressed session for each call and keeps neither.

Rules out: giving the training client module a dependency on `http`, `auth-client` or `api-contracts` for this;
a second implementation of the port in another module; the adapter keeping a token.

Not decided here: the recording flow, the screens and the install of a trained model (ADR-051 E and H).
