package dev.breaker.server.modelmirror.upstream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JsonReaderTest {
    private fun read(text: String): Any? = JsonReader.parse(text.toByteArray(Charsets.UTF_8))

    private fun assertRefused(what: String, text: String) {
        assertThrows("$what must be refused", JsonRefused::class.java) { read(text) }
    }

    @Test
    fun `every kind of value is read, white space around it or not`() {
        val text = " {\"a\" : [1, -2 ,3.5,1e2,true,false,null,{} , []],\r\n\t\"b\":{\"c\":\"d\"}} \n"
        val expected = mapOf(
            "a" to listOf(1L, -2L, 3.5, 100.0, true, false, null, emptyMap<String, Any?>(), emptyList<Any?>()),
            "b" to mapOf("c" to "d"),
        )
        assertEquals(expected, read(text))
    }

    @Test
    fun `members and items keep the order of the text`() {
        val read = read("""{"z":1,"a":2,"m":3}""") as Map<*, *>
        assertEquals(listOf("z", "a", "m"), read.keys.toList())
    }

    @Test
    fun `a whole number is a Long as far as it fits and any other number is not`() {
        assertEquals(Long.MAX_VALUE, read("9223372036854775807"))
        assertEquals(Long.MIN_VALUE, read("-9223372036854775808"))
        assertEquals(0L, read("0"))
        assertEquals("one past the end of Long", 9.223372036854775807E18, read("9223372036854775808"))
        assertEquals("a whole value written with a fraction", 1.0, read("1.0"))
    }

    @Test
    fun `escapes and text outside ASCII are read`() {
        assertEquals("\"\\/\b\u000C\n\r\tA\u00e9", read("\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u0041\\u00E9\""))
        assertEquals("\u00e9\ud83d\ude9a", read("\"\u00e9\ud83d\ude9a\""))
    }

    @Test
    fun `a member given twice is refused, also when it is null the first time`() {
        assertRefused("a member given twice", """{"a":1,"a":1}""")
        assertRefused("a null member given again", """{"a":null,"a":1}""")
        assertEquals("the same name in two objects is fine", listOf(mapOf("a" to 1L), mapOf("a" to 2L)), read("""[{"a":1},{"a":2}]"""))
    }

    @Test
    fun `text after the value or none at all is refused`() {
        assertRefused("a second value", "{} {}")
        assertRefused("a trailing comma", "[1],")
        assertRefused("an empty text", "")
        assertRefused("only white space", "  \n")
    }

    @Test
    fun `a broken list is refused`() {
        for (text in listOf("[1,]", "[,1]", "[1 2]", "[1", "{\"a\":1,}", "{\"a\"}", "{\"a\" 1}", "{a:1}", "{1:1}", "{\"a\":1", "]", "[1}")) {
            assertRefused(text, text)
        }
    }

    @Test
    fun `a broken word, number or string is refused`() {
        val texts = listOf(
            "tru", "trux", "True", "nul", "nule", "+1", "01", "-", "1.", ".5", "1e", "0x10", "NaN", "Infinity",
            "\"a", "\"\\x\"", "\"\\u12G4\"", "\"\\u12\"", "\"a\nb\"", "'a'",
        )
        for (text in texts) assertRefused(text, text)
    }

    @Test
    fun `bytes that are not UTF-8 are refused`() {
        val broken = byteArrayOf('"'.code.toByte(), 0xC3.toByte(), '"'.code.toByte())
        assertThrows(JsonRefused::class.java) { JsonReader.parse(broken) }
        assertRefused("a byte order mark", "\uFEFF{}")
    }

    @Test
    fun `the deepest level is read and one more is refused`() {
        val deepest = "[".repeat(JsonReader.MAX_DEPTH) + "]".repeat(JsonReader.MAX_DEPTH)
        read(deepest)
        assertRefused("one level more", "[$deepest]")
        assertRefused("far too deep", "[".repeat(200_000))
        assertRefused("objects count too", "{\"a\":".repeat(JsonReader.MAX_DEPTH) + "[]" + "}".repeat(JsonReader.MAX_DEPTH))
    }

    @Test
    fun `a refusal carries nothing of the text`() {
        val refused = assertThrows(JsonRefused::class.java) { read("{\"secret\":oops}") }
        assertEquals("json refused", refused.message)
        assertEquals(null, refused.cause)
    }
}
