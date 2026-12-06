# ADR-056: Idle "Breaker Breaker" wake listening is off by default and runs only inside the microphone service

**Status:** proposed
**Date:** 2026-12-06

Related: ADR-004 (the two phrases), ADR-022 (amended 2026-10-09: wake listening and microphone sharing), ADR-029 (one owner of the phrase detector), ADR-037 (the microphone release watcher), ADR-051 (the keyword model), ARCHITECTURE F4, F12 and F37.

## Context

ADR-022 (amended 2026-10-09) allows the microphone to stay open while Breaker is armed, for the word stream only, so the wake phrase "Breaker Breaker" can be heard. It says a Settings switch turns this off. It does not say whether the switch starts on or off, and nothing built it: until now the phrase detector ran only during a take, for the send phrase "And I'm Gone" (ADR-029). The keyword model the detector needs is now downloaded by the app by itself, never on mobile data (issue #16, first change), and the settings file now stores a `wake_listening` value that is off by default (issue #16, second change).

Listening while idle has real costs. The microphone is open for as long as dictation is switched on, Android shows its microphone indicator the whole time, the phone uses more battery, and a false wake starts a recording the person did not ask for. Android may also stop a background microphone while the phone sleeps, and the battery-optimization exemption that would keep it alive (F12) is not built.

## Decision

1. **Off by default.** Idle wake listening runs only when the person turns on the Settings switch "Wake listening". A new install, and an upgrade from a settings file without the key, has it off. The switch row says, in plain words, that the microphone stays on while dictation is switched on, that Android shows its microphone indicator, that it uses more battery, and that listening may stop while the phone sleeps.
2. **Only inside the microphone service.** Idle listening runs only while dictation is switched on (the foreground microphone service is armed). Switching dictation off stops it at once. Nothing listens when the service is off.
3. **Only when it can work.** Idle listening needs the switch on, the keyword model installed and loaded, and no take running. With no keyword model it does nothing; turning the switch on starts the keyword model download (never on mobile data) when it is missing, and listening starts when the download is done.
4. **Nothing is kept.** The idle word stream only looks for the wake phrase. No audio, no words and no transcription from idle listening are stored, logged or sent (F32).
5. **One owner of the detector (ADR-029 stays).** `PhraseSendHandler` starts and stops the idle detector as well as the take's detector, on the take worker only. A new plain class, `WakeListening` in the app's wiring, owns the idle microphone capture (a second `MicCapture` over its own microphone source) and decides when idle listening runs. Every take begin, from the tile or the Home mic, stops idle listening on the take worker before the take opens the microphone; every end of a take lets it start again.
6. **What a wake does.** The wake phrase stops idle listening first, then does what a shake and a tap on the tile do together: the tile is shown and a take begins. The voice wake obeys only its own switch; the Wake Gesture setting (shake) does not gate it, and the voice switch does not gate the shake.
7. **Microphone sharing (F37).** When another app or a call takes the microphone from idle listening, or the idle microphone cannot be opened, idle listening stops and does not retry while the microphone is in use. It starts again only after the microphone has been free for 30 seconds: the app's microphone release watcher (ADR-037) reports when the microphone becomes free, and each new free reading restarts the 30-second count. A take that is cut because the microphone was taken waits the same way before idle listening starts again.
8. **Battery.** The battery-optimization exemption (F12) is not part of this change. Until it is built, idle listening may stop while the phone sleeps, and the Settings row says so.

## Reasons

- Off by default keeps the promise that Breaker records only between a tap (or the wake phrase) and the end of a take, unless the person chooses otherwise; an always-open microphone is a privacy and battery cost that the person should choose.
- Keeping one owner of the detector keeps the one place where the thread rule is checked (ADR-029).
- Stopping idle listening on the take worker before the take opens the microphone means the two captures never hold the microphone at the same time.
- Reusing the release watcher of ADR-037 waits for a free microphone with no timer loop and no new permission.
- Saying "may stop while the phone sleeps" is honest until F12 is built.

## Consequences

Rules in: a Settings switch for idle wake listening that is off by default; idle listening only while the service is armed, the switch is on, the keyword model is installed and no take runs; `PhraseSendHandler` as the one owner of both detector runs; the 30-second free rule for idle listening; the Settings wording about the indicator, battery and sleep.

Rules out: idle listening on by default; idle listening outside the microphone service; storing, logging or sending anything heard while idle; a second class that starts or stops the phrase detector; retrying the microphone while another app holds it.

**Limits that remain.** Wake accuracy on real voices, false wakes (N10), what Android does to idle listening during a call, with the screen off and while the phone sleeps, and whether another app keeps its audio while idle listening holds the microphone are not measured: they need a phone. The release watcher reports only when the microphone becomes free, not when it is taken again, so a microphone taken again inside the 30 seconds is found only when idle listening tries to start and fails, and then the wait begins again.
