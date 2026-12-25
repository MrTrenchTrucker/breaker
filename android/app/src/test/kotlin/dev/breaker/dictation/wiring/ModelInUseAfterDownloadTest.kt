package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.SttMode
import dev.breaker.dictation.core.model.ThemeMode
import dev.breaker.dictation.stt.ondevice.KEYWORD_MODEL_ID
import dev.breaker.dictation.stt.ondevice.LocalModelStore
import dev.breaker.shared.models.ModelEntry
import dev.breaker.shared.models.ModelRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Which speech model is in use after a download asked for in Settings. A driver who chose Later has no model on the
 * phone; one download in Settings has to be enough, whichever model it is. A model in use that works stays in use.
 *
 * The store, the readiness, the write and the downloader are the app's own; the files are small stand-ins, the queues
 * are run by hand, and [log] keeps what each screen reads when it is drawn. That LauncherEntry.kt builds the same
 * answer is held by SettingsDownloadSelectGateTest.
 */
internal class ModelInUseAfterDownloadTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val settings = FakeSettingsStore()
    private val store by lazy { LocalModelStore(File(tmp.root, "models")) }
    private val ready by lazy { StoreModelReady(store) { settings.load().modelSize } }
    private val background = ModelQueueBackground()
    private val main = ModelQueueMain()
    private val log = ArrayList<String>()
    private var metered = false

    /** What the install does to the phone; it puts the model there unless a test says otherwise. */
    private var onInstall: (String) -> InstallOutcome = { id -> put(id); InstallOutcome.Installed }

    private val notice = object : ModelDownloadNotice {
        override fun downloading(sentence: String) = Unit
        override fun done() = draw("Settings")
        override fun failed(sentence: String) = draw("Settings")
    }

    private val downloader by lazy {
        ModelDownloader(
            installer = object : ModelInstallPort {
                override fun install(entry: ModelEntry): InstallOutcome = onInstall(entry.id)
            },
            selectedId = { settings.load().modelSize },
            background = background,
            main = main,
            notice = notice,
            metered = { metered },
        )
    }

    /** The answer Settings gives with each download it asks for; the app makes a new one at each press. */
    private val answer: (DownloadOutcome) -> Unit
        get() = selectOnDoneUnlessInUseReady(modelSelectWriterFor(settings, store), ready::isReady) { draw("Home") }

    private fun draw(screen: String) {
        log.add("$screen: ${settings.load().modelSize} ${if (ready.isReady()) "ready" else "not downloaded"}")
    }

    /** Puts every file of the model [id] on the phone. */
    private fun put(id: String) {
        val names = checkNotNull(ModelRegistry.byId(id)?.files)
        val unpacked = listOf(names.encoder, names.decoder, names.joiner, names.tokens).map { "${LocalModelStore.EXTRACTED_DIR}/$it" }
        for (path in unpacked + LocalModelStore.ARCHIVE_NAME) {
            File(tmp.root, "models/$id/$path").apply { parentFile.mkdirs() }.writeText("x")
        }
    }

    private fun takeModelAway(id: String) = File(tmp.root, "models/$id/${LocalModelStore.EXTRACTED_DIR}/tokens.txt").writeText("")

    private fun pressDownload(id: String) = downloader.requestDownload(id, answer)

    private fun runQueues() {
        while (background.queued + main.queued > 0) {
            background.runAll()
            main.runAll()
        }
    }

    private fun use(id: String) = settings.save(settings.load().copy(modelSize = id))

    private fun inUse(): String = settings.load().modelSize

    /** What a tap on the microphone answers in Local mode: null when a take may begin. */
    private fun tapAnswer(): String? = RecordReady(ready, { SttMode.LOCAL }, { false }, { false }, { false }).refusal()

    @Test
    fun `after Later one download in Settings is enough for Home and for a take`() {
        assertEquals("app: no model is on the phone", ModelSentences.NO_MODEL, tapAnswer())
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: the model on the phone is the one in use", "parakeet", inUse())
        assertNull("app: a take may begin", tapAnswer())
        assertEquals("app: each screen is drawn after the save", listOf("Home: parakeet ready", "Settings: parakeet ready"), log)
    }

    @Test
    fun `a model in use that is ready stays in use`() {
        put("small")
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: the driver's working model is not swapped", "small", inUse())
        assertTrue("app: the other model is on the phone", ready.isReadyFor("parakeet"))
    }

    @Test
    fun `small takes the place of a parakeet that is not on the phone`() {
        use("parakeet")
        assertEquals("app: the model in use is not on the phone", ModelSentences.NO_MODEL, tapAnswer())
        pressDownload("small")
        runQueues()
        assertEquals("app: the model on the phone is the one in use", "small", inUse())
        assertNull("app: a take may begin", tapAnswer())
        assertEquals("app: each screen is drawn after the save", listOf("Home: small ready", "Settings: small ready"), log)
    }

    @Test
    fun `a parakeet in use that is ready is not swapped for small`() {
        use("parakeet")
        put("parakeet")
        pressDownload("small")
        runQueues()
        assertEquals("app: the driver's working model is not swapped", "parakeet", inUse())
        assertTrue("app: the other model is on the phone", ready.isReadyFor("small"))
    }

    @Test
    fun `settings changed while the download runs stay as changed`() {
        val atPress = settings.load()
        val changed = atPress.copy(themeMode = ThemeMode.LIGHT, preloadModel = !atPress.preloadModel)
        assertNotEquals("app: the theme is another one", atPress.themeMode, changed.themeMode)
        onInstall = { id -> settings.save(changed); put(id); InstallOutcome.Installed }
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: both changes and the new model in use", changed.copy(modelSize = "parakeet"), settings.load())
    }

    @Test
    fun `the download of the model in use itself shows on a Home that is open`() {
        pressDownload("small")
        runQueues()
        assertEquals("app: both screens", listOf("Home: small ready", "Settings: small ready"), log)
    }

    @Test
    fun `whether the model in use is ready is asked when the download ends`() {
        onInstall = { id -> put(id); put("small"); InstallOutcome.Installed }
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: ready by the end, so it stays", "small", inUse())
        onInstall = { id -> put(id); takeModelAway("small"); InstallOutcome.Installed }
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: ready at the press and not at the end, so the download takes its place", "parakeet", inUse())
    }

    @Test
    fun `any other end changes nothing, whether the model in use is ready or not`() {
        val others = listOf(DownloadOutcome.Failed("no"), DownloadOutcome.AlreadyRunning, DownloadOutcome.NeedsConfirm("parakeet", 465))
        put("parakeet")
        for (state in listOf("not ready", "ready")) {
            if (state == "ready") put("small")
            for (outcome in others) answer(outcome)
            runQueues()
            assertEquals("app: the model in use, $state", "small", inUse())
        }
        assertEquals("app: and no screen is drawn for it", emptyList<String>(), log)
    }

    @Test
    fun `the ask on mobile data changes nothing and the yes to it does`() {
        metered = true
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: only asked", "small", inUse())
        pressDownload("parakeet")
        runQueues()
        assertEquals("app: the yes loaded it", "parakeet", inUse())
    }

    @Test
    fun `a setting saved on the open screen afterwards keeps the new model in use`() {
        val onScreen = WakeSwitchSettingsStore(ProbeRefreshingSettingsStore(settings) {}) {}
        assertEquals("app: the screen was drawn before the download", "small", onScreen.load().modelSize)
        pressDownload("parakeet")
        runQueues()
        onScreen.save(onScreen.load().copy(preloadModel = false))
        assertEquals("app: the save on the screen", "parakeet" to false, inUse() to settings.load().preloadModel)
    }

    @Test
    fun `the voice phrases never become the speech model in use`() {
        answer(DownloadOutcome.Done(KEYWORD_MODEL_ID))
        assertEquals("app: the phrases hold no speech model", "small", inUse())
    }
}
