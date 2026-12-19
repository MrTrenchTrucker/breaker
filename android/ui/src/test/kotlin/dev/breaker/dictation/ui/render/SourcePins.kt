package dev.breaker.dictation.ui.render

import java.io.File

/**
 * The source of a ui file with its comments removed. String literals are kept, so a pin can match text the code
 * builds. A pin reads the code only: a call or a kit inside a comment is not in the code.
 */
internal fun pinCodeOnly(relativePath: String): String {
    val src = File(relativePath).readText()
    val out = StringBuilder()
    var i = 0
    while (i < src.length) {
        when {
            src[i] == '"' -> {
                val start = i
                i++
                while (i < src.length && src[i] != '"') {
                    if (src[i] == '\\') i++
                    i++
                }
                i = minOf(i + 1, src.length)
                out.append(src, start, i)
            }
            src.startsWith("//", i) -> while (i < src.length && src[i] != '\n') i++
            src.startsWith("/*", i) -> i = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }
            else -> {
                out.append(src[i])
                i++
            }
        }
    }
    return out.toString()
}

/** The body, braces included, of the first declaration in [code] that contains [marker]; empty when there is none. */
internal fun pinBodyOf(code: String, marker: String): String {
    val start = code.indexOf(marker)
    if (start < 0) return ""
    val open = code.indexOf('{', start)
    if (open < 0) return ""
    var depth = 0
    for (index in open until code.length) {
        if (code[index] == '{') depth++
        if (code[index] == '}') {
            depth--
            if (depth == 0) return code.substring(open, index + 1)
        }
    }
    return ""
}

/** The call that starts at the first bracket after [marker], brackets included; empty when there is none. */
internal fun pinCallOf(code: String, marker: String): String {
    val start = code.indexOf(marker)
    if (start < 0) return ""
    val open = code.indexOf('(', start)
    if (open < 0) return ""
    var depth = 0
    for (index in open until code.length) {
        if (code[index] == '(') depth++
        if (code[index] == ')') {
            depth--
            if (depth == 0) return code.substring(start, index + 1)
        }
    }
    return ""
}

/** The text with every run of white space made one space, so a pin does not depend on line breaks. */
internal fun pinFlat(text: String): String = text.replace(Regex("\\s+"), " ")
