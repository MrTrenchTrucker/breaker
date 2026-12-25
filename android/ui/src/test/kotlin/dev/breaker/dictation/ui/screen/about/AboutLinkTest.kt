package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.LinkedText
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import dev.breaker.shared.infopages.InfoPage
import dev.breaker.shared.infopages.InfoPages
import dev.breaker.shared.infopages.InfoPlatform
import dev.breaker.shared.infopages.InfoSection
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The links of the About page: which words carry one, which addresses may be opened, and what the page says when no
 * app can open them. Opening needs the platform, so the host is read as text, and each of its rules is shown to fire
 * on an edited copy of the real file.
 */
class AboutLinkTest {

    private val repo = "https://github.com/MrTrenchTrucker/breaker"
    private val issues = "https://github.com/MrTrenchTrucker/breaker/issues"
    private val failed = Label("about.link.failed", "No app on this phone can open the link.", TypeRole.BODY, PaletteSlot.TEXT_MUTED)

    private fun section(id: String, paragraph: String) = InfoSection(id, null, listOf(paragraph), null, null)

    @Test
    fun `the first paragraph links the maker's name to the repository`() {
        val text = InfoPages.sections(InfoPage.ABOUT, InfoPlatform.APP).single { it.id == "what" }.paragraphs.single()
        val start = text.indexOf("MrTrenchTrucker")
        assertTrue("the first paragraph must name the maker", start > 0)
        assertEquals(
            LinkedText("about.part.intro", text, PaletteSlot.TEXT, start, 15, ScreenIntent.About("OPEN:$repo")),
            nodeOf<LinkedText>(AboutScreen().render(), "about.part.intro"),
        )
    }

    @Test
    fun `a first paragraph without the name is plain text`() {
        val screen = AboutScreen(sections = listOf(section("what", "Breaker writes what you say."))).render()
        assertEquals(
            Label("about.part.intro", "Breaker writes what you say.", TypeRole.BODY, PaletteSlot.TEXT),
            nodeOf<Label>(screen, "about.part.intro"),
        )
    }

    @Test
    fun `an open action carries its address`() {
        assertEquals("OPEN:$repo", AboutActions.open(repo))
        assertEquals("OPEN:", AboutActions.open(""))
    }

    @Test
    fun `the address of an open action is read back, and no other action has one`() {
        assertEquals(repo, AboutActions.linkIn(AboutActions.open(repo)))
        assertEquals("", AboutActions.linkIn("OPEN:"))
        for (action in listOf("LICENCES", "LICENCE:OPEN:x", "CHECK", "INSTALL", "open:$repo", " OPEN:$repo", repo, "")) {
            assertNull("must carry no address: '$action'", AboutActions.linkIn(action))
        }
    }

    @Test
    fun `only the two addresses of the layout may be opened`() {
        assertTrue(AboutActions.isKnownLink(repo))
        assertTrue(AboutActions.isKnownLink(issues))
        val refused = listOf(
            "", " ", "https://example.com", "javascript:alert(1)", "OPEN:", "OPEN:$repo", "OPEN:https://example.com",
            "OPEN:javascript:alert(1)", " $repo", "$repo ", "$repo/", "$repo.example.com", "$repo/pulls", "$issues/1",
            repo.uppercase(), repo.replace("https:", "http:"), repo.replace("https://", "https://example.com/"),
        )
        for (url in refused) assertFalse("must not be opened: '$url'", AboutActions.isKnownLink(url))
    }

    @Test
    fun `every address on the page may be opened`() {
        val opened = everyNode(AboutScreen().render()).mapNotNull { node ->
            when (node) {
                is LinkedText -> node.intent
                is Action -> node.intent
                else -> null
            }
        }.map { (it as ScreenIntent.About).action }.filter { it.startsWith("OPEN:") }
        assertEquals(listOf(repo, repo, issues, repo), opened.map { it.removePrefix("OPEN:") })
        for (action in opened) assertTrue("must be known: $action", AboutActions.isKnownLink(action.removePrefix("OPEN:")))
        assertEquals("the addresses of the layout", setOf(AboutLayout.REPO_URL, AboutLayout.ISSUES_URL), setOf(repo, issues))
    }

    @Test
    fun `an open action is no license tap and no updater row`() {
        val every = AboutState(admin = true, updateAvailable = true, installReady = true)
        for (action in listOf("OPEN:$repo", "OPEN:$issues", "OPEN:https://example.com", "OPEN:")) {
            assertNull("$action must not change the licenses", toggled(AboutLicences(open = true), action) { "text" })
            assertFalse("$action must reach no updater row", AboutIntentHandler.accepts(action, every))
        }
    }

    @Test
    fun `a link nothing can open says so directly under the buttons, before the open panel`() {
        val screen = AboutScreen()
        assertFalse("a new screen has no failed link", screen.linkFailed)
        assertFalse("no sentence before a link failed", "about.link.failed" in everyNode(screen.render()).map { it.id })
        val quiet = screen.render()
        screen.linkFailed = true
        val shown = screen.render()
        assertEquals(failed, nodeOf<Label>(shown, "about.link.failed"))
        assertEquals("nothing else on the page may change", quiet.nodes, shown.nodes - failed)
        val closedIds = shown.nodes.map { it.id }
        assertEquals("about.button.licenses", closedIds[closedIds.indexOf("about.link.failed") - 1])
        screen.licences = AboutLicences(open = true)
        val openIds = screen.render().nodes.map { it.id }
        assertEquals(
            listOf("about.link.failed", "about.licence.0"),
            openIds.dropWhile { it != "about.button.licenses" }.drop(1).take(2),
        )
    }

    private val host: String by lazy {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/screen/about/AboutHostView.kt")
        assertTrue("about link rules: no source at ${file.absolutePath}", file.isFile)
        file.readText()
    }

    private fun problemsIn(text: String): List<String> {
        val code = COMMENT.replace(text, "").replace(SPACES, " ")
        val takes = code.indexOf(TAKES_LINK)
        return listOfNotNull(
            "the next tap does not take the sentence off the page".takeUnless { code.contains("$GUARD $CLEARS") },
            "a link tap does not go to the opener and stop"
                .takeUnless { takes in 0 until code.indexOf("changeLicences(intent.action)") },
            "an address is opened without being a known one".takeUnless { code.contains("$KNOWN try { $OPENS }") },
            "more than one place opens an address".takeUnless { code.split("startActivity(").size == 2 },
        ) + listOf("ActivityNotFoundException", "SecurityException")
            .filterNot { Regex("""catch \(\w+: $it\) \{ screen\.linkFailed = true draw\(\) \}""").containsMatchIn(code) }
            .map { "a link stopped by $it is not told on the page" }
    }

    /** The host with [part], which must stand in it once, replaced by [other]. */
    private fun planted(part: String, other: String): String {
        assertEquals("about link rules: not exactly once: $part", 1, host.split(part).size - 1)
        return host.replace(part, other)
    }

    private fun assertFires(problem: String, edited: String) =
        assertTrue("'$problem' must fire, got ${problemsIn(edited)}", problem in problemsIn(edited))

    @Test
    fun `the real host opens links as the rules say`() {
        assertEquals(emptyList<String>(), problemsIn(host))
    }

    @Test
    fun `each host rule fires on an edited host`() {
        val cleared = "the next tap does not take the sentence off the page"
        assertFires(cleared, planted("screen.linkFailed = false\n            draw()", "screen.linkFailed = false"))
        assertFires(cleared, planted("screen.linkFailed = false", "screen.linkFailed = true"))
        assertFires(cleared, planted("if (screen.linkFailed) {", "if (AboutActions.linkIn(intent.action) != null) {"))
        assertFires("a link tap does not go to the opener and stop", planted("openLink(link)\n            return", "return"))
        assertFires("a link tap does not go to the opener and stop", planted("openLink(link)\n            return", "openLink(link)"))
        val unknown = "an address is opened without being a known one"
        assertFires(unknown, planted("if (!AboutActions.isKnownLink(url)) return", "if (AboutActions.isKnownLink(url)) return"))
        assertFires(unknown, planted("if (!AboutActions.isKnownLink(url)) return", ""))
        assertFires(unknown, planted("Intent.ACTION_VIEW", "Intent.ACTION_SEND"))
        assertFires("more than one place opens an address", host + "\nfun second(c: Context, i: Intent) = c.startActivity(i)\n")
        for (stop in listOf("ActivityNotFoundException", "SecurityException")) {
            val told = "a link stopped by $stop is not told on the page"
            assertFires(told, planted("(e: $stop)", "(e: IllegalStateException)"))
            val from = host.indexOf("(e: $stop)")
            assertFires(told, host.substring(0, from) + host.substring(from).replaceFirst("draw()", ""))
            assertFires(told, host.substring(0, from) + host.substring(from).replaceFirst("screen.linkFailed = true", ""))
        }
    }

    /** Whether each updater row calls the callback of its own action, and nothing else in the host calls one. */
    private fun rowsCallTheirOwn(text: String): Boolean {
        val code = COMMENT.replace(text, "").replace(SPACES, " ")
        return code.contains(ROW_CALLS) && listOf("onCheck()", "onInstall()").all { code.split(it).size == 2 }
    }

    @Test
    fun `a check tap and an install tap each call their own callback`() {
        assertTrue("the real host", rowsCallTheirOwn(host))
        val check = "AboutActions.CHECK -> onCheck()"
        val install = "AboutActions.INSTALL -> onInstall()"
        for ((line, other) in listOf(
            install to "AboutActions.INSTALL -> onCheck()", check to "AboutActions.CHECK -> onInstall()",
            install to "", check to "AboutActions.CHECK -> Unit", install to "$install.also { onCheck() }",
            "        openForBleed()\n" to "        onInstall()\n",
        )) {
            assertFalse("'$other' instead of '$line'", rowsCallTheirOwn(planted(line, other)))
        }
    }

    private companion object {
        val COMMENT = Regex("""//[^\n]*|/\*[\s\S]*?\*/""")
        val SPACES = Regex("""\s+""")
        const val ROW_CALLS = "when (intent.action) { AboutActions.CHECK -> onCheck() AboutActions.INSTALL -> onInstall() }"
        const val GUARD = "if (intent !is ScreenIntent.About) return"
        const val CLEARS = "if (screen.linkFailed) { screen.linkFailed = false draw() } val link = AboutActions.linkIn(intent.action)"
        const val TAKES_LINK = "val link = AboutActions.linkIn(intent.action) if (link != null) { openLink(link) return }"
        const val KNOWN = "if (!AboutActions.isKnownLink(url)) return"
        const val OPENS = "context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))"
    }
}
