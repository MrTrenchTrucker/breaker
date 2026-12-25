package dev.breaker.dictation.stt.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** The digest of the installed copy, which the app compares with the server's to say that a newer one is there. */
class LocalModelStoreInstalledDigestTest : ModelInstallerUnpackFixture() {

    @Test
    fun `an installed model answers the digest of the archive it came from`() {
        val store = newStore()
        assertNull("nothing is installed", store.installedDigest("tiny"))
        installedOf(run(tinyBytes, store))
        assertEquals(tinyPin, store.installedDigest("tiny"))
    }

    @Test
    fun `a model without a stamp, or with a torn one, is not known`() {
        val store = newStore()
        installedOf(run(tinyBytes, store))
        val stamp = File(store.extractedDirectory("tiny"), UnpackedStamp.FILE_NAME)
        stamp.writeText(stamp.readText().dropLast(4))
        assertNull("a torn stamp", store.installedDigest("tiny"))
        assertEquals("control: the marker is still there", tinyPin, store.lastVerifiedDigest("tiny"))
    }

    @Test
    fun `an unsafe id answers null instead of throwing`() {
        for (id in listOf("../tiny", "", ".staging", "a/b")) assertNull("id '$id'", newStore().installedDigest(id))
    }
}
