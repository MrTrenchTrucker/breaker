package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.AudioListener
import dev.breaker.dictation.core.port.AudioSource
import java.util.concurrent.atomic.AtomicBoolean

/** Passes every call to [inner] and notes that [stop] was called, even when that stop threw. */
internal class StopTrackingAudio(private val inner: AudioSource) : AudioSource {
    private val stopCalled = AtomicBoolean(false)

    /** True once [stop] has been called. */
    val reached: Boolean
        get() = stopCalled.get()

    override fun start(listener: AudioListener) = inner.start(listener)

    override fun stop() {
        try {
            inner.stop()
        } finally {
            stopCalled.set(true)
        }
    }
}
