package dev.breaker.shared.infopages

/**
 * The parts of the About page, from top to bottom. A part with a [sectionId] draws that section of the About source;
 * the two without one are drawn from the words of [AboutLayout].
 */
enum class AboutPart(val sectionId: String?) {
    INTRO("what"),
    PRIVACY("privacy"),
    SETUP(null),
    CREDITS("credits"),
    BUTTONS(null),
    CONVOY("convoy"),
}

/** A [word] of the page that leads to [url]. */
data class AboutLink(val word: String, val url: String)

/** The buttons of the About page, in order. A null [url] means that the button opens the license panel in place. */
enum class AboutButton(val id: String, val label: String, val url: String?) {
    SOURCE_CODE("source-code", "Source code on GitHub", AboutLayout.REPO_URL),
    REPORT_PROBLEM("report-problem", "Report a problem", AboutLayout.ISSUES_URL),
    SHARE_AND_STAR("share-and-star", "Share and star on GitHub", AboutLayout.REPO_URL),
    LICENSES("licenses", "Open source licenses", null),
}

/** The rows of the "Your setup" box, in order, each with the [platforms] that have it. The screens fill the values in. */
enum class SetupRow(val id: String, val platforms: Set<InfoPlatform>) {
    APP_VERSION("app-version", setOf(InfoPlatform.APP)),
    SERVER_VERSION("server-version", setOf(InfoPlatform.APP, InfoPlatform.WEB)),
    SERVER_ADDRESS("server-address", setOf(InfoPlatform.APP, InfoPlatform.WEB)),
    CHECK_FOR_UPDATES("check-for-updates", setOf(InfoPlatform.APP, InfoPlatform.WEB)),
    INSTALL_UPDATE("install-update", setOf(InfoPlatform.APP)),
}

/** One license text: the readable [title] of its row and its [file], as a path below the folder of the notices. */
data class AboutLicense(val title: String, val file: String)

/**
 * The About page both sides draw: its order, its fixed words, its buttons and its licenses. The sentences are in the
 * About source, not here.
 *
 * The website reads the same values from about-layout.js; one golden file holds the two to each other. Nothing here
 * throws: a section or a link word that is missing draws less, never an error.
 */
object AboutLayout {
    const val REPO_URL: String = "https://github.com/MrTrenchTrucker/breaker"
    const val ISSUES_URL: String = "https://github.com/MrTrenchTrucker/breaker/issues"

    const val SETUP_TITLE: String = "Your setup"
    const val APP_VERSION_LABEL: String = "App version"
    const val SERVER_VERSION_LABEL: String = "Server version"
    const val SERVER_ADDRESS_LABEL: String = "Server address"
    const val CONNECTED: String = "Connected"
    const val NOT_CONNECTED: String = "Not connected"
    const val CHECKING_CONNECTION: String = "Checking the connection..."
    const val CHECK_FOR_UPDATES: String = "Check for updates"
    const val INSTALL_UPDATE: String = "Install update"
    const val LICENSE_UNREADABLE: String = "This license could not be read."

    /** The word of the first paragraph that is a link. */
    val INTRO_LINK: AboutLink = AboutLink("MrTrenchTrucker", REPO_URL)

    val PARTS: List<AboutPart> = AboutPart.entries

    val BUTTONS: List<AboutButton> = AboutButton.entries

    /**
     * Breaker's own license first, the notice of the Parakeet model second, then the rest by title. The notices of ONNX
     * Runtime are the last: their text is very long, and nothing a reader looks for stands below it.
     */
    val LICENSES: List<AboutLicense> = listOf(
        AboutLicense("Breaker: Apache License 2.0", "LICENSE"),
        AboutLicense("Parakeet TDT 0.6B v3 by NVIDIA: CC BY 4.0", "licenses/parakeet-tdt-0.6b-v3.NOTICE.txt"),
        AboutLicense("Notices for the parts Breaker uses", "NOTICE"),
        AboutLicense("Apache Commons Codec", "licenses/commons-codec.NOTICE.txt"),
        AboutLicense("Apache Commons Compress", "licenses/commons-compress.NOTICE.txt"),
        AboutLicense("Apache Commons IO", "licenses/commons-io.NOTICE.txt"),
        AboutLicense("Apache Commons Lang", "licenses/commons-lang.NOTICE.txt"),
        AboutLicense("Bouncy Castle", "licenses/bouncycastle.LICENSE.md"),
        AboutLicense("JSON for Modern C++: MIT License", "tools/sherpa-asr/licenses/nlohmann-json.LICENSE.txt"),
        AboutLicense("kaldi-decoder: Apache License 2.0", "tools/sherpa-asr/licenses/kaldi-decoder.LICENSE.txt"),
        AboutLicense("kaldi-native-fbank: Apache License 2.0", "tools/sherpa-asr/licenses/kaldi-native-fbank.LICENSE.txt"),
        AboutLicense("kaldifst: Apache License 2.0", "tools/sherpa-asr/licenses/kaldifst.LICENSE.txt"),
        AboutLicense("KISS FFT: BSD 3-Clause License", "tools/sherpa-asr/licenses/kissfft.LICENSE.txt"),
        AboutLicense("noble-ciphers (website): MIT License", "shared/modules/web-libs/noble-ciphers/LICENSE"),
        AboutLicense("noble-curves (website): MIT License", "shared/modules/web-libs/noble-curves/LICENSE"),
        AboutLicense("noble-hashes (website): MIT License", "shared/modules/web-libs/noble-hashes/LICENSE"),
        AboutLicense("ONNX Runtime: MIT License", "tools/sherpa-asr/licenses/onnxruntime.LICENSE.txt"),
        AboutLicense("OpenFst: Apache License 2.0", "tools/sherpa-asr/licenses/openfst.LICENSE.txt"),
        AboutLicense("sherpa-onnx: Apache License 2.0", "tools/sherpa-asr/licenses/sherpa-onnx.LICENSE.txt"),
        AboutLicense("simple-sentencepiece: Apache License 2.0", "tools/sherpa-asr/licenses/simple-sentencepiece.LICENSE.txt"),
        AboutLicense("SLF4J API", "licenses/slf4j-api.LICENSE.txt"),
        AboutLicense("SQLite JDBC driver", "licenses/sqlite-jdbc.LICENSE.txt"),
        AboutLicense("SQLite JDBC driver: Zentus license", "licenses/sqlite-jdbc.LICENSE.zentus.txt"),
        AboutLicense("ONNX Runtime: third-party notices", "tools/sherpa-asr/licenses/onnxruntime.ThirdPartyNotices.txt"),
    )

    /** The rows of the "Your setup" box that [platform] has, in order. */
    fun setupRows(platform: InfoPlatform): List<SetupRow> = SetupRow.entries.filter { platform in it.platforms }

    /** The section of [sections] that [part] draws, or null when the part draws none or the section is missing. */
    fun section(part: AboutPart, sections: List<InfoSection>): InfoSection? =
        part.sectionId?.let { id -> sections.firstOrNull { it.id == id } }

    /** Where the link word of [INTRO_LINK] begins in [text], or -1 when it is not there. */
    fun linkStart(text: String): Int = text.indexOf(INTRO_LINK.word)
}
