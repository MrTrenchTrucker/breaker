package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The device name on a password sign-in: the one retry on a 400 bad_request, the name rule and the failure texts. */
class LoginDeviceNameRetryTest {
    private val verifierText = base64Of(FAKE_VERIFIER_BYTES)
    private val nameText = "handset-ZQ7"
    private val badRequest = "{\"error\":\"bad_request\",\"message\":\"Invalid request body\"}"
    private val plainBody = "{\"username\":\"ada\",\"auth_verifier\":\"" + verifierText + "\"}"
    private val namedBody = "{\"username\":\"ada\",\"auth_verifier\":\"" + verifierText +
        "\",\"device_name\":\"" + nameText + "\"}"

    /** A service on the rig's fakes whose device name comes from [name]. */
    private fun serviceFor(rig: Rig, name: () -> String?): ServerAuthService =
        ServerAuthService(
            baseUrl = { rig.base },
            http = rig.http,
            keyDerivation = rig.keys,
            vault = rig.vault,
            saltSource = { rig.salt },
            deviceName = name,
        )

    private fun loginsOf(rig: Rig): List<AuthHttpRequest> = rig.http.requests.filter { it.url == LOGIN_URL }

    @Test
    fun `a 400 bad_request to a sign-in with the name is retried once without it and the sign-in succeeds`() {
        val rig = Rig()
        var reads = 0
        rig.answerSaltOk()
        rig.http.answer(400, badRequest)
        rig.answerLoginOk(bearer = "tok-retry")
        val session = serviceFor(rig) {
            reads += 1
            nameText
        }.login("ada", testPassword())
        assertEquals("tok-retry", session.token)
        val logins = loginsOf(rig)
        assertEquals(2, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
        assertEquals(plainBody, bodyText(logins[1]))
        assertEquals("one key derivation", 1, rig.keys.calls.size)
        assertEquals("the name is read once for the call", 1, reads)
    }

    @Test
    fun `a 401 is never retried and the sign-in fails as bad credentials`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.http.answer(401, badRequest)
        val failure = assertThrows(AuthFailure::class.java) {
            serviceFor(rig) { nameText }.login("ada", testPassword())
        }
        assertEquals(AuthFailureReason.BAD_CREDENTIALS, failure.reason)
        assertEquals(1, loginsOf(rig).size)
    }

    @Test
    fun `a second 400 is not retried again and the sign-in fails as a server error`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.http.answer(400, badRequest)
        rig.http.answer(400, badRequest)
        val failure = assertThrows(AuthFailure::class.java) {
            serviceFor(rig) { nameText }.login("ada", testPassword())
        }
        assertEquals(AuthFailureReason.SERVER_ERROR, failure.reason)
        val logins = loginsOf(rig)
        assertEquals(2, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
        assertEquals(plainBody, bodyText(logins[1]))
    }

    @Test
    fun `403, 423, 429 and 503 are never retried even with the bad_request body`() {
        val expected = listOf(
            403 to AuthFailureReason.SERVER_ERROR,
            423 to AuthFailureReason.NAME_LOCKED,
            429 to AuthFailureReason.RATE_LIMITED,
            503 to AuthFailureReason.SERVER_ERROR,
        )
        for ((status, reason) in expected) {
            val rig = Rig()
            rig.answerSaltOk()
            rig.http.answer(status, badRequest)
            val failure = assertThrows(AuthFailure::class.java) {
                serviceFor(rig) { nameText }.login("ada", testPassword())
            }
            assertEquals("status $status", reason, failure.reason)
            assertEquals("status $status sends one login", 1, loginsOf(rig).size)
        }
    }

    @Test
    fun `with no name a 400 bad_request is not retried`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.http.answer(400, badRequest)
        val failure = assertThrows(AuthFailure::class.java) {
            serviceFor(rig) { null }.login("ada", testPassword())
        }
        assertEquals(AuthFailureReason.SERVER_ERROR, failure.reason)
        val logins = loginsOf(rig)
        assertEquals(1, logins.size)
        assertEquals(plainBody, bodyText(logins[0]))
    }

    @Test
    fun `a 400 whose body is not bad_request json is not retried`() {
        val bodies = listOf(
            "",
            "not json",
            "{\"error\":\"unauthorized\",\"message\":\"Invalid request body\"}",
            "{\"message\":\"Invalid request body\"}",
            "{\"error\":\"bad_request\"",
        )
        for (body in bodies) {
            val rig = Rig()
            rig.answerSaltOk()
            rig.http.answer(400, body)
            val failure = assertThrows(AuthFailure::class.java) {
                serviceFor(rig) { nameText }.login("ada", testPassword())
            }
            assertEquals("body $body", AuthFailureReason.SERVER_ERROR, failure.reason)
            assertEquals("body $body sends one login", 1, loginsOf(rig).size)
        }
    }

    @Test
    fun `a name the provider throws for, a blank name, a 65 code point name, a control character or a lone surrogate is not sent`() {
        val providers: List<() -> String?> = listOf(
            { throw IllegalStateException("the provider refused") },
            { "   " },
            { "a".repeat(65) },
            { "ab\u0007c" },
            { "Pixel\uD800" },
        )
        for ((index, provider) in providers.withIndex()) {
            val rig = Rig()
            rig.answerSaltOk()
            rig.answerLoginOk()
            serviceFor(rig, provider).login("ada", testPassword())
            val logins = loginsOf(rig)
            assertEquals("provider $index sends one login", 1, logins.size)
            assertEquals("provider $index sends no name", plainBody, bodyText(logins[0]))
        }
    }

    @Test
    fun `a name with an astral code point is sent whole`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.answerLoginOk()
        val emojiName = "Pixel \uD83D\uDE00"
        serviceFor(rig) { emojiName }.login("ada", testPassword())
        val logins = loginsOf(rig)
        assertEquals(1, logins.size)
        assertEquals(
            "{\"username\":\"ada\",\"auth_verifier\":\"" + verifierText +
                "\",\"device_name\":\"" + emojiName + "\"}",
            bodyText(logins[0]),
        )
    }

    @Test
    fun `a name the server accepts is sent on the first sign-in only once`() {
        val rig = Rig()
        rig.answerSaltOk()
        rig.answerLoginOk()
        serviceFor(rig) { nameText }.login("ada", testPassword())
        val logins = loginsOf(rig)
        assertEquals(1, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
    }

    @Test
    fun `a fallback in one sign-in does not carry over to the next sign-in of the same service`() {
        val rig = Rig()
        val service = serviceFor(rig) { nameText }
        rig.answerSaltOk()
        rig.http.answer(400, badRequest)
        rig.answerLoginOk(bearer = "tok-first")
        service.login("ada", testPassword())
        rig.answerSaltOk()
        rig.answerLoginOk(bearer = "tok-second")
        assertEquals("tok-second", service.login("ada", testPassword()).token)
        assertEquals(listOf(namedBody, plainBody, namedBody), loginsOf(rig).map { bodyText(it) })
    }

    @Test
    fun `the device name is in no failure message and in no toString of a failure`() {
        val scenarios = listOf<(Rig) -> Unit>(
            { rig -> rig.http.answer(401, badRequest) },
            { rig ->
                rig.http.answer(400, badRequest)
                rig.http.answer(400, badRequest)
            },
            { rig -> rig.http.answer(503, badRequest) },
        )
        for (scenario in scenarios) {
            val rig = Rig()
            rig.answerSaltOk()
            scenario(rig)
            val failure = assertThrows(AuthFailure::class.java) {
                serviceFor(rig) { nameText }.login("ada", testPassword())
            }
            assertFalse(failure.message.orEmpty().contains(nameText))
            assertFalse(failure.toString().contains(nameText))
            assertFalse(failure.cause?.toString().orEmpty().contains(nameText))
        }
    }

    @Test
    fun `a register and the sign-in that follows it send the name and the register body holds no name`() {
        val rig = Rig()
        rig.http.answer(201)
        rig.http.answer(400, badRequest)
        rig.answerLoginOk(bearer = "tok-reg")
        val session = serviceFor(rig) { nameText }.register("ada", testPassword())
        assertEquals("tok-reg", session.token)
        val requests = rig.http.requests
        assertEquals(REGISTER_URL, requests[0].url)
        assertFalse(bodyText(requests[0]).contains("device_name"))
        val logins = loginsOf(rig)
        assertEquals(2, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
        assertEquals(plainBody, bodyText(logins[1]))
    }

    @Test
    fun `after a fallback the key step's second sign-in goes without the name and is sent once`() {
        val kr = KeyRig()
        val service = ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = kr.sessions,
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            deviceName = { nameText },
        )
        kr.rig.answerSaltOk()
        kr.http.answer(400, badRequest)
        kr.rig.answerLoginOk("tok-1")
        kr.http.answer(409)
        kr.http.answer(200, keyedLoginBody("tok-2", 3))
        kr.http.answer(200)
        val session = service.login("ada", testPassword())
        assertEquals("tok-2", session.token)
        val logins = kr.http.requests.filter { it.url == LOGIN_URL }
        assertEquals(3, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
        assertEquals(plainBody, bodyText(logins[1]))
        assertEquals(bodyText(logins[1]), bodyText(logins[2]))
        assertEquals("one key derivation", 1, kr.derive.calls.size)
        assertTrue("the keys POST ran once", kr.http.requests.count { it.url == KEY_KEYS_URL } == 1)
    }

    /** A complete-reset service whose key step must sign in again: the reset reply has no keys, the upload is refused. */
    private fun resetService(kr: KeyRig, name: () -> String?): ServerAuthService =
        ServerAuthService(
            baseUrl = { kr.rig.base },
            http = kr.http,
            keyDerivation = kr.derive,
            vault = kr.sessions,
            keyPorts = kr.ports,
            saltSource = { kr.rig.salt },
            deviceName = name,
        )

    @Test
    fun `the complete-reset request and its key step's relogin send the name`() {
        val kr = KeyRig()
        kr.http.answer(200, loginReplyBody("tok-9", "user"))
        kr.http.answer(409)
        kr.http.answer(200, keyedLoginBody("tok-10", 3))
        val session = resetService(kr) { nameText }.completeReset(
            "ada", "reset-ada-123".toCharArray(), testPassword(),
        )
        assertEquals("tok-10", session.token)
        val resets = kr.http.requests.filter { it.url == "https://box.example/v1/auth/complete-reset" }
        assertEquals(1, resets.size)
        assertTrue(bodyText(resets[0]).endsWith(",\"device_name\":\"" + nameText + "\"}"))
        val logins = loginsOf(kr.rig)
        assertEquals(1, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
        assertEquals("one key derivation", 1, kr.derive.calls.size)
    }

    @Test
    fun `a 400 bad_request on the complete-reset relogin is retried once without the name`() {
        val kr = KeyRig()
        kr.http.answer(200, loginReplyBody("tok-9", "user"))
        kr.http.answer(409)
        kr.http.answer(400, badRequest)
        kr.http.answer(200, keyedLoginBody("tok-10", 3))
        val session = resetService(kr) { nameText }.completeReset(
            "ada", "reset-ada-123".toCharArray(), testPassword(),
        )
        assertEquals("tok-10", session.token)
        val logins = loginsOf(kr.rig)
        assertEquals(2, logins.size)
        assertEquals(namedBody, bodyText(logins[0]))
        assertEquals(plainBody, bodyText(logins[1]))
        assertEquals("the keys POST ran once", 1, kr.http.requests.count { it.url == KEY_KEYS_URL })
    }
}
