package dev.breaker.dictation.gates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source pins for the update notice that goes down with its offer: the app updater hands the updater the
 * cancel of the notice, and that cancel takes down the update notice only, touches no told version and
 * survives a platform refusal. The app start reads the kept offer before the updater start, so an installed
 * update takes its notice down. Each pin holds on the real file and is broken by its edited samples.
 */
internal class OfferDroppedNoticeGateTest {

    private class Pin(val file: String, val shape: String, val from: String, val to: String)

    private val updaterFile: String = "wiring/AppUpdater.kt"
    private val startShape: String =
        "try{valappUpdater:Updater=updater(app)appUpdater.heldOffer()appUpdater.start()onOpenCheck(appUpdater,"
    private val notifications: String = "service/UpdaterNotifications.kt"
    private val cancelShape: String =
        "funcancel(){try{context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)}catch(_:RuntimeException){}}"

    private val pins: List<Pin> = listOf(
        Pin(
            updaterFile,
            "onOfferDropped={UpdaterNotifications(app).cancel()},",
            "onOfferDropped = { UpdaterNotifications(app).cancel() },",
            "",
        ),
        Pin("wiring/UpdaterWiring.kt", "onOfferDropped=onOfferDropped,", "            onOfferDropped = onOfferDropped,\n", ""),
        Pin(notifications, cancelShape, ".cancel(NOTIFICATION_ID)", ".cancelAll()"),
        Pin(notifications, cancelShape, ".cancel(NOTIFICATION_ID)", ".cancel(1)"),
        Pin(notifications, cancelShape, "catch (_: RuntimeException)", "catch (_: IllegalStateException)"),
        Pin(updaterFile, startShape, "            appUpdater.heldOffer()\n", ""),
        Pin(
            updaterFile,
            startShape,
            "appUpdater.heldOffer()\n            appUpdater.start()",
            "appUpdater.start()\n            appUpdater.heldOffer()",
        ),
    )

    private fun source(file: String): String = AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/$file")

    private fun flat(text: String): String = AppSourceFiles.strip(text).code.replace(Regex("""\s+"""), "")

    @Test
    fun `the notice is taken down through each file`() {
        for (pin in pins) {
            assertTrue("app: ${pin.file} does not hold ${pin.shape}", flat(source(pin.file)).contains(pin.shape))
        }
    }

    @Test
    fun `the notice file cancels one notice and never all of them`() {
        val code: String = flat(source(notifications))
        assertEquals("app: one cancel call", 1, Regex("""\.cancel\(""").findAll(code).count())
        assertFalse("app: every notice of the app is taken down", code.contains("cancelAll"))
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
