package dev.breaker.shared.infopages

import java.io.File

/** The golden files in tests/fixtures/info-pages, which hold this reader and the website's reader to the same output. */
internal object GoldenFiles {

    /** One refused source: the reason, the id of the section or null, what is wrong, and the text. */
    class Refused(val reason: InfoPagesError, val sectionId: String?, val name: String, val text: String)

    fun read(name: String): String = File(folder(), name).readText(Charsets.UTF_8)

    /** The blocks "=== <reason> <id or -> <name>" of refused.txt, each with the text under it. */
    fun refused(): List<Refused> = read("refused.txt").split(Regex("(?m)^=== ")).drop(1).map { block ->
        val (reason, id, name) = block.substringBefore("\n").split(" ", limit = 3)
        Refused(InfoPagesError.valueOf(reason), id.takeIf { it != "-" }, name, block.substringAfter("\n"))
    }

    /** The sections as the golden files write them. */
    fun written(sections: List<InfoSection>): String = sections.flatMap { section ->
        listOf("id ${section.id}", section.title?.let { "title $it" } ?: "no title") +
            section.paragraphs.map { "paragraph $it" } +
            listOf(section.picture?.let { "picture $it" } ?: "no picture", section.alt?.let { "alt $it" } ?: "no alt")
    }.joinToString("\n") + "\n"

    private fun folder(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val folder = File(dir, "tests/fixtures/info-pages")
            if (folder.isDirectory) return folder
            dir = dir.parentFile
        }
        error("info pages: no tests/fixtures/info-pages at or above ${System.getProperty("user.dir")}")
    }
}
