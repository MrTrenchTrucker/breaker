package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The holder of the front Home. A garbage collection cannot be ordered in a test, so the weak hold is pinned in the
 * source; the rest is driven directly.
 */
class HomeRedrawTest {

    private class Screen(val name: String)

    @Test
    fun `a redraw with nothing attached does nothing`() {
        HomeRedraw().redraw()
    }

    @Test
    fun `a redraw draws the attached target each time`() {
        val drawn = mutableListOf<String>()
        val screen = Screen("home")
        val subject = HomeRedraw()
        subject.attach(screen) { drawn += it.name }
        subject.redraw()
        subject.redraw()
        assertEquals(listOf("home", "home"), drawn)
    }

    @Test
    fun `the last attached target wins`() {
        val drawn = mutableListOf<String>()
        val one = Screen("one")
        val two = Screen("two")
        val subject = HomeRedraw()
        subject.attach(one) { drawn += it.name }
        subject.attach(two) { drawn += it.name }
        subject.redraw()
        assertEquals("app: only the last target is drawn, not " + one.name, listOf("two"), drawn)
    }

    @Test
    fun `the target is held through a weak reference`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/SessionEnd.kt")).code
        assertEquals("app: the attached target must be wrapped once", 1, code.split("Held(WeakReference(target), redraw)").size - 1)
        assertEquals("app: the holder must keep the weak reference", 1, code.split("val target: WeakReference<T>").size - 1)
    }
}
