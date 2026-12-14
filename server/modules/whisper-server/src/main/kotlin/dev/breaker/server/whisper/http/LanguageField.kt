package dev.breaker.server.whisper.http

/** What the `language` part of an upload asks for. */
internal sealed class LanguageChoice {
    /** No part, a blank one, or `auto`: the transcription service detects the language. */
    object Detect : LanguageChoice()

    /** A usable tag: [code] is its primary subtag, 2 or 3 lower-case ASCII letters. */
    class Code(val code: String) : LanguageChoice()
}

// A primary language subtag of 2 or 3 ASCII letters, optionally followed by any number
// of subtags of 1 to 8 ASCII letters or digits (a region or script, as in en-US or
// zh-Hans-CN). Only the primary subtag is kept, in lower case.
private val USABLE_TAG = Regex("^([A-Za-z]{2,3})(-[A-Za-z0-9]{1,8})*$")

/** Reads the raw `language` part: trimmed, `auto` in any case means detect. Anything that does not match a usable tag also means detect. */
internal fun parseLanguage(raw: String?): LanguageChoice {
    val text = raw?.trim() ?: return LanguageChoice.Detect
    if (text.isEmpty() || text.equals("auto", ignoreCase = true)) return LanguageChoice.Detect
    val match = USABLE_TAG.matchEntire(text) ?: return LanguageChoice.Detect
    return LanguageChoice.Code(match.groupValues[1].lowercase(java.util.Locale.ROOT))
}
