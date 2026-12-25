package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The model updates in the "Your setup" card: which rows stand for which facts, which taps may start an update, and
 * how the host hands both on. The ids and the words are written out here; the host is read as text, because a view
 * needs the platform, and each of its rules is shown to fire on an edited copy.
 */
class AboutModelUpdatesTest {

    private val everyRow = AboutState(admin = true, updateAvailable = true, installReady = true)
    private val both = AboutModelUpdates(AboutModelUpdate(499, null), AboutModelUpdate(17, null))

    private fun cardOf(updates: AboutModelUpdates?, state: AboutState = everyRow): List<Node> {
        val screen = AboutScreen(versionName = "1.0.0", versionCode = 100L)
        if (updates != null) screen.modelUpdates = updates
        return nodeOf<Box>(screen.render(state), "about.part.setup").children
    }

    private fun muted(id: String, text: String) = Label(id, text, TypeRole.BODY, PaletteSlot.TEXT_MUTED)

    private fun button(id: String, action: String) =
        Action(id, "Update model", emphasis = Emphasis.SECONDARY, intent = ScreenIntent.About(action), kit = KitLook.OUTLINED)

    private val speechSentence = muted("about.setup.model-update", "A newer copy of this model is on your server (499 MB)")
    private val speechButton = button("about.setup.model-update.button", "UPDATE_MODEL")
    private val phrasesSentence = muted("about.setup.phrases-update", "A newer copy of the voice phrases model is on your server (17 MB)")
    private val phrasesButton = button("about.setup.phrases-update.button", "UPDATE_PHRASES")

    /** The nodes the card holds for [updates] and does not hold without any. */
    private fun rowsOf(updates: AboutModelUpdates): List<Node> = cardOf(updates) - cardOf(null).toSet()

    @Test
    fun `without a newer copy the card has no row for a model`() {
        val without = listOf("about.setup.title", "about.setup.app-version", "about.check", "about.install", "about.status")
        assertEquals("before the app has looked", without, cardOf(null).map { it.id })
        assertEquals("after it found nothing", without, cardOf(AboutModelUpdates(null, null, busy = true)).map { it.id })
    }

    @Test
    fun `each model with a newer copy has its sentence and its button, under the updater rows and their sentence`() {
        assertEquals(listOf(speechSentence, speechButton, phrasesSentence, phrasesButton), rowsOf(both))
        assertEquals(
            listOf(
                "about.setup.title", "about.setup.app-version", "about.check", "about.install", "about.status",
                "about.setup.model-update", "about.setup.model-update.button",
                "about.setup.phrases-update", "about.setup.phrases-update.button",
            ),
            cardOf(both).map { it.id },
        )
        assertEquals("the speech model alone", listOf(speechSentence, speechButton), rowsOf(both.copy(phrases = null)))
        assertEquals("the voice phrases alone", listOf(phrasesSentence, phrasesButton), rowsOf(both.copy(speech = null)))
    }

    @Test
    fun `a failed app check says so under the app's own rows and above the model rows`() {
        val card = cardOf(both.copy(phrases = null), AboutState(admin = true, failed = true))
        assertEquals(
            listOf(
                "about.setup.title", "about.setup.app-version", "about.check", "about.status",
                "about.setup.model-update", "about.setup.model-update.button",
            ),
            card.map { it.id },
        )
        assertEquals("the sentence of the failed check", muted("about.status", "That did not work. Try again."), card[3])
    }

    @Test
    fun `while a download runs the sentences stay and no button is there`() {
        assertEquals(listOf(speechSentence, phrasesSentence), rowsOf(both.copy(busy = true)))
    }

    @Test
    fun `what the app says stands as it is under the button of its own model`() {
        val ask = "You are on mobile data. Tap Update model again to use 499 MB."
        val asked = both.copy(speech = AboutModelUpdate(499, ask))
        assertEquals(
            listOf(speechSentence, speechButton, muted("about.setup.model-update.line", ask), phrasesSentence, phrasesButton),
            rowsOf(asked),
        )
        val failed = both.copy(phrases = AboutModelUpdate(17, "It did not work."), busy = true)
        assertEquals(listOf(speechSentence, phrasesSentence, muted("about.setup.phrases-update.line", "It did not work.")), rowsOf(failed))
    }

    @Test
    fun `the install row stays the one raised button of the card`() {
        val raised = cardOf(both).filterIsInstance<Action>().filter { it.kit == KitLook.RAISED }.map { it.id }
        assertEquals(listOf("about.install"), raised)
    }

    @Test
    fun `a tap starts an update only while its button is there`() {
        assertTrue("the speech model", both.offers("UPDATE_MODEL"))
        assertTrue("the voice phrases", both.offers("UPDATE_PHRASES"))
        assertFalse("no newer speech model", both.copy(speech = null).offers("UPDATE_MODEL"))
        assertFalse("no newer voice phrases", both.copy(phrases = null).offers("UPDATE_PHRASES"))
        for (action in listOf("UPDATE_MODEL", "UPDATE_PHRASES")) {
            assertFalse("a download runs: $action", both.copy(busy = true).offers(action))
            assertFalse("no fact at all: $action", AboutModelUpdates().offers(action))
        }
        for (action in listOf("CHECK", "INSTALL", "LICENCES", "OPEN:", "", "UPDATE", "update_model")) {
            assertFalse("not an update: '$action'", both.offers(action))
        }
    }

    @Test
    fun `an update tap is no licence tap, no link and no updater row`() {
        for (action in listOf(AboutActions.UPDATE_MODEL, AboutActions.UPDATE_PHRASES)) {
            assertEquals("$action must not change the licences", null, toggled(AboutLicences(open = true), action) { "text" })
            assertEquals("$action must open no address", null, AboutActions.linkIn(action))
            assertFalse("$action must reach no updater row", AboutIntentHandler.accepts(action, everyRow))
        }
    }

    private val host: String by lazy {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/screen/about/AboutHostView.kt")
        assertTrue("the host was not found at ${file.absolutePath}", file.isFile)
        file.readText()
    }

    /** The rules of the host: what each asks for, the code that meets it, and an edit of that code that breaks it. */
    private val hostRules = listOf(
        Triple("the speech callback is not stored", "onUpdateSpeech = onSpeech", "onUpdateSpeech = onPhrases"),
        Triple("the phrases callback is not stored", "onUpdatePhrases = onPhrases", "onUpdatePhrases = onSpeech"),
        Triple("the speech facts are not kept together", "speechMb?.let { AboutModelUpdate(it, speechLine) }", "speechMb?.let { AboutModelUpdate(it, null) }"),
        Triple(
            "the phrases facts are not kept together",
            "phrasesMb?.let { AboutModelUpdate(it, phrasesLine) }, busy)",
            "phrasesMb?.let { AboutModelUpdate(it, phrasesLine) })",
        ),
        Triple("new facts are not drawn", "screen.modelUpdates = facts draw() }", "screen.modelUpdates = facts }"),
        Triple(
            "a tap does not go to the callback of its own model, and only while it is offered",
            "if (screen.modelUpdates.offers(intent.action)) { if (intent.action == AboutActions.UPDATE_MODEL) onUpdateSpeech() else onUpdatePhrases() return }",
            "onUpdateSpeech()",
        ),
    )

    private fun hostProblemsIn(code: String): List<String> = hostRules.filterNot { it.second in code }.map { it.first }

    @Test
    fun `the host keeps the facts, draws them and hands a tap to its own callback`() {
        val code = host.replace(Regex("""//[^\n]*|/\*[\s\S]*?\*/"""), "").replace(Regex("""\s+"""), " ")
        assertEquals("the real host", emptyList<String>(), hostProblemsIn(code))
        for ((problem, real, broken) in hostRules) {
            assertEquals("must stand in the host once: $real", 2, code.split(real).size)
            assertEquals("the edit of its own rule only", listOf(problem), hostProblemsIn(code.replace(real, broken)))
        }
    }
}
