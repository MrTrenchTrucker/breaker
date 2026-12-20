package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.HeardWord
import dev.breaker.dictation.core.model.WordUpdate
import dev.breaker.dictation.stt.ondevice.FedWordStream
import dev.breaker.dictation.stt.ondevice.KeywordLoad
import dev.breaker.dictation.stt.ondevice.KeywordModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** A word stream that keeps the callback of its start, so a test says what the keyword engine heard. */
private class SlotStream : FedWordStream {
    private var callback: ((WordUpdate) -> Unit)? = null
    var running: Boolean = false
        private set

    override val isRunning: Boolean get() = running
    override val droppedChunks: Long get() = 0L
    override val droppedSamples: Long get() = 0L

    override fun start(onUpdate: (WordUpdate) -> Unit) {
        callback = onUpdate
        running = true
    }

    override fun stop() {
        running = false
    }

    override fun feed(samples: FloatArray) {}

    /** Reports one update of the words heard, as the keyword engine does. */
    fun hear(vararg words: Pair<String, Long>) {
        callback?.invoke(WordUpdate(words.map { HeardWord(it.first, it.second) }, false))
    }
}

/**
 * The spoken-send slot as the app builds it: a [PhraseSlot] over [voice], with its handler bound through it. The
 * take port is the real Home take port over one fake take. [voice] is read by the slot at each take, so a test
 * changes it between takes.
 */
private class SlotRig(initial: Boolean) {
    var voice: Boolean = initial
    private val model = KeywordModel("kws-gigaspeech-3m", File("model-directory"), "digest")
    val stream = SlotStream()
    val background = ManualBackground()
    val main = ManualMain()
    val slot = PhraseSlot({ voice })
    val handler = PhraseSendHandler(
        background,
        main,
        KeywordPhraseSource({ KeywordLoad.Ready(model) }) { _, _ -> stream },
    )
    val take = PhraseFakeTake()
    var homeSends: Int = 0

    init {
        slot.bind(handler)
    }

    fun homePort(): TakePort = homeSpokenTake(take, handler) { homeSends += 1 }

    /** The send phrase as the keyword engine hears it, with the apostrophe. */
    fun sendPhrase() = stream.hear("and" to 2000L, "I'm" to 2250L, "gone" to 2500L)

    /** The send phrase without the apostrophe, the second accepted spelling. */
    fun sendPhraseNoApostrophe() = stream.hear("and" to 2000L, "im" to 2250L, "gone" to 2500L)

    fun settle() {
        background.runAll()
        main.drain()
    }
}

/**
 * The spoken-send slot's own reader: with a reader that answers off, a handler bound through the slot accepts no
 * send phrase; with one that answers on, it accepts both spellings; the slot reads its reader again at each take.
 */
class VoiceControlSlotTest {

    @Test
    fun `reader off - the send phrase does not finish a home take`() {
        val rig = SlotRig(initial = false)
        rig.homePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase finished a home take through a slot whose reader answers off", 0, rig.homeSends)
    }

    @Test
    fun `reader off - the send phrase without the apostrophe does not finish a home take`() {
        val rig = SlotRig(initial = false)
        rig.homePort().begin()
        rig.sendPhraseNoApostrophe()
        rig.settle()
        assertEquals("app: the no-apostrophe send phrase finished a home take through a slot whose reader answers off", 0, rig.homeSends)
    }

    @Test
    fun `reader on - the send phrase finishes a home take`() {
        val rig = SlotRig(initial = true)
        rig.homePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase did not finish a home take through a slot whose reader answers on", 1, rig.homeSends)
    }

    @Test
    fun `reader on - the send phrase without the apostrophe finishes a home take`() {
        val rig = SlotRig(initial = true)
        rig.homePort().begin()
        rig.sendPhraseNoApostrophe()
        rig.settle()
        assertEquals("app: the no-apostrophe send phrase did not finish a home take through a slot whose reader answers on", 1, rig.homeSends)
    }

    @Test
    fun `per take - the slot reads its reader again at each take`() {
        val rig = SlotRig(initial = true)
        val port = rig.homePort()
        port.begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the first take with the reader on was not finished by the send phrase", 1, rig.homeSends)
        rig.voice = false
        port.resetAfterTaken()
        port.begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the take after the reader turned off was finished by the send phrase", 1, rig.homeSends)
        rig.voice = true
        port.resetAfterTaken()
        port.begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the take after the reader turned on again was not finished by the send phrase", 2, rig.homeSends)
    }
}
