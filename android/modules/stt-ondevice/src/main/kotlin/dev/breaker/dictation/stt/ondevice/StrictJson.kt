package dev.breaker.dictation.stt.ondevice

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** One value of a JSON text. A number keeps its raw text, so nothing is rounded on the way in. */
internal sealed class JsonValue {
    class Text(val text: String) : JsonValue()

    class Number(val raw: String) : JsonValue()

    class Items(val items: List<JsonValue>) : JsonValue()

    class Members(private val members: Map<String, JsonValue>) : JsonValue() {
        operator fun get(name: String): JsonValue? = members[name]
    }

    /** `true` or `false`; no reader here needs to tell them apart. */
    object Flag : JsonValue()

    object Null : JsonValue()
}

/** The text of a string value, or null for any other value or none. */
internal fun JsonValue?.asText(): String? = (this as? JsonValue.Text)?.text

/**
 * The value of a number written as plain digits, 0 included, or null for anything else: a sign, a
 * fraction, an exponent, a leading zero, more than 18 digits, or no number at all.
 */
internal fun JsonValue?.asWholeNumber(): Long? {
    val raw = (this as? JsonValue.Number)?.raw ?: return null
    if (raw.length > MAX_WHOLE_DIGITS || raw.any { it !in '0'..'9' }) return null
    return raw.toLong()
}

// The most digits of a whole number: any such number fits a Long.
private const val MAX_WHOLE_DIGITS = 18

// How deep arrays and objects may nest, the outer object included. The answers read here nest four deep;
// the rest is room for a member a server adds later, and an end to a text made of brackets only.
private const val MAX_DEPTH = 8

/**
 * Reads a JSON text that must be exactly one object. Hand-written, no library. A name that stands twice in one
 * object, text after the object, a byte that is not UTF-8 and an unescaped control character are all refused.
 *
 * Nothing here throws to the caller and nothing from the text reaches a message: a defect is a null result.
 */
internal object StrictJson {

    /** The object in [bytes], or null when they are not one well-formed JSON object. */
    fun readObject(bytes: ByteArray): JsonValue.Members? {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return try {
            Reader(text).readDocument()
        } catch (_: BadJson) {
            null
        }
    }

    // Thrown inside the reader only; it has no message, so no input text can reach one.
    private class BadJson : Exception()

    private class Reader(private val s: String) {
        private var pos = 0

        fun readDocument(): JsonValue.Members {
            skipSpace()
            val members = readMembers(1)
            skipSpace()
            if (pos != s.length) throw BadJson()
            return members
        }

        // JSON white space is exactly these four characters.
        private fun skipSpace() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\n' || s[pos] == '\r')) pos++
        }

        private fun peek(): Char {
            if (pos >= s.length) throw BadJson()
            return s[pos]
        }

        private fun next(): Char {
            val c = peek()
            pos++
            return c
        }

        private fun expect(ch: Char) {
            if (next() != ch) throw BadJson()
        }

        private fun readMembers(depth: Int): JsonValue.Members {
            expect('{')
            val members = HashMap<String, JsonValue>()
            skipSpace()
            if (peek() == '}') {
                pos++
                return JsonValue.Members(members)
            }
            while (true) {
                skipSpace()
                val name = readString()
                skipSpace()
                expect(':')
                if (members.containsKey(name)) throw BadJson()
                members[name] = readValue(depth)
                skipSpace()
                val end = next()
                if (end == '}') return JsonValue.Members(members)
                if (end != ',') throw BadJson()
            }
        }

        private fun readItems(depth: Int): JsonValue.Items {
            expect('[')
            val items = ArrayList<JsonValue>()
            skipSpace()
            if (peek() == ']') {
                pos++
                return JsonValue.Items(items)
            }
            while (true) {
                items.add(readValue(depth))
                skipSpace()
                val end = next()
                if (end == ']') return JsonValue.Items(items)
                if (end != ',') throw BadJson()
            }
        }

        private fun readValue(depth: Int): JsonValue {
            skipSpace()
            val c = peek()
            if ((c == '{' || c == '[') && depth == MAX_DEPTH) throw BadJson()
            return when (c) {
                '{' -> readMembers(depth + 1)
                '[' -> readItems(depth + 1)
                '"' -> JsonValue.Text(readString())
                't' -> literal("true", JsonValue.Flag)
                'f' -> literal("false", JsonValue.Flag)
                'n' -> literal("null", JsonValue.Null)
                else -> JsonValue.Number(readNumber())
            }
        }

        private fun literal(word: String, value: JsonValue): JsonValue {
            for (ch in word) expect(ch)
            return value
        }

        // The JSON number grammar: an optional minus, a zero or a digit run that does not start with zero,
        // an optional fraction, an optional exponent.
        private fun readNumber(): String {
            val start = pos
            if (peek() == '-') pos++
            if (peek() == '0') pos++ else digits()
            if (pos < s.length && s[pos] == '.') {
                pos++
                digits()
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                digits()
            }
            return s.substring(start, pos)
        }

        /** Reads past one or more digits. */
        private fun digits() {
            val begin = pos
            while (pos < s.length && s[pos] in '0'..'9') pos++
            if (pos == begin) throw BadJson()
        }

        private fun readString(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val c = next()
                if (c == '"') return out.toString()
                if (c.code < 0x20) throw BadJson()
                out.append(if (c == '\\') escaped() else c)
            }
        }

        private fun escaped(): Char =
            when (next()) {
                '"' -> '"'
                '\\' -> '\\'
                '/' -> '/'
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> hexUnit()
                else -> throw BadJson()
            }

        private fun hexUnit(): Char {
            var code = 0
            repeat(4) {
                val digit = hexValue(next())
                if (digit < 0) throw BadJson()
                code = code * 16 + digit
            }
            return code.toChar()
        }

        private fun hexValue(c: Char): Int =
            when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> -1
            }
    }
}
