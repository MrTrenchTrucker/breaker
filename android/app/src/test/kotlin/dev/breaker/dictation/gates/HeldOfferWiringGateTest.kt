package dev.breaker.dictation.gates

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pins for the two places that name Android types and carry the kept update: the app updater gives
 * the updater a file store in the private files folder, and the About wiring takes the kept release from
 * that updater. Each rule holds on the real file and is broken by an edited sample.
 */
internal class HeldOfferWiringGateTest {

    private class Pin(val file: String, val shape: String, val from: String, val to: String)

    private val pins: List<Pin> = listOf(
        Pin(
            "AppUpdater.kt",
            "heldOffers=HeldOfferFile(File(app.filesDir,\"\")),",
            "heldOffers = HeldOfferFile(File(app.filesDir, \"updater\")),",
            "",
        ),
        Pin(
            "AppUpdater.kt",
            "heldOffers=HeldOfferFile(File(app.filesDir,\"\")),",
            "HeldOfferFile(File(app.filesDir, \"updater\"))",
            "HeldOfferFile(File(app.cacheDir, \"updater\"))",
        ),
        Pin("UpdaterWiring.kt", "heldOffers=heldOffers,", "            heldOffers = heldOffers,\n", ""),
        Pin(
            "InfoScreensWiring.kt",
            "{AppUpdater.updater(app).heldOffer()},",
            "{ AppUpdater.updater(app).heldOffer() },",
            "{ null },",
        ),
        Pin(
            "InfoScreensWiring.kt",
            "aboutIsAdmin,aboutInstallAnswers,aboutHeldRelease)",
            "aboutIsAdmin, aboutInstallAnswers, aboutHeldRelease)",
            "aboutIsAdmin, aboutInstallAnswers)",
        ),
    )

    private fun source(file: String): String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/wiring/$file")

    private fun flat(text: String): String = AppSourceFiles.strip(text).code.replace(Regex("""\s+"""), "")

    @Test
    fun `the kept update is wired through each file`() {
        for (pin in pins) {
            assertTrue("app: ${pin.file} does not hold ${pin.shape}", flat(source(pin.file)).contains(pin.shape))
        }
    }

    @Test
    fun `each edited sample breaks its pin`() {
        for (pin in pins) {
            val real: String = source(pin.file)
            assertTrue("app: the sample text is not in ${pin.file} once", real.split(pin.from).size == 2)
            assertFalse("app: a sample of ${pin.file} held its pin", flat(real.replace(pin.from, pin.to)).contains(pin.shape))
        }
    }
}
