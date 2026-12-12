package dev.breaker.dictation.wiring

import dev.breaker.shared.api.TrainingJob
import dev.breaker.shared.api.TrainingJobFailure
import dev.breaker.shared.api.TrainingJobState
import dev.breaker.shared.api.TrainingJobStatus
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Reads the two JSON answers of the training contract into its shared types: `TrainingJob` (the start, 200 or
 * 202) and `TrainingJobStatus` (the status, 200).
 *
 * A small strict reader in the shape of [ServiceStatusJson]: this app holds no JSON library and adds none. The
 * body must be strict UTF-8 and exactly one JSON object; a key may not repeat; `job_id` and `state` are strings
 * and required; `failure` is a string or null and may be missing; `state` and `failure` must name a value the
 * contract knows (lower case); an unknown member is skipped, whatever its value, up to [MAX_DEPTH] deep; and
 * nothing may follow the object. A failure is present exactly when the state is failed. Anything else reads
 * as no answer (null). Nothing read is logged.
 */
internal object TrainingJobJson {

    private const val MAX_DEPTH: Int = 8

    /** The start answer, or null when [body] is not exactly one valid `TrainingJob`. */
    fun job(body: ByteArray): TrainingJob? {
        val fields = fields(body) ?: return null
        val id = fields[JOB_ID] ?: return null
        val state = stateOf(fields[STATE]) ?: return null
        return TrainingJob(id, state)
    }

    /** The status answer, or null when [body] is not exactly one valid `TrainingJobStatus`. */
    fun status(body: ByteArray): TrainingJobStatus? {
        val fields = fields(body) ?: return null
        val id = fields[JOB_ID] ?: return null
        val state = stateOf(fields[STATE]) ?: return null
        val failureText = fields[FAILURE]
        val failure = if (failureText == null) null else (failureOf(failureText) ?: return null)
        if ((state == TrainingJobState.FAILED) != (failure != null)) return null
        return TrainingJobStatus(id, state, failure)
    }

    private const val JOB_ID = "job_id"
    private const val STATE = "state"
    private const val FAILURE = "failure"

    private fun stateOf(text: String?): TrainingJobState? =
        TrainingJobState.entries.firstOrNull { it.name.lowercase() == text }

    private fun failureOf(text: String): TrainingJobFailure? =
        TrainingJobFailure.entries.firstOrNull { it.name.lowercase() == text }

    /** The known members of the one object in [body] (a null value is left out), or null when the body is not valid. */
    private fun fields(body: ByteArray): Map<String, String>? {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return Reader(text).topObject()
    }

    private class Reader(private val text: String) {
        private var at: Int = 0

        fun topObject(): Map<String, String>? {
            space()
            if (!take('{')) return null
            val out = HashMap<String, String>()
            val seen = HashSet<String>()
            space()
            if (!take('}')) {
                while (true) {
                    space()
                    val key = string() ?: return null
                    if (!seen.add(key)) return null
                    space()
                    if (!take(':')) return null
                    space()
                    if (key == JOB_ID || key == STATE || key == FAILURE) {
                        if (literal("null")) {
                            if (key != FAILURE) return null
                        } else {
                            out[key] = string() ?: return null
                        }
                    } else if (!skipValue(0)) {
                        return null
                    }
                    space()
                    if (take(',')) continue
                    if (take('}')) break
                    return null
                }
            }
            space()
            return if (at == text.length) out else null
        }

        private fun skipValue(depth: Int): Boolean {
            if (depth >= MAX_DEPTH) return false
            return when (peek()) {
                '{' -> skipList('{', '}', depth + 1, keyed = true)
                '[' -> skipList('[', ']', depth + 1, keyed = false)
                '"' -> string() != null
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                else -> number()
            }
        }

        private fun skipList(open: Char, close: Char, depth: Int, keyed: Boolean): Boolean {
            if (!take(open)) return false
            space()
            if (take(close)) return true
            val seen = HashSet<String>()
            while (true) {
                space()
                if (keyed) {
                    val key = string() ?: return false
                    if (!seen.add(key)) return false
                    space()
                    if (!take(':')) return false
                    space()
                }
                if (!skipValue(depth)) return false
                space()
                if (take(',')) continue
                return take(close)
            }
        }

        /** A JSON string with the standard escapes; a raw control character or a lone surrogate escape is refused. */
        private fun string(): String? {
            if (!take('"')) return null
            val out = StringBuilder()
            while (true) {
                val c = peek()
                when {
                    c == DONE -> return null
                    c == '"' -> {
                        at++
                        return out.toString()
                    }
                    c == '\\' -> {
                        at++
                        val e = peek()
                        at++
                        when (e) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                val high = hex4() ?: return null
                                if (high in 0xD800..0xDBFF) {
                                    if (!take('\\') || !take('u')) return null
                                    val low = hex4() ?: return null
                                    if (low !in 0xDC00..0xDFFF) return null
                                    out.append(high.toChar()).append(low.toChar())
                                } else if (high in 0xDC00..0xDFFF) {
                                    return null
                                } else {
                                    out.append(high.toChar())
                                }
                            }
                            else -> return null
                        }
                    }
                    c.code < 0x20 -> return null
                    else -> {
                        out.append(c)
                        at++
                    }
                }
            }
        }

        private fun hex4(): Int? {
            if (at + 4 > text.length) return null
            var value = 0
            for (i in 0 until 4) {
                val digit = when (val c = text[at + i]) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'f' -> c - 'a' + 10
                    in 'A'..'F' -> c - 'A' + 10
                    else -> return null
                }
                value = (value shl 4) or digit
            }
            at += 4
            return value
        }

        /** A JSON number, checked by the grammar and not read for its value. */
        private fun number(): Boolean {
            if (peek() == '-') at++
            when (peek()) {
                '0' -> at++
                in '1'..'9' -> while (peek() in '0'..'9') at++
                else -> return false
            }
            if (peek() == '.') {
                at++
                if (peek() !in '0'..'9') return false
                while (peek() in '0'..'9') at++
            }
            if (peek() == 'e' || peek() == 'E') {
                at++
                if (peek() == '+' || peek() == '-') at++
                if (peek() !in '0'..'9') return false
                while (peek() in '0'..'9') at++
            }
            return true
        }

        private fun literal(word: String): Boolean {
            if (!text.startsWith(word, at)) return false
            at += word.length
            return true
        }

        private fun take(c: Char): Boolean {
            if (peek() != c) return false
            at++
            return true
        }

        private fun space() {
            while (peek() == ' ' || peek() == '\t' || peek() == '\n' || peek() == '\r') at++
        }

        private fun peek(): Char = if (at < text.length) text[at] else DONE

        private companion object {
            const val DONE: Char = '\u0000'
        }
    }
}
