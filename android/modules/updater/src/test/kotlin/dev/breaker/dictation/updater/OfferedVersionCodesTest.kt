package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.http.BytesReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfferedVersionCodesTest {

    private val version = "0.0.0.1"
    private val apkUrl = "https://example.test/app.apk"
    private val sha = "aaaa"

    @Test
    fun `nothing is held before the first offer`() {
        assertEquals("android_updater: nothing held", null, OfferedVersionCodes().codeFor(version, sha, apkUrl))
    }

    @Test
    fun `a recorded offer answers its code for the same version, digest and address`() {
        val codes = OfferedVersionCodes()
        codes.record(version, sha, apkUrl, 2L)
        assertEquals("android_updater: the code of the offer", 2L, codes.codeFor(version, sha, apkUrl))
    }

    @Test
    fun `a recorded offer answers nothing for another version, digest or address`() {
        val codes = OfferedVersionCodes()
        codes.record(version, sha, apkUrl, 2L)
        assertEquals("android_updater: other version", null, codes.codeFor("0.0.0.2", sha, apkUrl))
        assertEquals("android_updater: other digest", null, codes.codeFor(version, "bbbb", apkUrl))
        assertEquals("android_updater: other address", null, codes.codeFor(version, sha, "https://host.test/x.apk"))
    }

    @Test
    fun `a second offer replaces the first`() {
        val codes = OfferedVersionCodes()
        codes.record(version, sha, apkUrl, 2L)
        codes.record("0.0.0.2", "bbbb", "https://host.test/x.apk", 3L)
        assertEquals("android_updater: the first offer is gone", null, codes.codeFor(version, sha, apkUrl))
        assertEquals("android_updater: the second offer", 3L, codes.codeFor("0.0.0.2", "bbbb", "https://host.test/x.apk"))
    }

    @Test
    fun `an available check records the code of its manifest under the release it offers`() {
        val codes = OfferedVersionCodes()
        val check = UpdateCheck(
            ManifestFetch(FakeTransport { BytesReply(200, bytesOf(manifestText(versionCode = "7"))) }) { "https://host.test" },
            { 1L },
            { "0.0.0.0" },
            onOffer = { release, code -> codes.record(release.version, release.sha256, release.apkUrl, code) },
        )
        assertTrue("android_updater: available", check.check() is UpdateCheckResult.Available)
        assertEquals("android_updater: the offered code", 7L, codes.codeFor(version, sha, apkUrl))
    }

    @Test
    fun `an up to date check records no code`() {
        val codes = OfferedVersionCodes()
        val check = UpdateCheck(
            ManifestFetch(FakeTransport { BytesReply(200, bytesOf(manifestText(versionCode = "1"))) }) { "https://host.test" },
            { 1L },
            { "0.0.0.0" },
            onOffer = { release, code -> codes.record(release.version, release.sha256, release.apkUrl, code) },
        )
        assertTrue("android_updater: up to date", check.check() is UpdateCheckResult.UpToDate)
        assertEquals("android_updater: nothing recorded", null, codes.codeFor(version, sha, apkUrl))
    }

    @Test
    fun `a throwing recorder does not change the available answer`() {
        val check = UpdateCheck(
            ManifestFetch(FakeTransport { BytesReply(200, bytesOf(manifestText(versionCode = "7"))) }) { "https://host.test" },
            { 1L },
            { "0.0.0.0" },
            onOffer = { _, _ -> throw IllegalStateException("LEAK-MARKER") },
        )
        assertTrue("android_updater: the available answer is kept", check.check() is UpdateCheckResult.Available)
    }
}
