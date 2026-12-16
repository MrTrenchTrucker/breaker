package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AccountNotices
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.ServerAuthService
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.HomeControl
import java.time.Instant
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Records the notice lines the Home view is given; every other Home call does nothing. */
private class NoticeRootHome : HomeControl {
    val shown: MutableList<String?> = mutableListOf()

    override fun showLine(line: String?) {}

    override fun showRecording(recording: Boolean) {}

    override fun refresh() {}

    override fun showNotice(notice: String?) {
        shown.add(notice)
    }
}

/**
 * A password sign-in through the real root, then the launcher's resume on the account notices. The
 * login answer names the two account dates, and the root's own settings file keeps the dates shown.
 * Over the same fake transports and software key as the rekey test, with real files.
 */
class AccountNoticeThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val crypto = HrFakeCrypto()
    private val idleHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val resetAt = "2026-11-01T10:00:00Z"
    private val rekeyedAt = "2026-11-05T12:30:00Z"

    /** The rig's login transport, with a login answer that carries the two account dates. */
    private fun datedLoginHttp(): AuthHttp {
        val inner = hrLoginHttp()
        val answer = """{"token":"tok-1","role":"admin","key_version":0,"account_id":1,""" +
            "\"reset_at\":\"$resetAt\",\"rekeyed_at\":\"$rekeyedAt\"}"
        return AuthHttp { request ->
            if (request.url.contains("/v1/auth/login")) {
                AuthHttpReply(200, answer.toByteArray(Charsets.UTF_8))
            } else {
                inner.send(request)
            }
        }
    }

    private fun root(): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> keysSettlingHttp(datedLoginHttp(), 3) },
            keyDerivation = { HrKeyDerivation() },
            keySupplier = { softwareKey },
            exchangeHttp = { _ -> idleHttp },
            logoutHttp = { _ -> idleHttp },
            cryptoService = { crypto },
        )
            .also { it.accountChangeGuard = { NoOpAccountChangeGuard() } }
        built.settingsStore.save(AppSettings().copy(serverUrl = address))
        return built
    }

    /** The one notice line for the two dates, each sentence in the phone's own date text for the same instant. */
    private fun expectedLine(): String {
        val reset = "This account was reset on " + localDateText(Instant.parse(resetAt).toEpochMilli()) + "."
        val keys = "The keys of this account last changed on " +
            localDateText(Instant.parse(rekeyedAt).toEpochMilli()) + "."
        return "$reset $keys"
    }

    @Test
    fun `a password sign-in shows both account dates on the first resume of the launcher`() {
        val built = root()
        built.authService.login("ada", "pw".toCharArray())
        assertEquals(
            "root: the login answer's dates must reach the sign-in service",
            AccountNotices(Instant.parse(resetAt).toEpochMilli(), Instant.parse(rekeyedAt).toEpochMilli()),
            (built.authService as ServerAuthService).lastAccountNotices,
        )
        val home = NoticeRootHome()
        accountNoticeHomeOf(built).onResume(home)
        assertEquals(
            "root: the Home view must be given the one notice line with both dates",
            listOf(expectedLine()),
            home.shown,
        )
    }

    @Test
    fun `a second resume after the dates are shown shows no notice again`() {
        val built = root()
        built.authService.login("ada", "pw".toCharArray())
        val home = NoticeRootHome()
        accountNoticeHomeOf(built).onResume(home)
        accountNoticeHomeOf(built).onResume(home)
        assertEquals(
            "root: the second resume must not show the dates again",
            listOf(expectedLine()),
            home.shown,
        )
    }
}
