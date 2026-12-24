# ADR-024: The tile shows busy and loudness, and hides itself when no keyboard is in use

**Status:** accepted, amended 2026-10-12 (busy cue: no spinner; shake, keyboard and battery), amended 2026-10-14 (level feed), amended 2026-10-15 (a shake only shows the tile), amended 2026-10-17 (X and check size and spacing), amended 2026-10-20 (keyboard visibility design note), amended 2026-10-29 (keyboard tile built: hold during a take, close, debounce window), amended 2026-11-02 (how the busy face ends: ADR-037), amended 2026-12-24 (Keyboard only: the tile goes with the keyboard)
**Date:** 2026-10-12

## Context
The first device test showed four gaps in what the floating tile tells the
user. After the check mark nothing shows that the text is being processed,
because the sending look is the same as a resting tile. The level bar above the
microphone never moves, because the overlay can draw a level but nothing feeds
it one. The tile stays on screen even when no text box is in use. And the
tile has no animated texture yet.

## Decision
1. **Busy cue.** From the check tap until the final outcome (sent, sent on the
   phone, failed, or microphone busy) the tile shows a visible busy cue: the
   ring takes a colour of its own from the palette and pulses on its own
   rhythm. There is no spinner; any further motion belongs to the animated
   texture in item 4, in the art phase.
2. **Level feed.** While a take is recording, the app works out a loudness
   value from the same audio frames it passes to `core`, and passes it to the
   tile at a limited rate. The audio module and the `core` ports do not change
   for it. The tile owns no clock and never reads the microphone itself. The
   interface (one new method on the app's tile port) was proposed in a design
   note and approved by a maintainer on 2026-10-14, before any code.
3. **Keyboard-aware visibility.** The tile can hide while no text input is in
   use and return when one is. Which signal decides (a focused text field, or a
   visible keyboard) is chosen by a temporary developer setting with three
   values: off, field focus, keyboard visible. The setting exists only to test
   both ways. It is removed before release, after the project owner picks one.
   A shake still brings the tile back while it is hidden this way, and never
   starts dictation (F4, F38).
   The Wake Gesture setting also decides whether a shake is heard: with it off a shake is ignored
   (the sensor still runs). The three-way choice is decided and not built.
4. **Animated texture.** The tile gets an animated texture while it is
   listening and busy; the project owner suggested radio waves. This is graphics
   work: it waits for the art phase and lives in the design tokens and the
   overlay, not in logic.

## Reasons
Each gap makes the tile look dead at the moment the user needs to know what it
is doing. Items 1 and 2 are small and mechanical; item 3 depends on how
Android reports keyboards, which is cheaper to test than to argue.

## Consequences
- The overlay and app modules change; the overlay changes first. The audio
  module does not change for the level feed (item 2 is worked out in the app).
- The developer setting is the only deliberately temporary piece; the code
  change that adds it also adds a release check and a removal list for it.
- The texture needs the art phase before it can ship.

Amended 2026-10-12: item 1 no longer says a spinner shows. The first design
named one; the busy cue is the ring's own colour and pulse, and any further
motion waits for the texture (item 4).

Amended 2026-10-12: the second device test showed a shake doing nothing and the
tile not coming up with the keyboard, and the loudness bar still not moving.
Item 3 is read as: a shake works with the keyboard open and the tile
hidden; the tile appears when a text input opens or the keyboard comes up; and
the app tells the user to allow unrestricted battery use, because the system
may stop listening for a shake in the background (F12). Item 2 is unchanged:
the bar follows the voice live.

Amended 2026-10-14: item 2 is worked out in the app, not reported by the audio
module, and only while a take is recording, not for any capture. The app already
holds every frame it passes to `core`, so a tap there gives the level with no
change to the audio module or a `core` port. Limiting it to recording keeps the
bar dark while the microphone is open only to listen for the wake phrase. The
rate limit counts audio samples, not a clock.

Amended 2026-10-15: the fourth device test showed a shake starting a recording
by itself, which is a problem while driving: a bump in a moving vehicle could
open the microphone. A shake now only brings the tile up (when it is closed or
hidden, or after a show that failed) and never starts a recording or opens the
microphone. A tap on the tile starts recording. The wake phrase is unchanged: it
brings the tile up and starts recording, because it is a deliberate spoken
command.

Amended 2026-10-17: the fifth device test showed the X and the check too small
and too far from the microphone while recording, so the three did not read as
one control. Each is now drawn at 90% of the microphone's full width, side bar included,
and each sits
about 8 dp from the microphone's outline, which is two to three widths of the
tile's glow. The recording window narrows to fit. Their shapes, colours and
what each one does are unchanged.

Amended 2026-10-20 (keyboard visibility design note). Built (the code is in main); item 3 was implemented as part of the release slice.
- **Signals.** Two readings say a keyboard is in use: a focused editable field (the accessibility service's focused node), and a keyboard window (`AccessibilityWindowInfo.TYPE_INPUT_METHOD` in `getWindows()`, which the accessibility service reads in every build). The keyboard window is the chosen signal; the debug probe readings confirmed window presence over field focus or bottom inset. The selector for choosing among signals is removed before release together with the losing signal's code, as noted under Developer setting below.
- **Decision function.** The choice is one pure function in `KeyboardTileDecision.kt` (a top-level function of the wiring package; `KeyboardTileSession` calls it for `TileCoordinator`): `decision(imeWindowPresent, fieldFocused, keyboardRaised, closedDuringSession, nowMs, lastChangeMs)` returns SHOW, HIDE or NO_OP; the decision is built from exactly those four presence booleans and two time stamps (no insetGrew, no currentShown - the code's actual inputs). The debounce time is 250 ms. A reading that falls inside the window is held, and the newest held reading is re-evaluated once when the window ends, through the one pending post. A reading held when a take begins is acted at once, and its hide is held to the take end; a held hide keeps the raised mark, and it is applied at take end only when the last raw reading still says the keyboard is gone. A keyboard show or a switch-off drops a held hide; a switch-off always releases the raised mark and cancels the pending post.
  The shake and microphone-yield tests belong to `TileCoordinator`, not
  to the pure function.
- **Developer setting.** The temporary selector was `KeyboardSignalSetting` in
  the app's `debug` source set, default OFF. It existed for the probe only, with
  the values OFF, FIELD_FOCUS and KEYBOARD_VISIBLE, and drove no tile behaviour.
  It was removed with the keyboard probe and the losing signal's code.
- **Wording.** A line on the accessibility screen or in the service
  description for the case where the keyboard window wins needs the project
  leader's wording before it is written.
- **Owners.** `commit` reads and publishes the signals; the app's
  `TileCoordinator` decides; `overlay` shows or hides the tile window. No new
  module.

Amended 2026-10-29: the keyboard show, the held hide and the close record, as built.

- **Keyboard show.** A keyboard reading that would put the tile up uses the same check as a shake: dictation must be switched on and no take may be in flight. A take is in flight while a begin is pending, a send is on its way, a microphone yield or a device failure is running, or the tile shows the recording face. When a keyboard show puts the tile up, the armed state is pushed to it.
- **Held hide.** A keyboard-gone reading during a take in flight does not hide the tile at once. The hide is held, and the raised mark is kept with it. The held hide is applied once, when the take leaves flight, and only if the last raw keyboard reading still says the keyboard is gone. Every raw keyboard reading counts for this, including one inside the debounce window. A keyboard show, a switch-off or a user close clears a held hide.
- **Close record.** A close by the user clears the coordinator's record that the tile is shown, drops a held hide and releases the raised mark. So a keyboard that goes away later does not hide the tile the user closed or brought back with a shake, unless a keyboard show has raised it since; a keyboard show after a close made outside a keyboard session raises the tile and sets the mark again. A close made while a keyboard session is active keeps the tile down until that session ends.
- **Decision location.** The decision is the top-level function `decision` in `KeyboardTileDecision.kt`, not a member of `TileCoordinator`. Its inputs are four booleans and two time stamps. `KeyboardTileSession` calls it for `TileCoordinator`.
- **Debounce.** The debounce time stays 250 ms. A reading inside the window is held, and only the newest held reading is re-evaluated, once, when the window ends. A reading still held when a take begins is acted at once, and its hide is held to the take end. A keyboard show or a switch-off drops a held hide, and a switch-off also cancels the pending re-evaluation.
- **Shake.** The shake behaves as before; the shake and the keyboard show now share one check.

Amended 2026-11-02: Decision point 1 names "microphone busy" as a final outcome of a take, and it says nothing about how that face ends. ADR-037 decides it: the busy face is a live reading of the microphone, and it clears by itself when the microphone is free. Point 1 and every other line here are unchanged.

Amended 2026-12-24: with the Wake gesture setting on Keyboard only, the tile goes with the keyboard, whoever put it up. The project owner reported a tile that stayed on the screen after the keyboard had gone: the opened app had put it up, and only a tile the keyboard brought up was taken down.

- **Keyboard only.** A keyboard that goes away takes the tile down, also when the opened app or a shake put it up. During a take the hide is held and applied once when the take ends, as for every keyboard-gone hide.
- **Opening the app.** The app still asks for the tile when it comes to the front, so a missing permission is still noticed. When the last keyboard reading says that no keyboard is up, the tile goes down again in the same step.
- **No keyboard reading.** A phone that has not reported its keyboard yet, because the accessibility service is off, shows the tile as with Always. Without a reading nothing could bring the tile back.
- **Voice.** A take that a spoken phrase starts without a keyboard still shows its tile. That tile goes with the next keyboard that closes.
- **A kept recording.** A take that could not be sent is sent again by a tap on the tile. So a take that failed on Home brings the tile up, and opening the app leaves a tile that offers a kept recording on the screen. A tile the user closed is not brought back for it.
- **Always and Off** are unchanged: only a keyboard that brought the tile up takes it down.

The setting is read live at every keyboard that goes away and at every opening of the app. The other lines here are unchanged.
