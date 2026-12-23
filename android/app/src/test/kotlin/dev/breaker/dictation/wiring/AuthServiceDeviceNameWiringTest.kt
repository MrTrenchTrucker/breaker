package dev.breaker.dictation.wiring

import dev.breaker.dictation.gates.AppSourceFiles
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The device name at sign-in: the auth service built by [buildAuthService] puts the name in the
 * login body when its provider gives one, and puts no device name key when no provider is given.
 * The composition root hands the platform name provider to its auth service, and the pin reads
 * the root's auth service block from the real file with comments and literal text removed.
 */
class AuthServiceDeviceNameWiringTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val name = "Example Phone 1"

    /** The login body the service sends, read from the recorded transport; the verifier in it is never printed. */
    private fun loginBody(withProvider: Boolean): String {
        val http = hrLoginHttp()
        val vault = FileSessionVault(File(tmp.root, "session.vault"), AesSessionSeal { softwareKey })
        val service = if (withProvider) {
            buildAuthService({ address }, vault, http, HrKeyDerivation(), null, deviceName = { name })
        } else {
            buildAuthService({ address }, vault, http, HrKeyDerivation(), null)
        }
        service.login("user", "a-very-long-password".toCharArray())
        return http.sent.single { it.url.contains("/v1/auth/login") }.bodyText
    }

    @Test
    fun `a login through the auth service sends the device name in the login body`() {
        val body = loginBody(withProvider = true)
        assertTrue(
            "wiring: the login body must carry the device name",
            body.contains("\"device_name\":\"" + name + "\""),
        )
    }

    @Test
    fun `a login with no device name provider sends no device name key`() {
        val body = loginBody(withProvider = false)
        assertFalse(
            "wiring: the login body must carry no device name key",
            body.contains("device_name"),
        )
    }

    @Test
    fun `the composition root hands the platform device name provider to the auth service`() {
        val code = AppSourceFiles.strip(AppSourceFiles.mainFile("kotlin/dev/breaker/dictation/BreakerCompositionRoot.kt")).code
        val start = code.indexOf("private val serverAuth: ServerAuthService by lazy {")
        assertTrue("wiring: the root has no lazy auth service block", start >= 0)
        val end = code.indexOf("}", start)
        assertTrue("wiring: the lazy auth service block has no closing brace", end >= 0)
        val block = code.substring(start, end + 1)
        assertTrue("wiring: the auth service block must call buildAuthService", block.contains("buildAuthService("))
        assertTrue(
            "wiring: the auth service block must pass deviceName = ::appDeviceName",
            block.contains("deviceName = ::appDeviceName"),
        )
    }
}
