package dev.breaker.dictation.ui.screen.firstrun

import dev.breaker.dictation.ui.screen.onboarding.FirstRunModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which model's source line the download page shows: the pressed one's, and on a page that was built again during a
 * download the one line that can be meant. The line is the app's, unchanged, and there is none before the app has one.
 */
class FirstRunSourceTest {
    private val models = listOf("small", "parakeet").map { FirstRunModel(id = it, label = it, rating = 1, sizeMb = 349, ready = false) }

    /** A source whose app answers with [lines], a line for each model id. */
    private fun sourceOver(lines: Map<String, String>): FirstRunSource = FirstRunSource().apply { reader = { lines[it] } }

    @Test
    fun `there is no line before the app gives its answers`() {
        val source = FirstRunSource()
        assertNull("before a press", source.lineFor(models))
        source.pressed("small")
        assertNull("after a press", source.lineFor(models))
    }

    @Test
    fun `a press shows the line of the pressed model and of no other`() {
        val source = sourceOver(mapOf("small" to "From here", "parakeet" to " From there "))
        source.pressed("parakeet")
        assertEquals("as the app gives it", " From there ", source.lineFor(models))
        source.pressed("small")
        assertEquals("the last press counts", "From here", source.lineFor(models))
    }

    @Test
    fun `a pressed model whose source is not known yet has no line, whatever is known of another`() {
        val source = sourceOver(mapOf("small" to "From here"))
        source.pressed("parakeet")
        assertNull(source.lineFor(models))
    }

    @Test
    fun `the answer is asked again each time`() {
        val lines = mutableMapOf<String, String>()
        val source = sourceOver(lines)
        source.pressed("small")
        assertNull("while the source is being asked", source.lineFor(models))
        lines["small"] = "From here"
        assertEquals("once it is known", "From here", source.lineFor(models))
    }

    @Test
    fun `a page built again during a download shows the one line there is, and none when two differ`() {
        assertEquals("one model has a line", "From here", sourceOver(mapOf("parakeet" to "From here")).lineFor(models))
        assertEquals("both have the same", "From here", sourceOver(mapOf("small" to "From here", "parakeet" to "From here")).lineFor(models))
        assertNull("they differ", sourceOver(mapOf("small" to "From here", "parakeet" to "From there")).lineFor(models))
    }

    @Test
    fun `a blank answer is no line`() {
        val source = sourceOver(mapOf("small" to "  "))
        assertNull("built again", source.lineFor(models))
        source.pressed("small")
        assertNull("pressed", source.lineFor(models))
    }
}
