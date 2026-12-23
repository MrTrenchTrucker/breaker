package dev.breaker.dictation.gates

/**
 * The shared-storage rule of the private-sink gates. Names are looked for outside comments: in the code, in
 * backticks and in the string literals. Path starts and the app's external part are looked for in the raw
 * text, so a path in a comment counts as well. A string literal that starts with a slash is reported whole.
 *
 * It does not see a path or a name that is joined from pieces with no slash at the start, or spelled with
 * escapes or character literals. It does not see a value read from a resource, a call to a helper in another
 * file, or a name that is not listed here. A name in backticks that holds a quote is not read reliably.
 */
internal object SharedStorageScan {

    private val names: List<String> = listOf(
        "getExternal", "externalCacheDir", "externalFilesDirs", "externalMediaDirs", "Environment",
        "MediaStore", "Download", "DOWNLOAD", "DIRECTORY_DOCUMENTS", "EXTERNAL_CONTENT_URI",
        "obbDir", "getObbDir", "StorageManager", "StorageVolume", "contentResolver", "getenv",
        "MODE_WORLD", "chmod", "FileProvider", "grantUriPermission", "FLAG_GRANT_READ_URI_PERMISSION",
    )

    /** Calls that open a file to other apps, by the label they are reported with; white space may vary. */
    private val openingCalls: Map<String, Regex> = mapOf(
        "setReadable(true," to Regex("setReadable\\s*\\(\\s*true\\s*,"),
        "setWritable(true," to Regex("setWritable\\s*\\(\\s*true\\s*,"),
    )

    private val pathParts: List<String> = listOf(
        "/sdcard", "/storage", "/mnt/sdcard", "/data/media", "file://", "content://", "Android/data",
    )

    /** The forbidden names in [source], then the path parts in its raw text, then its literals that hold a path. */
    fun found(source: String): List<String> {
        // Without its backticks a quoted name is plain code to the scanner.
        val stripped: Stripped = AppSourceFiles.strip(source.replace("`", ""))
        val text: String = stripped.code + "\n" + stripped.literals.joinToString("\n")
        val calls: Set<String> = openingCalls.filterValues { it.containsMatchIn(stripped.code) }.keys
        val literals: List<String> = stripped.literals.filter { literal ->
            literal.startsWith("/") || pathParts.any { literal.contains(it) }
        }
        return names.filter { text.contains(it) } + calls + pathParts.filter { source.contains(it) } + literals
    }
}
