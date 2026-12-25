# phrases - README

Hands-free voice control with two CB-radio phrases. "Breaker Breaker" is reported as a wake, and "And I'm Gone" as a send with the time where the phrase began. The app acts on both: it starts recording (F4) and sends the dictation on (F5); the cut before the phrase (F9) is made in core.

Today the module only finds the phrases. It reads the words a speech recogniser reports, from core's word stream, and tells the app when it hears "breaker breaker" (a wake) and when it hears "and I'm gone" (a send, with the time where that phrase began). It does not open the microphone and does not decide what to do; the app decides. The recogniser adapter and its public factory are in stt-ondevice (`SherpaOnnxWordStreamFactory`, which gives a `FedWordStream`). The app wires them to this module: an app class, `PhraseSendHandler`, owns the detector's start and stop and turns a Send into the end of the take (see the card). The app listens with the keyword engine, whose model the app downloads by itself when the phone is not on mobile data. Waking by voice while the app is idle is wired in the app behind the Voice control switch, off by default (ADR-056), and nothing here has been tried on a phone.

The progress bar for the phrases download is the app's and the ui's work; this module has no part in it.

Full module card, including how to run its tests: `AGENTS.md` in this folder.
