package dev.breaker.shared.infopages

/** The two pages of the module, each with its source file. */
enum class InfoPage(val fileName: String) {
    HOW_IT_WORKS("how-it-works.txt"),
    ABOUT("about.txt"),
}

/** The two sides that show the pages. */
enum class InfoPlatform { APP, WEB }

/**
 * One section of a page. [title] is null when the section is drawn without a heading; [picture] is the base name of
 * its picture and [alt] the sentence that says what the picture shows, both null when the section has none.
 */
data class InfoSection(
    val id: String,
    val title: String?,
    val paragraphs: List<String>,
    val picture: String?,
    val alt: String?,
)

/** Why a source is refused: the closed list of reasons. */
enum class InfoPagesError { MISSING_SOURCE, BAD_HEADER, BAD_ID, DUPLICATE_ID, UNKNOWN_PLATFORM, EMPTY_BODY, MISSING_PICTURE }

/** Thrown by the reader. [sectionId] is the id as the file has it, or null when no section is meant. */
class InfoPagesException(val reason: InfoPagesError, val sectionId: String?) :
    RuntimeException("info pages: $reason" + (sectionId?.let { " in the section \"$it\"" } ?: ""))

/**
 * The app's reader of the information pages. It reads the files packaged with this module, never the network.
 *
 * The format is on the module's card; the website's reader, info-pages.js, follows the same rules, and one set of
 * golden files holds both to the same output.
 */
object InfoPages {
    private const val ROOT = "/info-pages/"

    /** The sections of [page] that [platform] shows, in file order. */
    fun sections(page: InfoPage, platform: InfoPlatform): List<InfoSection> =
        parse(sourceOf(page.fileName), platform, ::pictureExists)

    /** The bytes of the PNG of the picture [baseName]. */
    fun picture(baseName: String): ByteArray =
        bytesOf(picturePath(baseName)) ?: throw InfoPagesException(InfoPagesError.MISSING_PICTURE, null)

    /**
     * The bytes of the GIF of the picture [baseName], or null when it has none: a GIF is optional, and the screen then
     * shows the PNG. Whether the bytes can be played is the screen's question.
     */
    fun animation(baseName: String): ByteArray? = bytesOf("${ROOT}pictures/$baseName.gif")

    /** The sections of [text] that [platform] shows. Every section is checked, also one the platform does not show. */
    fun parse(text: String, platform: InfoPlatform, pictureExists: (String) -> Boolean): List<InfoSection> =
        InfoPagesParser(pictureExists).parse(text, platform)

    /** The text of the source file [fileName], or MISSING_SOURCE when the module does not hold it. */
    internal fun sourceOf(fileName: String): String =
        bytesOf(ROOT + fileName)?.toString(Charsets.UTF_8) ?: throw InfoPagesException(InfoPagesError.MISSING_SOURCE, null)

    private fun pictureExists(baseName: String): Boolean =
        InfoPages::class.java.getResource(picturePath(baseName)) != null

    private fun picturePath(baseName: String): String = "${ROOT}pictures/$baseName.png"

    // Kotlin's own readBytes: the platform's readAllBytes is missing on the older Android versions the app runs on.
    private fun bytesOf(path: String): ByteArray? =
        InfoPages::class.java.getResourceAsStream(path)?.use { it.readBytes() }
}
