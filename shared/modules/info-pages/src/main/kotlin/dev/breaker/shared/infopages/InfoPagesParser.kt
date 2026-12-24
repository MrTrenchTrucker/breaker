package dev.breaker.shared.infopages

/**
 * The rules of the source format, as the card of the module states them. One parser reads one text: it keeps the ids it
 * has seen, so a second section with the same id is refused.
 */
internal class InfoPagesParser(private val pictureExists: (String) -> Boolean) {

    private class Block(val id: String, val lines: MutableList<String> = mutableListOf())

    private class Headers(val title: String, val platforms: String, val picture: String, val alt: String)

    private val seen = mutableSetOf<String>()

    fun parse(text: String, platform: InfoPlatform): List<InfoSection> =
        blocksOf(text).map { sectionOf(it) }.filter { platform in it.second }.map { it.first }

    /** The text cut at its section lines. An optional first line that starts with #! is skipped. */
    private fun blocksOf(text: String): List<Block> {
        val all = text.split("\n")
        val lines = if (all.first().startsWith(COMMENT)) all.drop(1) else all
        if (lines.firstOrNull()?.startsWith(SECTION) != true) throw InfoPagesException(InfoPagesError.BAD_HEADER, null)
        val blocks = mutableListOf<Block>()
        for (line in lines) {
            if (line.startsWith(SECTION)) blocks.add(Block(line.removePrefix(SECTION))) else blocks.last().lines.add(line)
        }
        return blocks
    }

    /** One section with the platforms that show it. The checks stop at the first broken rule. */
    private fun sectionOf(block: Block): Pair<InfoSection, Set<InfoPlatform>> {
        val id = block.id
        val headers = headersOf(block)
        if (!ID.matches(id)) throw InfoPagesException(InfoPagesError.BAD_ID, id)
        if (!seen.add(id)) throw InfoPagesException(InfoPagesError.DUPLICATE_ID, id)
        val platforms = PLATFORMS[headers.platforms] ?: throw InfoPagesException(InfoPagesError.UNKNOWN_PLATFORM, id)
        val paragraphs = paragraphsOf(block.lines.drop(HEADER_LINES), id)
        val picture = headers.picture.ifEmpty { null }
        if (picture != null && !pictureExists(picture)) throw InfoPagesException(InfoPagesError.MISSING_PICTURE, id)
        val section = InfoSection(id, headers.title.ifEmpty { null }, paragraphs, picture, headers.alt.ifEmpty { null })
        return section to platforms
    }

    private fun headersOf(block: Block): Headers {
        val values = NAMES.mapIndexedNotNull { index, name -> block.lines.getOrNull(index)?.let { headerOf(it, name) } }
        if (values.size != NAMES.size || block.lines.getOrNull(NAMES.size) != "") throw badHeader(block)
        val (title, platforms, picture, alt) = values
        val broken = title.codePointCount(0, title.length) > TITLE_MAX ||
            (picture.isNotEmpty() && !PICTURE.matches(picture)) ||
            picture.isEmpty() != alt.isEmpty()
        if (broken) throw badHeader(block)
        return Headers(title, platforms, picture, alt)
    }

    private fun badHeader(block: Block) = InfoPagesException(InfoPagesError.BAD_HEADER, block.id)

    /** The value of the header line "[name]: value", empty when nothing follows the colon, or null when [line] is another. */
    private fun headerOf(line: String, name: String): String? {
        if (line == "$name:") return ""
        val value = line.removePrefix("$name: ")
        return if (value != line && VALUE.matches(value)) value else null
    }

    /** The paragraphs of a body: groups of lines with exactly one empty line between two of them. */
    private fun paragraphsOf(lines: List<String>, id: String): List<String> {
        val paragraphs = mutableListOf<String>()
        val held = mutableListOf<String>()
        for (line in lines.dropLastWhile { EMPTY.matches(it) } + "") {
            if (line.startsWith(COMMENT)) throw InfoPagesException(InfoPagesError.BAD_HEADER, id)
            if (!EMPTY.matches(line)) {
                held.add(line)
                continue
            }
            if (held.isEmpty()) throw InfoPagesException(InfoPagesError.EMPTY_BODY, id)
            paragraphs.add(held.joinToString(" "))
            held.clear()
        }
        return paragraphs
    }

    private companion object {
        const val COMMENT = "#!"
        const val SECTION = "## "
        const val TITLE_MAX = 80
        val NAMES = listOf("title", "platforms", "picture", "alt")

        /** The header lines and the empty line after them. */
        val HEADER_LINES = NAMES.size + 1
        val ID = Regex("[a-z0-9-]{1,40}")
        val PICTURE = Regex("[A-Za-z0-9-]+")
        val VALUE = Regex("[^ \\t\\r]|[^ \\t\\r][\\s\\S]*[^ \\t\\r]")
        val EMPTY = Regex("[ \\t]*")
        val PLATFORMS = mapOf(
            "app" to setOf(InfoPlatform.APP),
            "web" to setOf(InfoPlatform.WEB),
            "app web" to setOf(InfoPlatform.APP, InfoPlatform.WEB),
        )
    }
}
