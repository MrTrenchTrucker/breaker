package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AuthHttp
import dev.breaker.dictation.auth.client.AuthHttpReply
import dev.breaker.dictation.auth.client.AuthHttpRequest
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.service.DictationServiceController
import dev.breaker.dictation.service.FakeLauncher
import dev.breaker.dictation.service.FakePermission
import dev.breaker.dictation.ui.DeviceItem
import dev.breaker.dictation.ui.DevicesControl
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The devices joints through the real root: the root's auth service gives the list source and the sign-out calls, and
 * the handler runs over them as the mount would build it. A transport answers the device list and the device deletes
 * from a small table of three rows, the phone's own row in the middle, and keeps every device request as its method and
 * path. The sign-in transports, the software key and the files are the change-password rig's.
 */
class DevicesThroughRootTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val softwareKey = SecretKeySpec(ByteArray(32) { 3 }, "AES")
    private val address = "https://example.test"
    private val crypto = HrFakeCrypto()
    private val idleHttp = HrHttp { AuthHttpReply(200, ByteArray(0)) }
    private val loginHttp = hrLoginHttp()

    private val table: List<DevRow> = listOf(
        DevRow(21L, "Kitchen tablet", "2026-12-01T10:00:00.000Z", false),
        DevRow(22L, "Ada phone", "2026-12-02T11:00:00.000Z", true),
        DevRow(23L, "Office laptop", "2026-12-03T12:00:00.000Z", false),
    )

    /** One row of the server table: its id, name, last-seen text in the wire form, and the current flag. */
    private class DevRow(val id: Long, val name: String, val seen: String, val current: Boolean)

    /**
     * The device transport. A GET of the list answers the rows still signed in, in table order. A DELETE of a row still
     * signed in answers 204 and removes it; a DELETE of any other id answers 404, and so does a DELETE of an id in
     * [answersGone], which stays listed. Every other request goes to [inner]. Each device request is kept as its method
     * and path.
     */
    private class DevWire(
        private val table: List<DevRow>,
        private val signedIn: MutableList<Long>,
        private val answersGone: Set<Long>,
        private val inner: AuthHttp,
    ) : AuthHttp {
        val sent: MutableList<String> = mutableListOf()

        override fun send(request: AuthHttpRequest): AuthHttpReply {
            val path: String = request.url.removePrefix("https://example.test")
            if (!path.startsWith("/v1/auth/devices")) return inner.send(request)
            sent += request.method + " " + path
            if (request.method == "GET" && path == "/v1/auth/devices") {
                return AuthHttpReply(200, listBody().toByteArray())
            }
            val id: Long? = if (request.method == "DELETE") path.removePrefix("/v1/auth/devices/").toLongOrNull() else null
            return when {
                id == null -> AuthHttpReply(405, ByteArray(0))
                id in answersGone -> AuthHttpReply(404, ByteArray(0))
                signedIn.remove(id) -> AuthHttpReply(204, ByteArray(0))
                else -> AuthHttpReply(404, ByteArray(0))
            }
        }

        private fun listBody(): String {
            val rows: String = table.filter { it.id in signedIn }.joinToString(",") { row ->
                """{"id":${row.id},"name":"${row.name}","last_seen":"${row.seen}","current":${row.current}}"""
            }
            return """{"devices":[$rows]}"""
        }
    }

    /** A control that records each answer in order into [events]. */
    private class RootDevControl(private val events: MutableList<String>) : DevicesControl {
        override fun refresh() {
            events += "refresh"
        }

        override fun showDevices(items: List<DeviceItem>) {
            events += "showDevices:" + items.joinToString(",") { it.id.toString() }
        }

        override fun busy() {
            events += "busy"
        }

        override fun doneOne() {
            events += "doneOne"
        }

        override fun doneOthers() {
            events += "doneOthers"
        }

        override fun failed(line: String?) {
            events += "failed:$line"
        }
    }

    /** A main post that runs its block at once. */
    private class RootInlineMain : MainPost {
        override fun post(block: () -> Unit) {
            block()
        }
    }

    /** A background that runs its block at once, on the calling thread. */
    private class RootInlineBackground : Background {
        override fun submit(block: () -> Unit) {
            block()
        }
    }

    private fun root(http: AuthHttp): BreakerCompositionRoot {
        val built = BreakerCompositionRoot(
            filesDir = tmp.root,
            historyStore = RecordingHistoryStore(),
            serviceController = DictationServiceController(FakePermission(), FakeLauncher()),
            committer = FakeCommitter(),
            authHttp = { _ -> http },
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

    /** A root signed in as one account, with the device transport over [signedIn] and the sign-in transports behind it. */
    private fun rootSignedInAs(
        signedIn: MutableList<Long>,
        answersGone: Set<Long> = emptySet(),
    ): Pair<BreakerCompositionRoot, DevWire> {
        val wire = DevWire(table, signedIn, answersGone, keysSettlingHttp(loginHttp, 3))
        val built = root(wire)
        built.authService.login("ada", "pw".toCharArray())
        return Pair(built, wire)
    }

    /** The devices handler the mount would build over the root's own list source and sign-out calls. */
    private fun handlerOver(built: BreakerCompositionRoot, events: MutableList<String>): DevicesHandler {
        val service = built.authService
        val handler = DevicesHandler(
            sourceOf(service)!!,
            actionsOf(service)!!,
            { millis -> "d$millis" },
            RootInlineMain(),
            RootInlineBackground(),
        )
        handler.control = RootDevControl(events)
        return handler
    }

    @Test
    fun `signing out the other devices lists, deletes each other row in order, and lists again`() {
        val signedIn = mutableListOf(21L, 22L, 23L)
        val (built, wire) = rootSignedInAs(signedIn)
        val events = mutableListOf<String>()
        handlerOver(built, events).signOutOthers()

        assertEquals(
            "wiring: devices: the other devices must be listed, deleted row by row in list order, and listed again",
            listOf(
                "GET /v1/auth/devices",
                "DELETE /v1/auth/devices/21",
                "DELETE /v1/auth/devices/23",
                "GET /v1/auth/devices",
            ),
            wire.sent,
        )
        assertEquals(
            "wiring: devices: the other devices must answer done once and then show the reloaded rows",
            listOf("doneOthers", "showDevices:22"),
            events,
        )
        assertEquals("wiring: devices: only the phone's own row may stay signed in", listOf(22L), signedIn)
    }

    @Test
    fun `signing out the other devices sends exactly two deletes, none for the current row, none to sign-out-all`() {
        val signedIn = mutableListOf(21L, 22L, 23L)
        val (built, wire) = rootSignedInAs(signedIn)
        handlerOver(built, mutableListOf()).signOutOthers()

        val deletes: List<String> = wire.sent.filter { it.startsWith("DELETE ") }
        assertEquals("wiring: devices: the other devices must take exactly two deletes", 2, deletes.size)
        assertFalse("wiring: devices: the current row must never be deleted", deletes.any { it.endsWith("/22") })
        assertFalse("wiring: devices: the sign-out-all path must never be called", wire.sent.any { it.contains("sign-out-all") })
    }

    @Test
    fun `signing out one other row deletes that id once, answers done one and then lists the rows left`() {
        val signedIn = mutableListOf(21L, 22L, 23L)
        val (built, wire) = rootSignedInAs(signedIn)
        val events = mutableListOf<String>()
        handlerOver(built, events).signOut(23L)

        assertEquals(
            "wiring: devices: one row must take one delete and then the list",
            listOf("DELETE /v1/auth/devices/23", "GET /v1/auth/devices"),
            wire.sent,
        )
        assertEquals("wiring: devices: one row must answer done one and then show the rows left", listOf("doneOne", "showDevices:21,22"), events)
    }

    @Test
    fun `a device already gone answers 404, counts as done, and the rows are listed again`() {
        val signedIn = mutableListOf(22L, 23L)
        val (built, wire) = rootSignedInAs(signedIn)
        val events = mutableListOf<String>()
        handlerOver(built, events).signOut(21L)

        assertEquals(
            "wiring: devices: a 404 on one delete must be sent once and then the list",
            listOf("DELETE /v1/auth/devices/21", "GET /v1/auth/devices"),
            wire.sent,
        )
        assertEquals("wiring: devices: a 404 on one delete must answer done one", listOf("doneOne", "showDevices:22,23"), events)
    }

    @Test
    fun `a 404 on one other row counts as gone and the other rows are still deleted`() {
        val signedIn = mutableListOf(21L, 22L, 23L)
        val (built, wire) = rootSignedInAs(signedIn, answersGone = setOf(21L))
        val events = mutableListOf<String>()
        handlerOver(built, events).signOutOthers()

        assertEquals(
            "wiring: devices: a 404 on one other row must not stop the calls",
            listOf(
                "GET /v1/auth/devices",
                "DELETE /v1/auth/devices/21",
                "DELETE /v1/auth/devices/23",
                "GET /v1/auth/devices",
            ),
            wire.sent,
        )
        assertEquals("wiring: devices: the 404 row and the deleted row must count as done", listOf("doneOthers", "showDevices:21,22"), events)
    }

    @Test
    fun `with no session every devices call answers failed with no line and sends no request`() {
        val wire = DevWire(table, mutableListOf(21L, 22L, 23L), emptySet(), keysSettlingHttp(loginHttp, 3))
        val built = root(wire)
        val events = mutableListOf<String>()
        val handler = handlerOver(built, events)
        handler.signOutOthers()
        handler.signOut(21L)
        handler.load()

        assertEquals(
            "wiring: devices: with no session each call must answer failed with no line",
            listOf("failed:null", "failed:null", "failed:null"),
            events,
        )
        assertEquals("wiring: devices: with no session no request may be sent", emptyList<String>(), wire.sent)
    }
}
