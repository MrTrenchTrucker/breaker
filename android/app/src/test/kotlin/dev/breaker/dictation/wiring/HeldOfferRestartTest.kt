package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.core.model.UpdateCheckResult
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.updater.ApkInstaller
import dev.breaker.dictation.updater.ApkVersionCodeReader
import dev.breaker.dictation.updater.InstallResult
import dev.breaker.dictation.updater.TimerScheduler
import dev.breaker.dictation.updater.UpdateTimes
import dev.breaker.dictation.updater.Updater
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A kept offer across a restart, through the real app wiring and the real file: one updater makes the daily
 * check, and a second updater over the same folder, with its own memory, gives the offer back and installs it.
 */
class HeldOfferRestartTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val version = "1.4.2"
    private val apkUrl = "https://example.test/files/app.apk"
    private val apkBytes = byteArrayOf(10, 20, 30, 40, 50)
    private val sha256: String = MessageDigest.getInstance("SHA-256").digest(apkBytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val publicKey: ByteArray = pair.public.encoded.let { it.copyOfRange(it.size - 32, it.size) }
    private val signature: String = Signature.getInstance("Ed25519").let { signer ->
        signer.initSign(pair.private)
        signer.update(("breaker-update-v1\n" + version + "\n" + sha256 + "\n").toByteArray(Charsets.UTF_8))
        Base64.getEncoder().encodeToString(signer.sign())
    }
    private val offered: ReleaseInfo = ReleaseInfo(version, apkUrl, sha256, signature, "notes")
    private val reports: MutableList<InstallResult> = ArrayList()
    private var manifestCalls: Int = 0

    private inner class Server : HttpTransport {
        override fun send(request: CallRequest): BytesReply {
            manifestCalls += 1
            val manifest = "{\"version\":\"$version\",\"version_code\":2,\"apk_url\":\"$apkUrl\"," +
                "\"sha256\":\"$sha256\",\"signature\":\"$signature\",\"notes\":\"notes\"}"
            return BytesReply(200, manifest.toByteArray(Charsets.UTF_8))
        }

        override fun open(request: CallRequest): StreamReply =
            StreamReply(200, null, null, apkBytes.size.toLong(), ByteArrayInputStream(apkBytes))
    }

    private object NoTimes : UpdateTimes {
        override fun lastCheckAtMs(): Long? = null

        override fun recordCheckAtMs(atMs: Long) {
        }

        override fun recordUpdateAtMs(atMs: Long) {
        }
    }

    private object NoWait : TimerScheduler {
        override fun scheduleOnce(afterMs: Long, task: Runnable) {
        }

        override fun cancel() {
        }
    }

    private fun keptFolder(): File = File(tmp.root, "updater")

    /** One process: a new updater for a person who is not an admin, over the same kept folder. */
    private fun process(installedCode: Long): Updater =
        buildAppUpdater(
            transport = Server(),
            serverUrl = { "https://example.test/" },
            apkFolder = { File(tmp.root, "apk").also { it.mkdirs() } },
            pinnedKeys = listOf(publicKey),
            isAdmin = { false },
            installedVersionCode = { installedCode },
            installedVersionName = { "1.0.0" },
            installer = ApkInstaller { InstallResult.Started },
            times = NoTimes,
            nowMs = { 1000L },
            scheduler = NoWait,
            onInstallResult = { reports.add(it) },
            onUpdateAvailable = { },
            apkVersionCode = ApkVersionCodeReader { 2L },
            heldOffers = HeldOfferFile(keptFolder()),
        )

    @Test
    fun `an offer of the daily check is held and installs after a restart`() {
        assertTrue("restart: the check offers the update", process(1L).checker.check(false) is UpdateCheckResult.Available)
        val again: Updater = process(1L)
        val held: ReleaseInfo? = again.heldOffer()
        assertEquals("restart: the new process gives the offer back", offered, held)
        again.checker.install(held!!)
        assertEquals("restart: the kept offer installs", listOf<InstallResult>(InstallResult.Started), reports)
        assertEquals("restart: the new process asked the server for no manifest", 1, manifestCalls)
    }

    @Test
    fun `nothing is held after the held version is installed`() {
        process(1L).checker.check(false)
        assertNull("installed: the offer is not newer than the installed build", process(2L).heldOffer())
        assertFalse("installed: the kept file is gone", File(keptFolder(), "update-held-offer").exists())
    }

    @Test
    fun `nothing is held before any check`() {
        assertNull("fresh install: nothing is held", process(1L).heldOffer())
    }
}
