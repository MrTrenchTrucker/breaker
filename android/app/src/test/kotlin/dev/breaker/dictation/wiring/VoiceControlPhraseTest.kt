package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.DictationState
import dev.breaker.dictation.core.model.HeardWord
import dev.breaker.dictation.core.model.WordUpdate
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.stt.ondevice.FedWordStream
import dev.breaker.dictation.stt.ondevice.KeywordLoad
import dev.breaker.dictation.stt.ondevice.KeywordModel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A word stream that keeps the callback of its start, so a test says what the keyword engine heard. */
private class VoiceStream : FedWordStream {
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
 * The real handler, the real detector and the keyword source over a scripted stream, with the Home and the
 * tile take ports over one shared fake take. [initial] is the Voice control switch as the handler first reads
 * it, and [voice] is the switch from then on; [throwing] makes the read itself throw. [loads] counts the takes
 * that asked the keyword source for a word stream.
 */
private class VoiceRig(initial: Boolean = true, private val throwing: Boolean = false) {
    private val model = KeywordModel("kws-gigaspeech-3m", File("model-directory"), "digest")
    var voice: Boolean = initial
    val stream = VoiceStream()
    val background = ManualBackground()
    val main = ManualMain()
    var loads: Int = 0
    val handler = PhraseSendHandler(
        background,
        main,
        KeywordPhraseSource({ loads += 1; KeywordLoad.Ready(model) }) { _, _ -> stream },
        voiceControlOn = { if (throwing) throw IllegalStateException("the switch cannot be read") else voice },
    )
    val take = PhraseFakeTake()
    var homeSends: Int = 0
    var tileSends: Int = 0

    fun homePort(): TakePort = homeSpokenTake(take, handler) { homeSends += 1 }

    fun tilePort(): TakePort = tileSpokenTake(take, handler) { tileSends += 1 }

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
 * Voice control gates the send phrase on both Home and the tile, and the touch sends of both still finish a take
 * with the switch off. The phrase tests run the real detector; the touch tests run the real take adapters.
 */
class VoiceControlPhraseTest {

    @Test
    fun `off - a take asks for no word stream and starts no detector`() {
        val rig = VoiceRig(initial = false)
        rig.homePort().begin()
        assertEquals("app: a take with Voice control off asked for a word stream", 0, rig.loads)
        assertFalse("app: a take with Voice control off started the detector", rig.stream.running)
    }

    @Test
    fun `off - the send phrase does not finish a home take`() {
        val rig = VoiceRig(initial = false)
        rig.homePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase finished a home take with Voice control off", 0, rig.homeSends)
    }

    @Test
    fun `off - the send phrase without the apostrophe does not finish a home take`() {
        val rig = VoiceRig(initial = false)
        rig.homePort().begin()
        rig.sendPhraseNoApostrophe()
        rig.settle()
        assertEquals("app: the no-apostrophe send phrase finished a home take with Voice control off", 0, rig.homeSends)
    }

    @Test
    fun `off - the send phrase does not finish a tile take`() {
        val rig = VoiceRig(initial = false)
        rig.tilePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase finished a tile take with Voice control off", 0, rig.tileSends)
    }

    @Test
    fun `off - the send phrase without the apostrophe does not finish a tile take`() {
        val rig = VoiceRig(initial = false)
        rig.tilePort().begin()
        rig.sendPhraseNoApostrophe()
        rig.settle()
        assertEquals("app: the no-apostrophe send phrase finished a tile take with Voice control off", 0, rig.tileSends)
    }

    @Test
    fun `on - the send phrase finishes a home take once`() {
        val rig = VoiceRig(initial = true)
        rig.homePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase did not finish a home take with Voice control on", 1, rig.homeSends)
    }

    @Test
    fun `on - the send phrase without the apostrophe finishes a home take once`() {
        val rig = VoiceRig(initial = true)
        rig.homePort().begin()
        rig.sendPhraseNoApostrophe()
        rig.settle()
        assertEquals("app: the no-apostrophe send phrase did not finish a home take with Voice control on", 1, rig.homeSends)
    }

    @Test
    fun `on - the send phrase finishes a tile take once`() {
        val rig = VoiceRig(initial = true)
        rig.tilePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase did not finish a tile take with Voice control on", 1, rig.tileSends)
    }

    @Test
    fun `on - the send phrase without the apostrophe finishes a tile take once`() {
        val rig = VoiceRig(initial = true)
        rig.tilePort().begin()
        rig.sendPhraseNoApostrophe()
        rig.settle()
        assertEquals("app: the no-apostrophe send phrase did not finish a tile take with Voice control on", 1, rig.tileSends)
    }

    @Test
    fun `off in the middle of a take - the send phrase is ignored`() {
        val rig = VoiceRig(initial = true)
        rig.homePort().begin()
        rig.voice = false
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the send phrase finished a take after Voice control was switched off", 0, rig.homeSends)
    }

    @Test
    fun `each take reads the switch again - off, then on, with no rebuild`() {
        val rig = VoiceRig(initial = false)
        val port = rig.homePort()
        port.begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: an off take let the send phrase finish it", 0, rig.homeSends)
        rig.voice = true
        port.resetAfterTaken()
        port.begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: the take after the switch turned on did not take the send phrase", 1, rig.homeSends)
    }

    @Test
    fun `each take reads the switch again - on, then off, asks for no stream`() {
        val rig = VoiceRig(initial = true)
        val port = rig.homePort()
        port.begin()
        port.resetAfterTaken()
        assertEquals("app: the take with the switch on did not ask for its one stream", 1, rig.loads)
        rig.voice = false
        port.begin()
        assertEquals("app: a take after the switch turned off asked for a stream", 1, rig.loads)
    }

    @Test
    fun `a switch that cannot be read counts as off`() {
        val rig = VoiceRig(throwing = true)
        rig.homePort().begin()
        rig.sendPhrase()
        rig.settle()
        assertEquals("app: a switch that threw let a take ask for a stream", 0, rig.loads)
        assertEquals("app: a switch that threw let the send phrase finish a take", 0, rig.homeSends)
    }

    @Test
    fun `touch - with Voice control off a home send still finishes the take`() {
        val rig = VoiceRig(initial = false)
        val owner = TakeOwner()
        owner.begun(TakeOwnerKind.HOME)
        rig.take.sessionState = DictationState.RECORDING
        val adapter = HomeTakeAdapter(
            take = rig.homePort(),
            owner = owner,
            settle = TakeSettle(LazyHistoryStore { InMemoryHistoryStore() }, FakeTakenClipboard()),
            switch = ArmedSwitch(DictationServiceController(SwitchPermission(true), RecordingLauncher()), MemoryOffStore()),
            background = rig.background,
            main = rig.main,
            onLine = {},
            onState = {},
        )
        adapter.onSend()
        rig.settle()
        assertTrue("app: the Home send did not finish the take with Voice control off: ${rig.take.calls}", rig.take.calls.contains("finishTrimmed"))
    }

    @Test
    fun `touch - with Voice control off a tile send still finishes the take`() {
        val rig = VoiceRig(initial = false)
        val coordinator = TileCoordinator(
            RecordingTile(), rig.main, rig.background, rig.tilePort(), FakeModelReady(true), RecordingModelNotice(), RecordingOpener(),
        )
        coordinator.onArmedChanged(true)
        coordinator.onBegin()
        rig.settle()
        assertTrue("app: the tile take did not begin with Voice control off: ${rig.take.calls}", rig.take.calls.contains("begin"))
        coordinator.onSend()
        rig.settle()
        assertTrue("app: the tile send did not finish the take with Voice control off: ${rig.take.calls}", rig.take.calls.contains("finishTrimmed"))
    }
}
