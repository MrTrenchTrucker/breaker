# ADR-062: Voice control gets a listening setting and a sensitivity setting

**Status:** accepted, amended 2026-12-24 (experimental label; phrases download on any network)
**Date:** 2026-12-20
**Approved by:** the owner (typed 2026-12-20: "Both", and "the way you described it would match the app better and a slider might be over thinking it.")

## Context

Measured at main e3043902:

- The Voice control switch turns the spoken wake and send phrases on or off (`wake_listening`, ADR-056). While it is on, the phrases are heard anywhere the app listens for them. Nothing in the settings screen chooses where they are heard.
- The settings store holds the values for the phrases: `voice_listen_when` (defaults to ALWAYS) and `voice_sensitivity` (defaults to LOW). The wiring reads them. The settings screen has no row for either.
- The sensitivity levels set the keyword tuning on every keyword line. The pairs are in `VoiceTuning.kt` (app module): LOW is a boost of 1.0 and a threshold of 0.5, HIGH is a boost of 2.0 and a threshold of 0.10, and NORMAL writes no numbers, so the engine defaults in the `stt-ondevice` module apply. The pairs come from a replay of public speech and synthetic clips against the keyword model, run on a CPU. They are not measured on a phone with the owner's voice.

## Decision

1. Voice control gets a listening setting and a sensitivity setting. Each is a row under the switch, shown only while the switch is on.
   - **Listens** (`voice_listen_when`): Anywhere (ALWAYS) or Keyboard up only (KEYBOARD_ONLY). Keyboard up only affects only idle wake listening: the wake phrase is heard only while the keyboard is showing. It never changes a take in progress and never the spoken send during a take.
   - **Sensitivity** (`voice_sensitivity`): Low (LOW), Normal (NORMAL) or High (HIGH). Low writes the boost 1.0 and the threshold 0.5 on each keyword line. Normal writes no numbers, so the engine defaults apply. High writes the boost 2.0 and the threshold 0.10.
2. Each cell sends the settings screen's `SetSetting` intent with the exact enum name. Any other value is refused, and the stored settings do not change.
3. A change takes effect without an app restart. Listening restarts with the new value.
4. Turning Voice control off hides the rows and changes neither stored value.

## Consequences

- Tuning only moves false alarms: a higher sensitivity hears more phrases and may hear them by mistake, and a lower setting may miss phrases. A trained wake model (ADR-057) is the real fix for the hit rate, because the tuning does not make the model pick up a phrase it misses.
- The numbers in the pairs are a CPU replay. They are not measured on a phone with the owner's voice, and that measurement is the next check.
- The app changes nothing else: the wiring reads the values as it does. The change is in the settings screen (`SettingsVoiceRows.kt`, `SettingsScreen.kt`) and its texts.
- The settings file gains no new key format. The keys read in any letter case, and a missing or unrecognised value falls back to the default.

## Rules out

- An added listening choice, or a listening choice that also covers the spoken send during a take.
- Showing the boost and threshold numbers to the person. The screen shows the words Low, Normal and High.
- Tuning as the fix for how often the phrase is heard.
- Placing the rows after the training row. The rows sit with the switch that turns the phrases on.
- Any restart requirement for either setting.

## Amendment (2026-12-24): voice control is marked experimental; the standard phrases download on any network and say their state

**Decided 2026-12-24** by the owner (typed 2026-12-24: "except voice control bug fix that can be marked as: "experimental"" and "And needs to be over cellular, or wifi. For the voice phrases."). Measured at main 673b46fe and proven on the emulator: the standard phrase model downloads only on a network that is not metered and says nothing otherwise (`android/app/.../host/KeywordHost.kt`); nothing retries when the network changes; so on mobile data the switch can be on with no model and no word. His trained model came from his server by another path, which is why only training seemed to work.

1. The Settings row reads "Voice control (experimental)" with one help line; README and How it works say the same. It stays off by default.
2. With the phrases missing, switching voice control on downloads them by itself on Wi-Fi. On mobile data it downloads after one press of "Download phrases"; the press is the yes for that one download. Opening the app and starting Breaker try a missing download again on Wi-Fi; nothing listens for a change of the network. While the switch is on, Settings always says one of four things: "The voice phrases are ready.", "Downloading the voice phrases (about 18 MB).", "Download the voice phrases (about 18 MB) on mobile data?" or "The voice phrases are missing.", the last two with the button. ADR-054, amended 2026-12-24, holds the rule.
3. The detection itself is not changed in 1.0; better training (ordinary speech in it, a false-alarm check before a model is handed out) is the next version.
