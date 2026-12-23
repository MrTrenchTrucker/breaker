package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The install of a kept offer by an updater that made no check, as after a restart. Fakes stand only at the
 * edges: the transport, the store, the installer, the clock and the timer.
 */
class HeldOfferInstallTest {

    private val dir: File = Files.createTempDirectory("heldofferinstall").toFile()
    private val version = "1.4.2"
    private val apkBytes = byteArrayOf(10, 20, 30, 40, 50)
    private val sha256: String = hexOf(MessageDigest.getInstance("SHA-256").digest(apkBytes))
    private val signingKey = Ed25519PrivateKeyParameters(SecureRandom())
    private val signature: String = signedBy(signingKey)
    private val manifest = manifestText(
        version = "\"$version\"",
        versionCode = "2",
        apkUrl = "\"https://example.test/files/app.apk\"",
        sha256 = "\"$sha256\"",
        signature = "\"$signature\"",
    )
    private val launched = ArrayList<File>()
    private val reports = ArrayList<InstallResult>()

    private fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun signedBy(key: Ed25519PrivateKeyParameters): String {
        val message = ("breaker-update-v1\n" + version + "\n" + sha256 + "\n").toByteArray(Charsets.UTF_8)
        val signer = Ed25519Signer()
        signer.init(true, key)
        signer.update(message, 0, message.size)
        return Base64.getEncoder().encodeToString(signer.generateSignature())
    }

    /** Answers the manifest on send and the release file on open. */
    private inner class ReleaseServer : HttpTransport {
        override fun send(request: CallRequest): BytesReply = BytesReply(200, bytesOf(manifest))

        override fun open(request: CallRequest): StreamReply =
            StreamReply(200, null, null, apkBytes.size.toLong(), ByteArrayInputStream(apkBytes))
    }

    private fun updater(store: HeldOfferStore, apkCode: Long, server: String = "https://example.test"): Updater =
        buildUpdater(
            UpdaterConfig(
                transport = ReleaseServer(),
                serverUrl = { server },
                apkFolder = { dir },
                pinnedKeys = listOf(signingKey.generatePublicKey().encoded),
                isAdmin = { false },
                installedVersionCode = { 1L },
                installedVersionName = { "1.0.0" },
                installer = ApkInstaller { file ->
                    launched.add(file)
                    InstallResult.Started
                },
                times = NeverCheckedTimes(),
                nowMs = { 1000L },
                scheduler = FakeTimerScheduler(),
                onInstallResult = { reports.add(it) },
                onUpdateAvailable = { },
                apkVersionCode = ApkVersionCodeReader { apkCode },
                heldOffers = store,
            ),
        )

    /** The store one updater leaves behind after a check that offered the release. */
    private fun storeAfterCheck(): FakeHeldOffers {
        val store = FakeHeldOffers()
        updater(store, apkCode = 2L).checker.check(false)
        return store
    }

    private fun assertRefused(what: String, reason: String) {
        assertEquals("android_updater: $what", listOf<InstallResult>(InstallResult.Refused(reason)), reports)
        assertTrue("android_updater: nothing is launched, $what", launched.isEmpty())
    }

    @Test
    fun `a kept offer installs in a new updater when the APK code matches`() {
        val updater = updater(storeAfterCheck(), apkCode = 2L)
        updater.checker.install(updater.heldOffer()!!)
        assertEquals("android_updater: the install is started", listOf<InstallResult>(InstallResult.Started), reports)
        assertEquals("android_updater: one file is launched", 1, launched.size)
    }

    @Test
    fun `a kept offer is refused in a new updater when the APK code differs`() {
        val updater = updater(storeAfterCheck(), apkCode = 3L)
        updater.checker.install(updater.heldOffer()!!)
        assertRefused("another APK code", ApkVersionCodeReasons.MISMATCH)
    }

    @Test
    fun `a kept offer with a signature of another key is refused`() {
        val store = storeAfterCheck()
        val forged = signedBy(Ed25519PrivateKeyParameters(SecureRandom()))
        store.kept = HeldOffer(store.kept!!.release.copy(signature = forged), 2L)
        val updater = updater(store, apkCode = 2L)
        updater.checker.install(updater.heldOffer()!!)
        assertRefused("another signing key", SignatureCheckReasons.SIGNATURE_NOT_ACCEPTED)
    }

    @Test
    fun `a kept offer whose digest does not match the file is refused`() {
        val store = storeAfterCheck()
        store.kept = HeldOffer(store.kept!!.release.copy(sha256 = "0".repeat(64)), 2L)
        val updater = updater(store, apkCode = 2L)
        updater.checker.install(updater.heldOffer()!!)
        assertRefused("another digest", ApkDownloadReasons.BAD_DIGEST)
    }

    @Test
    fun `a kept offer is refused at the install when the configured server is another one`() {
        val store = storeAfterCheck()
        val release: ReleaseInfo = store.kept!!.release
        updater(store, apkCode = 2L, server = "https://host.test").checker.install(release)
        assertRefused("another server", ApkDownloadReasons.NOT_SAME_ORIGIN)
    }
}
