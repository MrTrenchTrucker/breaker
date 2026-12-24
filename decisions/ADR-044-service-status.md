# ADR-044: Service status route - signed-in users see which services are up

**Status:** accepted (the project owner typed OK to build the basic version, 2026-11-11), amended 2026-12-23 (the speech service and the reason it is down)
**Date:** 2026-11-11

## Context

The phone app already probes server reachability (the sync probe /
refreshProbeInBackground) so it can tell whether it reaches the container at
all. When this ADR was written no route told the app which services inside the container
were up or down: no `GET /v1/status` existed. It is built now (`StatusRoute.kt`, mounted in
`SyncApiApplication.kt`). The admin health route
(`GET /v1/admin/health`, `AdminHealthRoute.kt`) always answers
`{"status":"ok","git_tag":"<tag>"}` - its status is always "ok" and it checks
no service at all, not whisper-server. So the premise that whisper-server state
comes through the same check the admin health route already uses does not hold
on this base; Decision 2 gives the mechanism that is ruled instead.

The project owner ruled out ntfy, webhook and any third-party notifier.
Service status is instead exposed as a light route on the server (built: `StatusRoute.kt`), with a single line
on the phone Home screen (built: `ServiceStatusHome.kt`) and a banner on the admin web page (built: `js/admin-panel.js` draws it).

## Decision

1. **Server route.** A new `GET /v1/status` on sync-api answers
`{"services":[{"name":"sync-api","up":true},{"name":"whisper-server","up":false},
 ...]}` - service names plus up/down, and for the speech service one word from a
closed list that says why it is down. No versions, no addresses, no error texts. It is readable by any signed-in user (not admin-only), token-checked
like the other routes (401 for a dead/missing/malformed token), not rate limited
(`StatusRoute.kt` has no limit check; the ADR-041 limits cover register, salt, complete-reset, sync and the older-rows pull, `OlderRoute.kt`).
Whether it should be is not decided here. The admin health route stays admin-only and detailed.

2. **whisper-server state.** The admin health route checks no service, whisper-server
included (it answers ok whenever an admin token resolves), so the route does not
use it. sync-api probes whisper-server's own unauthenticated /health: the URL comes
from one environment setting and never from a request; unset means whisper-server
is not listed, so a stack without it does not show "down"; a value that is not a
plain http or https URL stops the start with the usual configuration error. The
probe is a GET with a 1 second total timeout; only HTTP 200 counts as up, the body
is never read or echoed, and any other answer, a timeout or a connection error is
up: false, never a 500. The answer is cached for about 10 seconds, failures
included, and concurrent callers share one probe (on top of the ADR-041 rate
limit). sync-api is listed up whenever it answers.

3. **Phone.** The app asks `/v1/status` when it comes to the front and then at
a gentle interval (about every 2 hours while the app is open). No background
scheduler, no new permission. Home shows one plain line in strings.xml:
`All services are up.` when every listed service is up, `Transcription is down.`
when whisper-server or speech-service is down, `<name> is down.` when another listed service is down
(a name of 1 to 40 letters, digits and dashes; any other name gives `A part of the server is down.`),
and `Server not reachable.` when sync-api is down or the app cannot reach the container at all (using the existing sync probe /
refreshProbeInBackground reachability probe). With sync off or signed out
there is no line.

4. **Admin web page.** A banner shows while a service is down, with since-when
(web-fe). Built: `js/admin-panel.js` draws it in the admin view, with
`status-net.js` for the call and `status-banner.js` for the lines.

5. **No notifier.** No ntfy, no webhook, no third-party notifier of any kind.

## Reasons

- Signed-in users can see service status without an admin gate; the admin
health route stays admin-only and detailed, so the two audiences are separated.
- One plain Home line avoids repeated per-service probing on the phone and
matches the owner's "one line" wording.
- The web banner keeps the admin informed without a notifier service or
external dependency.

## Consequences

Rules in: `GET /v1/status` readable by any signed-in user; names + up/down, and
for the speech service one reason word from a closed list, no versions/addresses/error texts; rate limited like other routes (numbers
from ADR-041 measurement); no ntfy/webhook/notifier; phone Home line
`All services are up.` / `Transcription is down.` / `<name> is down.` / `A part of the server is down.` / `Server not reachable.`;
phone asks at front + ~every 2h while open, no background scheduler, no new
permission; admin web banner while a service is down, since when; admin health
route unchanged (admin-only, detailed).

The deploy compose file sets the probe URL (the compose service address of whisper-server).
whisper-server binds 127.0.0.1 by default, so the deploy puts both services on
the internal network (ADR-042).

Rules out: any notifier (ntfy, webhook, third-party); admin-only gate on
`/v1/status`; versions, addresses, keys or error texts in the `/v1/status` body; a phone
background scheduler; a new phone permission; assuming whisper-server state
comes from the admin health route check.

To be designed (not decided here): the exact probe interval beyond "about every 2 hours"; exact strings.xml
wording beyond the three given lines; the web banner wording and
implementation; the rate-limit numbers (ADR-041 sets none yet); how "since
when" is computed for the banner.

Honesty: this ADR records the owner's ruling; the server route `GET /v1/status` is built
(`StatusRoute.kt`); the phone line is built (`ServiceStatusProbe.kt` asks, `ServiceStatusHome.kt` hands the answer to
Home); the web banner is built (`js/admin-panel.js`). The three strings.xml words are
given verbatim by the ruling; the whisper-server mechanism is ruled in Decision 2;
the rest of the wording is open.

Update 2026-11-11: the whisper-server mechanism above was decided on a code
finding (the admin health route checks no service).

## Amendment 2026-12-23: the speech service and the reason it is down

**Context.** whisper-server can be up while no dictation is transcribed: the admin has switched the
speech service off, the service does not answer, or whisper-server cannot read which service to use
(ADR-008). Names and up/down alone left dictations waiting with nobody told why.

**Decision.**
1. The list gets one more entry, the last one, only while whisper-server is up:
   `{"name":"speech-service","up":true}` or `{"name":"speech-service","up":false,"reason":"<word>"}`.
   While whisper-server is down nobody knows the state of the speech service, so the entry is left out.
   No answer within 3 seconds reads as down with `not_reachable`, because the phone gives the whole
   route 5 seconds, and an entry that is left out reads there as if all were up.
2. The reason is one of four words and is there only when `up` is false: `not_reachable`,
   `key_refused`, `switched_off`, `setting_unknown`. An address the guard refuses reads as
   `not_reachable`. No address, no key and no other text is in the answer.
3. sync-api asks whisper-server's `/health/forwarder`, keeps the answer for about 10 seconds, asks one
   question at a time, and drops the answer at once when the admin saves or deletes the service.
4. The banner of the admin page says the reason in words.
5. On the phone `Transcription is down.` covers the speech service too, and a down service whose name
   the app does not know is named, so Home never says that all is up while a listed service is down.

**Reasons.** A word from a closed list tells a signed-in user why dictations do not go through and gives
away nothing about the network. An app that does not read the reason still reads the name and up/down.
