package dev.breaker.dictation.overlay

/**
 * What the floating tile shows. The app pushes the state; the tile never alters it by itself,
 * not even on a tap.
 *
 * [IDLE]: dictation is switched off, or not ready. The tile shows the microphone and a plain ring.
 *
 * [ARMED]: dictation is switched on and ready. A tap on the microphone starts recording. The ring
 * pulses gently while the tile is shown and the view is attached, visible and on a lit screen.
 *
 * [RECORDING]: the microphone is open. The tile widens to show a cancel button, the microphone and a
 * send button. The level meter is the six grille slots of the microphone itself, lit from the left.
 *
 * [SENDING]: recording is over and the text is on its way. The ring is the palette's primary green
 * (the same as armed and recording) and pulses slowly, so it is never mistaken for the orange of [SENT_LOCAL].
 * The tile ignores taps.
 *
 * [FAILED]: the last try did not work. The ring turns to the failure colour, and a tap on the
 * microphone is passed to the app like a tap in [IDLE].
 *
 * [SENT] and [SENT_LOCAL] are the two finished outcomes, after [SENDING]; a tap on either is passed
 * to the app like a tap in [IDLE].
 */
enum class TileState {
    IDLE,
    ARMED,
    RECORDING,
    SENDING,
    FAILED,

    /** The text was committed, and the ring is the palette's sent colour (green). */
    SENT,

    /** The phone model produced the text because the server path failed (the app decides that), and the ring is the palette's warning colour (orange); no other state is orange. */
    SENT_LOCAL,

    /** The microphone is not available. The app decides when to show it. The tile shows a mic glyph with a red circle and diagonal slash (danger colour), pulsing slowly. No text. A tap reports like IDLE. */
    MIC_BUSY,
}
