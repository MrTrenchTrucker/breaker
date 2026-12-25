package dev.breaker.dictation.ui.screen.howitworks

import dev.breaker.dictation.ui.gate.withoutComments
import dev.breaker.dictation.ui.render.pinBodyOf
import dev.breaker.dictation.ui.render.pinFlat
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The moving pictures of the How it works page, pinned as text, because decoding and playing them needs the platform.
 * Comments are taken out first. Each rule is shown to fire on an edited copy of the real files.
 */
class MovingPicturesRulesTest {

    private val pictures: String by lazy { sourceOf("render/InfoPictures.kt") }
    private val host: String by lazy { sourceOf("screen/howitworks/HowItWorksHostView.kt") }

    private fun sourceOf(relative: String): String {
        val file = File("src/main/kotlin/dev/breaker/dictation/ui/$relative")
        assertTrue("moving pictures rules: no source at ${file.absolutePath}", file.isFile)
        return file.readText()
    }

    /** The named problems with the two sources; an empty list means every rule holds. */
    private fun problemsIn(picturesText: String, hostText: String): List<String> {
        val code = withoutComments(picturesText)
        val flat = pinFlat(code)
        val place = pinFlat(pinBodyOf(code, "fun placePictures("))
        val moving = pinBodyOf(code, "fun movingOf(")
        val view = pinBodyOf(code, "class PictureView(")
        val attach = pinFlat(pinBodyOf(view, "fun onAttachedToWindow()"))
        val detach = pinFlat(pinBodyOf(view, "fun onDetachedFromWindow()"))
        val measure = pinFlat(pinBodyOf(view, "fun onMeasure("))
        val hostCode = pinFlat(withoutComments(hostText))
        return listOfNotNull(
            NO_DECODE.takeUnless { code.contains("ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))") },
            HARD_CAST.takeUnless { flat.contains("ByteBuffer.wrap(bytes))) as? AnimatedImageDrawable ") },
            NO_CATCH.takeUnless { flat.contains("} catch (failure: Exception) { null }") },
            IN_VIEW.takeIf { view.contains("ImageDecoder") },
            NO_CHOICE.takeUnless { moving.contains("pictureKind(bytes != null, animationsOn)") },
            READ_UNASKED.takeUnless { moving.contains("if (animationsOn) animationOf(name) else null") },
            CHOICE_TURNED.takeUnless { pinFlat(moving).contains("PictureKind.GIF -> bytes?.let(::gifOf) PictureKind.PNG -> null }") },
            SETTING_DROPPED.takeUnless { place.contains("movingOf(name, animationOf, animationsOn)") },
            NOT_STARTED.takeUnless {
                place.contains("if (moving != null) { picture.setImageDrawable(moving) moving.start() } else {")
            },
            NO_STILL.takeUnless {
                place.contains("else { val bytes = bytesOf(name) picture.setImageBitmap(BitmapFactory.decodeByteArray(")
            },
            NO_WORDS.takeUnless { place.contains("?: continue) } picture.contentDescription = section.alt picture.") },
            COUNTED.takeIf { code.contains("repeatCount", ignoreCase = true) },
            NO_WIDTH_RULE.takeUnless {
                measure.contains("if (source == null) { super.onMeasure(") && measure.contains("return } val wide = pictureWidthPx(")
            },
            NO_RETURN.takeUnless { attach.contains("super.onAttachedToWindow() (drawable as? Animatable)?.start() }") },
            NO_STOP.takeUnless { detach.contains("{ (drawable as? Animatable)?.stop() super.onDetachedFromWindow() }") },
            NO_GIF_BYTES.takeUnless { hostCode.contains("{ InfoPages.animation(it) }") },
            SETTING_UNREAD.takeUnless { hostCode.contains("}, ValueAnimator.areAnimatorsEnabled())") },
            VERSION_CHECK.takeIf { code.contains("Build.VERSION.SDK_INT") || hostCode.contains("Build.VERSION.SDK_INT") },
        )
    }

    /** [text] with [part] replaced by [other]; fails by name when [part] is not exactly once in [text]. */
    private fun replaceOnce(text: String, part: String, other: String): String {
        assertEquals("moving pictures rules: not exactly once: $part", 1, text.split(part).size - 1)
        return text.replace(part, other)
    }

    private fun assertPicturesFire(problem: String, part: String, other: String) =
        assertEquals(listOf(problem), problemsIn(replaceOnce(pictures, part, other), host))

    private fun assertHostFires(problem: String, part: String, other: String) =
        assertEquals(listOf(problem), problemsIn(pictures, replaceOnce(host, part, other)))

    @Test
    fun `the real files meet every rule`() {
        assertEquals(emptyList<String>(), problemsIn(pictures, host))
    }

    @Test
    fun `a GIF decoded as one still picture is reported`() {
        assertPicturesFire(NO_DECODE, "ImageDecoder.decodeDrawable(", "ImageDecoder.decodeBitmap(")
    }

    @Test
    fun `a GIF that is not readable falls back to the PNG`() {
        assertPicturesFire(HARD_CAST, " as? AnimatedImageDrawable\n", " as AnimatedImageDrawable\n")
        assertPicturesFire(NO_CATCH, "} catch (failure: Exception) {\n    null\n}", "} finally {\n}")
        assertPicturesFire(NO_STILL, "BitmapFactory.decodeByteArray(", "BitmapFactory.decodeStream(")
    }

    @Test
    fun `a decode inside the view class is reported`() {
        val line = "    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {\n"
        assertPicturesFire(IN_VIEW, line, "    private val second = ImageDecoder.createSource(resources, id)\n\n" + line)
    }

    @Test
    fun `a choice that leaves out the phone's animations is reported`() {
        assertPicturesFire(NO_CHOICE, "pictureKind(bytes != null, animationsOn)", "pictureKind(bytes != null, true)")
        assertPicturesFire(READ_UNASKED, "if (animationsOn) animationOf(name) else null", "animationOf(name)")
        assertHostFires(SETTING_UNREAD, "ValueAnimator.areAnimatorsEnabled()", "true")
        assertHostFires(SETTING_UNREAD, "ValueAnimator.areAnimatorsEnabled()", "!ValueAnimator.areAnimatorsEnabled()")
    }

    @Test
    fun `a choice that never ends in the GIF is reported`() {
        assertPicturesFire(
            CHOICE_TURNED,
            "PictureKind.GIF -> bytes?.let(::gifOf)\n        PictureKind.PNG -> null\n",
            "PictureKind.GIF -> null\n        PictureKind.PNG -> bytes?.let(::gifOf)\n",
        )
        assertPicturesFire(SETTING_DROPPED, "movingOf(name, animationOf, animationsOn)", "movingOf(name, animationOf, false)")
        assertPicturesFire(NOT_STARTED, "if (moving != null) {", "if (moving != null && false) {")
    }

    @Test
    fun `a GIF that loses what the PNG has is reported`() {
        val words = "        picture.contentDescription = section.alt\n"
        assertPicturesFire(NO_WORDS, words, "        if (moving == null)\n    $words")
        assertPicturesFire(NO_WIDTH_RULE, "if (source == null) {", "if (source == null || source is Animatable) {")
    }

    @Test
    fun `a GIF that plays a counted number of times is reported`() {
        val line = "        picture.adjustViewBounds = true\n"
        assertPicturesFire(COUNTED, line, line + "        moving?.repeatCount = 0\n")
        assertPicturesFire(COUNTED, line, line + "        moving?.setRepeatCount(0)\n")
    }

    @Test
    fun `a GIF that never starts or never stops is reported`() {
        assertPicturesFire(NOT_STARTED, "            moving.start()\n", "")
        assertPicturesFire(NO_RETURN, "        (drawable as? Animatable)?.start()\n", "")
        assertPicturesFire(NO_STOP, "        (drawable as? Animatable)?.stop()\n", "")
    }

    @Test
    fun `a host that gives no GIF is reported`() {
        assertHostFires(NO_GIF_BYTES, "{ InfoPages.animation(it) }", "{ null }")
    }

    @Test
    fun `a call that stands in a comment only is reported`() {
        assertPicturesFire(NOT_STARTED, "            moving.start()\n", "            // moving.start()\n")
        assertHostFires(NO_GIF_BYTES, "{ InfoPages.animation(it) }", "{ null /* { InfoPages.animation(it) } */ }")
    }

    @Test
    fun `a check of the Android version is reported in either file`() {
        val check = "    private val old = android.os.Build.VERSION.SDK_INT\n"
        val view = "private class PictureView(context: Context) : ImageView(context) {\n"
        assertPicturesFire(VERSION_CHECK, view, view + check)
        assertHostFires(VERSION_CHECK, ") : ScrollView(context) {\n", ") : ScrollView(context) {\n$check")
    }

    @Test
    fun `every name the rules ask for is missed when it is gone`() {
        val inPictures = listOf(
            "ImageDecoder.decodeDrawable", "AnimatedImageDrawable", ".start()", "BitmapFactory.decodeByteArray",
            "onDetachedFromWindow", "pictureKind(",
        )
        for (name in inPictures) {
            assertTrue("nothing reported without $name", problemsIn(pictures.replace(name, "gone"), host).isNotEmpty())
        }
        for (name in listOf("InfoPages.animation", "ValueAnimator.areAnimatorsEnabled()")) {
            assertTrue("nothing reported without $name", problemsIn(pictures, host.replace(name, "gone")).isNotEmpty())
        }
    }

    private companion object {
        const val NO_DECODE = "the GIF is not decoded as a drawable"
        const val HARD_CAST = "a drawable that does not move is not turned down"
        const val NO_CATCH = "a failed decode is not caught"
        const val IN_VIEW = "the view class decodes"
        const val NO_CHOICE = "the kind is not chosen by pictureKind"
        const val READ_UNASKED = "a GIF is read when animations are off"
        const val CHOICE_TURNED = "the choice of the GIF does not give the GIF"
        const val SETTING_DROPPED = "the phone's animations do not reach the choice"
        const val NOT_STARTED = "a placed GIF is not started"
        const val NO_WORDS = "a picture that moves does not say what it shows"
        const val COUNTED = "a GIF does not play as often as its file says"
        const val NO_WIDTH_RULE = "a picture that moves is not measured by the width rule"
        const val NO_STILL = "the PNG does not stand in for the GIF"
        const val NO_RETURN = "a GIF does not start again in the window"
        const val NO_STOP = "a GIF does not stop when the view leaves the window"
        const val NO_GIF_BYTES = "the host gives no GIF"
        const val SETTING_UNREAD = "the host does not ask for the phone's animations"
        const val VERSION_CHECK = "a check of the Android version is written"
    }
}
