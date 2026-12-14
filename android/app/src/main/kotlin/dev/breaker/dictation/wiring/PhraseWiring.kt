package dev.breaker.dictation.wiring

import dev.breaker.dictation.stt.ondevice.FedWordStream
import java.util.concurrent.atomic.AtomicReference

/**
 * The spoken-send slot of the app. The root is built before the take worker exists, so it holds this
 * slot, and the audio tee and the take ends reach the phrase handler through it. The tile host binds the
 * handler when it first makes it; until then the slot answers no stream and ends nothing.
 */
class PhraseSlot(
    /**
     * The Voice control reader the slot starts with. The default answers on, so direct construction in tests keeps
     * the send; the app's root gives the settings reader at construction.
     */
    voiceControl: () -> Boolean = { true },
) {
    private val bound: AtomicReference<PhraseSendHandler?> = AtomicReference(null)

    /** The Voice control reader the bound handler reads at each take. */
    private val voice: AtomicReference<() -> Boolean> = AtomicReference(voiceControl)

    /** Sets the Voice control reader: the app's tile host gives the switch here, before the handler is made. */
    fun setVoiceControl(reader: () -> Boolean) {
        voice.set(reader)
    }

    /** Points the slot at the handler the app made; the handler reads the slot's Voice control reader at each take. */
    fun bind(handler: PhraseSendHandler) {
        handler.setVoiceControl { voice.get().invoke() }
        bound.set(handler)
    }

    /** The word stream of the take that runs now, or null. The audio tee reads it on the capture thread. */
    fun currentStream(): FedWordStream? = bound.get()?.currentStream()

    /** A take that ended by itself or a service that ended: the handler stops its detector. Any thread. */
    fun onTakeEnded() {
        bound.get()?.onTakeEnded()
    }
}

/**
 * The app's phrase handler over [source]. Without a source it is given [NoPhraseStream] and the spoken send stays off.
 * The app passes the keyword source, so the spoken send is active only when the keyword model is installed and
 * Voice control is on (the slot gives the handler the switch when it is bound), and so is idle wake listening
 * (ADR-056); the app downloads that model by itself, never on mobile data.
 */
internal fun phraseHandlerFor(background: Background, main: MainPost, source: PhraseStreamSource = NoPhraseStream): PhraseSendHandler =
    PhraseSendHandler(background, main, source)

/** The Home take port with its spoken send; without a handler the take port is the plain one. */
internal fun homeSpokenTake(inner: TakePort, handler: PhraseSendHandler?, sendEntry: () -> Unit): TakePort =
    if (handler == null) inner else PhraseTakePort(inner, handler, sendEntry)
