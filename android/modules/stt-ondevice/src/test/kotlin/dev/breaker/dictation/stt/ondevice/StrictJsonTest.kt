package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The JSON grammar the two source readers stand on. */
class StrictJsonTest {

    private fun read(text: String): JsonValue.Members? = StrictJson.readObject(text.toByteArray())

    /** The one member `v` of an object whose value is written as [raw]. */
    private fun value(raw: String): JsonValue? = read("{\"v\":$raw}")?.get("v")

    @Test
    fun `each kind of value is read as what it is`() {
        assertEquals("text", "x", value("\"x\"").asText())
        assertEquals("number", 42L, value("42").asWholeNumber())
        assertSame("null", JsonValue.Null, value("null"))
        assertSame("true", JsonValue.Flag, value("true"))
        assertSame("false", JsonValue.Flag, value("false"))
        assertEquals("list", listOf(1L, 2L), (value("[1, 2 ]") as JsonValue.Items).items.map { it.asWholeNumber() })
        assertEquals("empty list", 0, (value("[ ]") as JsonValue.Items).items.size)
        assertEquals("object", 7L, (value("{ \"a\" : 7 }") as JsonValue.Members)["a"].asWholeNumber())
        assertNull("a member that is not there", read("{ }")!!["v"])
    }

    @Test
    fun `a value of another kind is neither text nor a whole number`() {
        for (raw in listOf("null", "true", "[]", "{}", "[\"x\"]")) {
            assertNull("$raw as text", value(raw).asText())
            assertNull("$raw as number", value(raw).asWholeNumber())
        }
        assertNull("a number as text", value("1").asText())
        assertNull("text as a number", value("\"1\"").asWholeNumber())
        assertNull("nothing as text", (null as JsonValue?).asText())
    }

    @Test
    fun `a whole number is plain digits and fits`() {
        assertEquals("zero", 0L, value("0").asWholeNumber())
        assertEquals("18 digits", 999_999_999_999_999_999L, value("9".repeat(18)).asWholeNumber())
        for (raw in listOf("-0", "-1", "1.0", "1e2", "1E+2", "1".repeat(19), "9".repeat(400))) {
            assertNotNull("$raw is a number", value(raw))
            assertNull("$raw is no whole number the phone takes", value(raw).asWholeNumber())
        }
    }

    @Test
    fun `text that is not a JSON number is refused`() {
        for (raw in listOf("01", "00", "+1", "-", ".5", "1.", "1.e2", "1e", "1e+", "0x1", "NaN", "\u0661", "1 2", "--1")) {
            assertNull("'$raw'", read("{\"v\":$raw}"))
        }
    }

    @Test
    fun `escapes in text are read`() {
        val all = "\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u00e9\\u00E9\""
        assertEquals("\"\\/\b\u000C\n\r\t\u00e9\u00e9", value(all).asText())
        assertEquals("text beyond ASCII", "\u00e9\u20ac", value("\"\u00e9\u20ac\"").asText())
        for (raw in listOf("\"\\x\"", "\"\\u12\"", "\"\\u12g4\"", "\"\\", "\"open", "\"a\nb\"", "\"a\u0001\"")) {
            assertNull("'$raw'", read("{\"v\":$raw}"))
        }
    }

    @Test
    fun `a name that stands twice in one object is refused, at any depth`() {
        assertNull("at the top", read("{\"a\":1,\"a\":1}"))
        assertNull("written another way", read("{\"a\":1,\"\\u0061\":1}"))
        assertNull("in a list", read("{\"v\":[{\"a\":1,\"a\":2}]}"))
        assertNotNull("once in each of two objects", read("{\"a\":{\"a\":1}}"))
    }

    @Test
    fun `text around the object is refused, white space is not`() {
        assertNotNull("white space", read(" \t\r\n{ \"a\" : 1 , \"b\" : [ ] } \n"))
        for (text in listOf("", " ", "[]", "\"x\"", "5", "null", "{} x", "{}{}", "{},", "\uFEFF{}", "\u00a0{}")) {
            assertNull("'$text'", read(text))
        }
    }

    @Test
    fun `broken structure is refused`() {
        val broken = listOf(
            "{", "{\"a\"", "{\"a\"}", "{\"a\":}", "{\"a\":1", "{\"a\":1,}", "{,}", "{a:1}", "{'a':1}", "{\"a\" 1}", "{\"a\":1 \"b\":2}",
            "{\"a\":[1,]}", "{\"a\":[,1]}", "{\"a\":[1 2]}", "{\"a\":[1}", "{\"a\":[1", "{\"a\":[}", "{\"a\":tru}", "{\"a\":nul", "{\"a\":True}",
        )
        for (text in broken) assertNull("'$text'", read(text))
    }

    @Test
    fun `eight levels are read and a ninth is refused`() {
        // The outer object is the first level.
        for ((open, close) in listOf("[" to "]", "{\"a\":" to "}")) {
            val inner = if (open == "[") "" else "1"
            assertNotNull("eight levels of $open", value(open.repeat(7) + inner + close.repeat(7)))
            assertNull("nine levels of $open", value(open.repeat(8) + inner + close.repeat(8)))
        }
        assertNull("brackets without an end", read("{\"v\":" + "[".repeat(100_000)))
    }

    @Test
    fun `bytes that are not UTF-8 are refused`() {
        val head = "{\"v\":\"".toByteArray()
        val tail = "\"}".toByteArray()
        assertNotNull("control, the same text with a plain byte", StrictJson.readObject(head + byteArrayOf(0x41) + tail))
        for (bad in listOf(byteArrayOf(0xFF.toByte()), byteArrayOf(0xC3.toByte()), byteArrayOf(0xC0.toByte(), 0x80.toByte()))) {
            assertNull("bytes ${bad.toList()}", StrictJson.readObject(head + bad + tail))
        }
    }
}
