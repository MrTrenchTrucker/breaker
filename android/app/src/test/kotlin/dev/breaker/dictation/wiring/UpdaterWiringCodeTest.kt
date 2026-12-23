package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply
import dev.breaker.dictation.updater.ApkInstaller
import dev.breaker.dictation.updater.ApkVersionCodeReader
import dev.breaker.dictation.updater.InstallResult
import dev.breaker.dictation.updater.TimerScheduler
import dev.breaker.dictation.updater.UpdateTimes
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Drives the real app wiring, buildAppUpdater, through its apkVersionCode seam with a fake reader. The
 * signing and the key are plain JDK Ed25519, because the app test classpath has no Bouncy Castle.
 */
class UpdaterWiringCodeTest {

    private val version = "1.4.2"
    private val apkUrl = "https://example.test/files/app-1.4.2.apk"
    private val apkBytes = byteArrayOf(10, 20, 30, 40, 50)
    private val sha256: String = MessageDigest.getInstance("SHA-256").digest(apkBytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val publicKey: ByteArray = pair.public.encoded.let { it.copyOfRange(it.size - 32, it.size) }

    private fun signature(): String {
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(pair.private)
        signer.update(("breaker-update-v1\n" + version + "\n" + sha256 + "\n").toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    /** The server offers version code 2 with a valid signature over the name and the digest. */
    private fun manifest(): String =
        "{\"version\":\"$version\",\"version_code\":2,\"apk_url\":\"$apkUrl\",\"sha256\":\"$sha256\"," +
            "\"signature\":\"${signature()}\",\"notes\":\"notes\"}"

    private class Transport(private val manifest: String, private val bytes: ByteArray) : HttpTransport {
        override fun send(request: CallRequest): BytesReply = BytesReply(200, manifest.toByteArray(Charsets.UTF_8))

        override fun open(request: CallRequest): StreamReply =
            StreamReply(200, null, null, bytes.size.toLong(), ByteArrayInputStream(bytes))
    }

    private class Times : UpdateTimes {
        override fun lastCheckAtMs(): Long? = null

        override fun recordCheckAtMs(atMs: Long) {
        }

        override fun recordUpdateAtMs(atMs: Long) {
        }
    }

    private class NoWait : TimerScheduler {
        override fun scheduleOnce(afterMs: Long, task: Runnable) {
        }

        override fun cancel() {
        }
    }

    /** Runs one check and one install through the app wiring; the reader answers [readerAnswer] for any file. */
    private fun install(dir: File, readerAnswer: Long?): Triple<List<InstallResult>, List<File>, List<File>> {
        val reports = ArrayList<InstallResult>()
        val launched = ArrayList<File>()
        val read = ArrayList<File>()
        val updater = buildAppUpdater(
            transport = Transport(manifest(), apkBytes),
            serverUrl = { "https://example.test/" },
            apkFolder = { dir },
            pinnedKeys = listOf(publicKey),
            isAdmin = { false },
            installedVersionCode = { 1L },
            installedVersionName = { "1.0.0" },
            installer = ApkInstaller { file ->
                launched.add(file)
                InstallResult.Started
            },
            times = Times(),
            nowMs = { 1000L },
            scheduler = NoWait(),
            onInstallResult = { reports.add(it) },
            onUpdateAvailable = { },
            apkVersionCode = ApkVersionCodeReader { file ->
                read.add(file)
                readerAnswer
            },
        )
        updater.checker.check(false)
        updater.checker.install(ReleaseInfo(version, apkUrl, sha256, signature()))
        return Triple(reports, launched, read)
    }

    @Test
    fun `the install through the app wiring reads the downloaded file and proceeds on the same code`() {
        val dir = Files.createTempDirectory("wiringcode-same").toFile()
        val (reports, launched, read) = install(dir, readerAnswer = 2L)
        assertEquals("app: the install is started", listOf<InstallResult>(InstallResult.Started), reports)
        assertEquals("app: the reader is handed the downloaded file", listOf(File(dir, "update.apk")), read)
        assertEquals("app: one file is launched", 1, launched.size)
    }

    @Test
    fun `the install through the app wiring refuses a different code and deletes the downloaded file`() {
        val dir = Files.createTempDirectory("wiringcode-differs").toFile()
        val (reports, launched, read) = install(dir, readerAnswer = 3L)
        assertEquals(
            "app: the refusal is the code mismatch sentence",
            listOf<InstallResult>(
                InstallResult.Refused("the downloaded update is not the build the server offered"),
            ),
            reports,
        )
        assertEquals("app: the reader is handed the downloaded file", listOf(File(dir, "update.apk")), read)
        assertTrue("app: nothing is launched", launched.isEmpty())
        assertFalse("app: the downloaded file is deleted", File(dir, "update.apk").exists())
    }
}
