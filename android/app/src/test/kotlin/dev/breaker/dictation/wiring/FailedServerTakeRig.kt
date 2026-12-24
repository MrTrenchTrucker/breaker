package dev.breaker.dictation.wiring

import dev.breaker.dictation.audio.MicSource
import dev.breaker.dictation.audio.MicSourceException
import dev.breaker.dictation.audio.Pcm16WavEncoder
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.SttError
import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.SttResult
import dev.breaker.dictation.core.port.Clock
import dev.breaker.dictation.overlay.TileState
import dev.breaker.dictation.stt.server.ServerLimits
import dev.breaker.dictation.stt.server.ServerTarget
import dev.breaker.dictation.stt.server.SttServerEngine
import dev.breaker.dictation.ui.HomeControl
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals

/**
 * A transcription server on the loopback address that gives [answers] in order, one for each connection, and then
 * ends. One daemon thread serves it; every wait of that thread is bounded, and [close] ends it at once.
 */
internal class ScriptedTranscriptionServer(private val answers: List<Answer>) : AutoCloseable {

    /** One reply: a status and a JSON body. */
    class Answer(val status: Int, val body: String)

    private val socket = ServerSocket(0, 1, serverLinkLoopbackAddress).also { it.soTimeout = WAIT_MS }
    private val seen = CopyOnWriteArrayList<List<String>>()

    val port: Int = socket.localPort

    /** The parts of each upload, in order. The boundary between the parts is random, so it is left out. */
    val uploads: List<List<String>> get() = seen

    init {
        Thread({ serve() }, "test-transcription-server").also { it.isDaemon = true }.start()
    }

    private fun serve() {
        try {
            for (answer in answers) socket.accept().use { answerOne(it, answer) }
        } catch (e: IOException) {
            // Closed, or no caller within the bound: the test sees the missing upload.
        }
    }

    private fun answerOne(connection: Socket, answer: Answer) {
        connection.soTimeout = WAIT_MS
        val input = connection.getInputStream().buffered()
        val head = headOf(input).split("\r\n")
        val upload = ByteArray(valueOf(head, "Content-Length")?.toInt() ?: 0)
        DataInputStream(input).readFully(upload)
        val body = String(upload, Charsets.ISO_8859_1)
        if (head.first().startsWith("POST ")) {
            val boundary = checkNotNull(valueOf(head, "Content-Type")).substringAfter("boundary=")
            seen.add(body.split("--$boundary"))
        }
        val reply = answer.body.toByteArray(Charsets.UTF_8)
        val replyHead = "HTTP/1.1 ${answer.status} Scripted\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${reply.size}\r\nConnection: close\r\n\r\n"
        connection.getOutputStream().apply { write(replyHead.toByteArray(Charsets.US_ASCII)); write(reply); flush() }
    }

    /** The request line and the headers, without the empty line after them. */
    private fun headOf(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) throw IOException("the request ended early")
            out.write(next)
            if (next == '\n'.code && out.toString("ISO-8859-1").endsWith("\r\n\r\n")) return out.toString("ISO-8859-1").dropLast(4)
        }
    }

    private fun valueOf(head: List<String>, name: String): String? =
        head.firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(":")?.trim()

    override fun close() = socket.close()

    private companion object {
        const val WAIT_MS: Int = 5_000
    }
}

/** A microphone that is a new [ScriptedMic] at each open, so a rig can record more than one take. With [openError] set it does not open. */
internal class FreshMics : MicSource {
    @Volatile
    var current: ScriptedMic = ScriptedMic()
        private set
    var openError: MicSourceException? = null

    override val sampleRateHz: Int get() = current.sampleRateHz
    override val channelCount: Int get() = current.channelCount

    override fun open() {
        current = ScriptedMic().also { it.openError = openError }
        current.open()
    }

    override fun read(buffer: ShortArray, offset: Int, lengthInShorts: Int): Int = current.read(buffer, offset, lengthInShorts)

    override fun close() = current.close()
}

/**
 * A Home that keeps what each drawing shows, by the rules of the real one: the reason stays until another line comes,
 * and the way to the tile is there only while [kept] and the question of the offer both answer true in that drawing.
 */
internal class DrawnHome(private val kept: () -> Boolean) : HomeControl {
    /** One drawing: the line, and whether it says that a tap on the tile sends the recording. */
    data class Drawing(val line: String?, val namesTheTile: Boolean)

    private val drawings = ArrayList<Drawing>()
    private var line: String? = null
    private var tileOffers: () -> Boolean = { false }

    /** What the user sees: the last drawing. */
    val shown: Drawing get() = drawings.last()

    override fun showLine(line: String?) = give(line) { false }

    override fun showFailedTake(reason: String, tileOffers: () -> Boolean) = give(reason, tileOffers)

    override fun showRecording(recording: Boolean) = refresh()

    override fun refresh() {
        drawings.add(Drawing(line, kept() && tileOffers()))
    }

    private fun give(line: String?, tileOffers: () -> Boolean) {
        this.line = line
        this.tileOffers = tileOffers
        refresh()
    }
}

/**
 * The tile and the Home take, the real record gate, the real dictation parts and the real server engine over [server].
 * Only the microphone, the phone's engine, the tile's window and the Home screen are stand-ins. The keep rule is the
 * gate's own, and Home reaches the tile by [KeptOffer], wired as the tile host and the composition root wire them.
 */
internal class FailedServerTakeRig(
    mode: SttMode,
    hasModel: Boolean,
    server: ScriptedTranscriptionServer,
    phoneAnswer: SttResult = if (hasModel) SttResult.Success("phone text") else NO_MODEL_ANSWER,
) : AutoCloseable {
    val phone = FakeSttEngine(phoneAnswer)
    val tile = RecordingTile()
    val committer = FakeCommitter()
    val opener = RecordingOpener()
    val home = DrawnHome { keptState == KeptState.KEPT }
    private val main = ManualMain()
    private var nowMs: Long = 1_000L
    private val background = ManualBackground()
    private val mics = FreshMics()
    private val controller = serverLinkArmed()
    private val owner = TakeOwner()
    private val settings = FakeSettingsStore(AppSettings(mode = mode))
    private val gate = RecordReady(
        model = FakeModelReady(hasModel),
        mode = { settings.load().mode },
        serverAddressSet = { true },
        serverAnsweredUp = { true },
        signedIn = { true },
    )
    private val component = DictationComponent(
        settings = settings,
        history = RecordingHistoryStore(),
        clock = Clock { nowMs },
        ids = SequenceIds(),
        probe = FakeProbe(reachable = true),
        localEngine = phone,
        serverEngine = SttServerEngine(
            { ServerTarget("http://" + serverLinkLoopbackAddress.hostAddress + ":" + server.port, "test-key") },
            ServerLimits(firstPollDelayMs = 1L),
        ),
        localFormatter = CountingFormatter(),
        serverFormatter = CountingFormatter(),
        wavEncoder = Pcm16WavEncoder(),
        committer = committer,
        micSource = mics,
        controller = controller,
        keepFailedServerTake = { gate.keepsFailedServerTake() },
    )
    private val coordinator =
        TileCoordinator(tile, main, background, OwnedTakePort(TakePortAdapter(component.runner), owner, TakeOwnerKind.TILE), gate, RecordingModelNotice(), opener)
    private val homeTake = HomeTakeWiring(
        take = { TakePortAdapter(component.runner) },
        history = { RecordingHistoryStore() },
        clipboard = FakeTakenClipboard(),
        switch = ArmedSwitch(controller, MemoryOffStore()),
        owner = owner,
        busy = MicBusyPortForwarder(coordinator.yield),
        background = background,
        main = main,
        modelReady = { hasModel },
        refusal = { gate.refusal() },
        keptOffer = KeptOffer { block -> main.post { block(coordinator) } },
    ).also { it.attach(home) }

    val keptState: KeptState get() = component.runner.keptState()

    fun showTheTile() {
        coordinator.onArmedChanged(true)
        settle()
    }

    /** The user takes the tile off the screen; the switch stays on. */
    fun closeTheTile() {
        coordinator.onCloseRequested()
        settle()
    }

    /** The switch of the service goes off. */
    fun switchOff() {
        coordinator.onArmedChanged(false)
        settle()
    }

    /** Lets [ms] pass. Nothing draws Home because of it. */
    fun pass(ms: Long) {
        nowMs += ms
    }

    /** The next microphone does not open, for [reason]; the user taps the Home microphone. */
    fun tapHomeWithoutAMicrophone(reason: MicSourceException.Reason) {
        mics.openError = MicSourceException("the test microphone does not open", reason = reason)
        homeTake.onTap()
        settle()
    }

    /** The other app gives the microphone back. */
    fun microphoneIsFree() {
        coordinator.yield.micBusy.set(false)
        coordinator.onWatcherCleared()
        settle()
    }

    /** A tap on the Home microphone, and the sound that follows it. */
    fun beginOnHome() {
        homeTake.onTap()
        settle()
        assertEquals("app: Home must hold the take", TakeOwnerKind.HOME, owner.current())
        awaitBounded("the capture to read twice", mics.current.secondReadEntered)
    }

    fun takeFromHome() {
        beginOnHome()
        endOnHome()
    }

    fun endOnHome() {
        homeTake.onTap()
        settle()
    }

    /** One whole take from the tile: the microphone is tapped, sound arrives, the take is ended. */
    fun takeFromTheTile() {
        showTheTile()
        beginOnTheTile()
        assertEquals("app: the tile must be recording", TileState.RECORDING, tile.states.last())
        awaitBounded("the capture to read twice", mics.current.secondReadEntered)
        coordinator.onSend()
        settle()
    }

    fun beginOnTheTile() {
        coordinator.onBegin()
        settle()
    }

    fun tapTheTile() {
        coordinator.onTap()
        settle()
    }

    private fun settle() {
        repeat(PASSES) {
            background.runAll()
            main.drain()
        }
        check(background.pending == 0 && main.pending == 0) { "app: the rig did not settle" }
    }

    override fun close() = component.close()

    private companion object {
        const val PASSES: Int = 5
        val NO_MODEL_ANSWER: SttResult = SttResult.failure(SttError.LOCAL_MODEL_MISSING, "No model installed.")
    }
}
