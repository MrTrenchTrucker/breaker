package dev.breaker.server.modelmirror.upstream

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The bytes are not one JSON value by the rules of [JsonReader]. It carries nothing of the text. */
internal class JsonRefused : Exception("json refused")

/**
 * Reads one JSON value, strictly: valid UTF-8, no member given twice, nothing but white space around the value,
 * at most [MAX_DEPTH] levels. The build has no JSON library, so this is written by hand.
 *
 * An object is a `Map<String, Any?>` and an array a `List<Any?>`, both in the order of the text. A whole number that
 * fits is a [Long], every other number a [Double]; the rest is String, Boolean and null.
 */
internal object JsonReader {
    /** The deepest nesting read; the bound keeps a hostile text from using up the stack. */
    const val MAX_DEPTH = 32

    fun parse(bytes: ByteArray): Any? = Cursor(decode(bytes)).document()

    private fun decode(bytes: ByteArray): String =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            refuse()
        }
}

private fun refuse(): Nothing = throw JsonRefused()

/** One position in one text. */
private class Cursor(private val text: String) {
    private var position = 0

    fun document(): Any? {
        val value = value(0)
        skipSpace()
        if (position != text.length) refuse()
        return value
    }

    private fun value(depth: Int): Any? {
        skipSpace()
        return when (peek()) {
            '{' -> members(depth + 1)
            '[' -> items(depth + 1)
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> number()
        }
    }

    private fun members(depth: Int): Map<String, Any?> {
        val found = LinkedHashMap<String, Any?>()
        list(depth, '{', '}') {
            skipSpace()
            val name = string()
            if (found.containsKey(name)) refuse()
            skipSpace()
            expect(':')
            found[name] = value(depth)
        }
        return found
    }

    private fun items(depth: Int): List<Any?> {
        val found = ArrayList<Any?>()
        list(depth, '[', ']') { found.add(value(depth)) }
        return found
    }

    /** The parts between [open] and [close], one [part] call each, with a comma between two and none at the end. */
    private inline fun list(depth: Int, open: Char, close: Char, part: () -> Unit) {
        if (depth > JsonReader.MAX_DEPTH) refuse()
        expect(open)
        skipSpace()
        if (peek() == close) {
            position++
            return
        }
        while (true) {
            part()
            skipSpace()
            when (next()) {
                ',' -> continue
                close -> return
                else -> refuse()
            }
        }
    }

    private fun string(): String {
        expect('"')
        val built = StringBuilder()
        while (true) {
            val c = next()
            when {
                c == '"' -> return built.toString()
                c == '\\' -> built.append(escaped())
                c.code < 0x20 -> refuse()
                else -> built.append(c)
            }
        }
    }

    private fun escaped(): Char =
        when (val c = next()) {
            '"', '\\', '/' -> c
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> unicode()
            else -> refuse()
        }

    // Exactly four hex digits, no sign, no short form.
    private fun unicode(): Char {
        var code = 0
        repeat(4) {
            val digit = when (val c = next()) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> refuse()
            }
            code = code * 16 + digit
        }
        return code.toChar()
    }

    private fun number(): Any {
        val found = NUMBER.matchAt(text, position) ?: refuse()
        position = found.range.last + 1
        return found.value.toLongOrNull() ?: found.value.toDouble()
    }

    private fun <T> word(expected: String, value: T): T {
        if (!text.startsWith(expected, position)) refuse()
        position += expected.length
        return value
    }

    private fun peek(): Char = if (position < text.length) text[position] else refuse()

    private fun next(): Char = peek().also { position++ }

    private fun expect(c: Char) {
        if (next() != c) refuse()
    }

    private fun skipSpace() {
        while (position < text.length && text[position] in SPACES) position++
    }

    private companion object {
        const val SPACES = " \t\n\r"

        // The grammar of a JSON number: no plus sign, no zero in front, digits on both sides of a point.
        val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    }
}
