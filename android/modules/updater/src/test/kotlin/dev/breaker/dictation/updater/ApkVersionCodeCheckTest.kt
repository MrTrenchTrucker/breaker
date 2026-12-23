package dev.breaker.dictation.updater

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkVersionCodeCheckTest {

    private val tmpDir: File = Files.createTempDirectory("apkversioncode").toFile()

    private val version = "1.4.2"
    private val apkUrl = "https://breaker.test/files/app-1.4.2.apk"
    private val sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val signature = "c2lnbmF0dXJlLXRleHQ="

    /** Records each call to the held-code lookup and to the APK reader; both answer as scripted. */
    private class Steps(
        val offered: () -> Long?,
        val own: () -> Long?,
    ) {
        val offerLookups = ArrayList<Triple<String, String, String>>()
        val ownReads = ArrayList<File>()

        fun check() = ApkVersionCodeCheck(
            offeredCode = { v, digest, url ->
                offerLookups.add(Triple(v, digest, url))
                offered()
            },
            readOwnCode = { file ->
                ownReads.add(file)
                own()
            },
        )
    }

    private fun apkFile(name: String): File {
        val file = File(tmpDir, name)
        file.writeBytes(byteArrayOf(1, 2, 3))
        return file
    }

    private fun run(steps: Steps, file: File): UpdateVerificationResult =
        steps.check().check(UpdateVerificationResult.Ready(file), version, apkUrl, sha256)

    @Test
    fun `an apk whose own code equals the offered code is ready and keeps the file`() {
        val file = apkFile("equal.apk")
        val result = run(Steps({ 2L }, { 2L }), file)
        assertEquals("android_updater: ready", UpdateVerificationResult.Ready(file), result)
        assertTrue("android_updater: the verified file is kept", file.exists())
    }

    @Test
    fun `an apk whose own code differs from the offered code is refused and the file is deleted`() {
        val file = apkFile("differs.apk")
        val result = run(Steps({ 2L }, { 999L }), file)
        assertEquals(
            "android_updater: the code mismatch reason",
            UpdateVerificationResult.Refused(ApkVersionCodeReasons.MISMATCH),
            result,
        )
        assertFalse("android_updater: the file is gone", file.exists())
    }

    @Test
    fun `an apk whose own code cannot be read is refused and the file is deleted`() {
        val file = apkFile("unreadable.apk")
        val result = run(Steps({ 2L }, { null }), file)
        assertEquals(
            "android_updater: fail closed on an unreadable code",
            UpdateVerificationResult.Refused(ApkVersionCodeReasons.MISMATCH),
            result,
        )
        assertFalse("android_updater: the file is gone", file.exists())
    }

    @Test
    fun `an exception from the code reader is refused the same way and the file is deleted`() {
        val file = apkFile("thrown.apk")
        val result = run(Steps({ 2L }, { throw IllegalStateException("LEAK-MARKER") }), file)
        assertEquals(
            "android_updater: the code mismatch reason from a throw",
            UpdateVerificationResult.Refused(ApkVersionCodeReasons.MISMATCH),
            result,
        )
        assertFalse("android_updater: the file is gone", file.exists())
    }

    @Test
    fun `no code held for the offer refuses the install and the apk is never read`() {
        val file = apkFile("noheld.apk")
        val steps = Steps({ null }, { 2L })
        val result = run(steps, file)
        assertEquals(
            "android_updater: no held code is a refusal",
            UpdateVerificationResult.Refused(ApkVersionCodeReasons.MISMATCH),
            result,
        )
        assertEquals("android_updater: the apk is not read", 0, steps.ownReads.size)
        assertFalse("android_updater: the file is gone", file.exists())
    }

    @Test
    fun `an exception from the held code lookup is refused and the apk is never read`() {
        val file = apkFile("lookupthrown.apk")
        val steps = Steps({ throw IllegalStateException("LEAK-MARKER") }, { 2L })
        val result = run(steps, file)
        assertEquals(
            "android_updater: a throwing lookup is a refusal",
            UpdateVerificationResult.Refused(ApkVersionCodeReasons.MISMATCH),
            result,
        )
        assertEquals("android_updater: the apk is not read", 0, steps.ownReads.size)
        assertFalse("android_updater: the file is gone", file.exists())
    }

    @Test
    fun `the held code is looked up with the version, digest and address of the offer exactly`() {
        val steps = Steps({ 2L }, { 2L })
        run(steps, apkFile("lookedup.apk"))
        assertEquals(
            "android_updater: the values it got",
            listOf(Triple(version, sha256, apkUrl)),
            steps.offerLookups,
        )
    }

    @Test
    fun `the apk is read only for a file that passed the download, the digest and the signature`() {
        val file = apkFile("unsigned.apk")
        val steps = Steps({ 2L }, { 2L })
        val verified = UpdateVerification(
            download = { _, _ -> ApkDownloadResult.Downloaded(file) },
            checkSignature = { _, _, _ -> SignatureResult.Refused(SignatureCheckReasons.SIGNATURE_NOT_ACCEPTED) },
        ).verify(version, apkUrl, sha256, signature)
        val answer = when (verified) {
            is UpdateVerificationResult.Ready -> steps.check().check(verified, version, apkUrl, sha256)
            is UpdateVerificationResult.Refused -> verified
        }
        assertEquals(
            "android_updater: the signature reason stays",
            UpdateVerificationResult.Refused(SignatureCheckReasons.SIGNATURE_NOT_ACCEPTED),
            answer,
        )
        assertEquals("android_updater: the code is never read before the signature passes", 0, steps.ownReads.size)
    }

    @Test
    fun `the refusal sentence is exactly its text and holds no digit, address or path`() {
        assertEquals(
            "android_updater: the sentence",
            "the downloaded update is not the build the server offered",
            ApkVersionCodeReasons.MISMATCH,
        )
        assertFalse("android_updater: no digit", ApkVersionCodeReasons.MISMATCH.any { it in '0'..'9' })
        assertFalse("android_updater: no address", ApkVersionCodeReasons.MISMATCH.contains("://"))
        assertFalse("android_updater: no path", ApkVersionCodeReasons.MISMATCH.contains("/"))
    }
}
