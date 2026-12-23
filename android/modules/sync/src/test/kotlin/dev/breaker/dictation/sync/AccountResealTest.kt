package dev.breaker.dictation.sync

import dev.breaker.shared.api.SyncPush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [AccountReseal]: the re-seal pass the app runs without the queue service. */
class AccountResealTest {

    /** A port at version 2, a listing of [items] and the ids the app holds in its queue. */
    private class Rig(private val items: List<String>) {
        val keys = FakeRecordKeys()
        val uploader = CountingUploader()
        val queued = HashSet<String>()
        val transport = ScriptedPullTransport { n ->
            PullTransportResult.Answered(200, migrationPage(items, "n$n"))
        }
        val reseal = AccountReseal(transport, uploader, keys) { it in queued }

        init {
            keys.version = 2
        }
    }

    private fun oldRows(count: Int): List<String> =
        (1..count).map { migrationLive(clientId(it), it.toLong(), 1, "frame-old") }

    /** A failure here means an older row is not sealed again and sent, or the pass reads a cursor. */
    @Test
    fun `re-seals the older rows from a full listing`() {
        val rig = Rig(oldRows(2))

        val counts = rig.reseal.pass()

        assertEquals("sync: reseal: every row converted, none left", RekeyPassCounts(2, 0), counts)
        assertEquals("sync: reseal: every row pushed", listOf(clientId(1), clientId(2)), rig.uploader.pushes.map { it.clientId })
        assertEquals("sync: reseal: a single listing", 1, rig.transport.requests.size)
        assertEquals("sync: reseal: the listing starts at the top", PullRequest.first().query(), rig.transport.requests[0].query())
    }

    /** A failure here means a deleted row or a queued row is sealed or sent. */
    @Test
    fun `a deleted row and a queued row are left alone`() {
        val rig = Rig(
            listOf(
                migrationDeleted(clientId(1), 1),
                migrationLive(clientId(2), 2, 1, "frame-old"),
                migrationLive(clientId(3), 3, 1, "frame-old"),
            ),
        )
        rig.queued.add(clientId(2))

        val counts = rig.reseal.pass()

        assertEquals("sync: reseal: the free row converted, the queued row left", RekeyPassCounts(1, 1), counts)
        assertEquals("sync: reseal: only the free row is asked of the port", listOf(clientId(3)), rig.keys.resealCalls.map { it.clientId })
        assertEquals("sync: reseal: only the free row is sent", listOf(clientId(3)), rig.uploader.pushes.map { it.clientId })
    }

    /** A failure here means a second call runs while one is running. */
    @Test
    fun `a call made during a running one answers null`() {
        val keys = FakeRecordKeys()
        keys.version = 2
        val uploader = AskingAgainUploader()
        val transport = ScriptedPullTransport { n ->
            PullTransportResult.Answered(200, migrationPage(oldRows(1), "n$n"))
        }
        val reseal = AccountReseal(transport, uploader, keys) { false }
        uploader.again = { reseal.pass() }

        val first = reseal.pass()

        assertEquals("sync: reseal: the running call finishes", RekeyPassCounts(1, 0), first)
        assertEquals("sync: reseal: the upload made the second call", 1, uploader.asked)
        assertNull("sync: reseal: the second call answers null", uploader.answer)
        assertEquals("sync: reseal: the second call listed nothing", 1, transport.requests.size)
        assertEquals("sync: reseal: a later call runs", RekeyPassCounts(1, 0), reseal.pass())
    }

    /** Calls [again] from inside its first upload. */
    private class AskingAgainUploader : SyncUploader {
        var again: () -> RekeyPassCounts? = { null }
        var asked = 0
        var answer: RekeyPassCounts? = null

        override fun upload(push: SyncPush): UploadOutcome {
            if (asked == 0) {
                asked = 1
                answer = again()
            }
            return UploadOutcome.CONFIRMED
        }

        override fun delete(clientId: String): UploadOutcome = UploadOutcome.CONFIRMED
    }
}
