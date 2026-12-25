package dev.breaker.shared.infopages

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The moving pictures, read from the class path as the app reads them. */
class InfoPagesAnimationTest {

    private val names = listOf(
        "hiw-01-home", "hiw-02-talk", "hiw-03-history", "hiw-04-appearance", "hiw-05-where",
        "hiw-06-wake", "hiw-07-model", "hiw-08-training", "hiw-09-tile", "hiw-10-move-tile",
    )

    @Test
    fun `the animation of a picture is its GIF`() {
        val head = InfoPages.animation("hiw-03-history")?.take(6)?.toByteArray()?.toString(Charsets.US_ASCII)
        assertTrue("the first bytes are $head", head == "GIF89a" || head == "GIF87a")
    }

    @Test
    fun `every picture gives the whole GIF of its own name`() {
        for (name in names) {
            val packaged = InfoPagesAnimationTest::class.java.getResource("/info-pages/pictures/$name.gif")!!.readBytes()
            assertArrayEquals(name, packaged, InfoPages.animation(name))
        }
    }

    @Test
    fun `no two pictures have the same GIF`() {
        val animations = names.map { it to InfoPages.animation(it) }
        for ((index, one) in animations.withIndex()) {
            for (other in animations.drop(index + 1)) {
                assertFalse("${one.first} and ${other.first}", one.second.contentEquals(other.second))
            }
        }
    }

    @Test
    fun `a picture without a GIF has no animation and nothing is thrown`() {
        assertNull(InfoPages.animation("no-such-picture"))
    }

    @Test
    fun `an empty name has no animation`() {
        assertNull(InfoPages.animation(""))
    }
}
