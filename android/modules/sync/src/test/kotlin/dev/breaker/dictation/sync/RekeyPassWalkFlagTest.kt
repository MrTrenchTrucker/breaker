package dev.breaker.dictation.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The walk flag across a rekey pass. A rekey pass that meets a failed upload sets the flag, and it must
 * hand the flag back as it found it, so the ordinary passes after it behave as they would without it.
 * The observable is the listing: a pass makes a pull request only while pending is set, and a walk that
 * completes with the flag set keeps pending, so the next pass lists again.
 */
class RekeyPassWalkFlagTest {

    /** One record at version 1 under a port at version 2, and the migration over the same fakes. */
    private class Walk {
        val keys = FakeRecordKeys()
        val uploader = CountingUploader()
        val transport = ScriptedPullTransport { n ->
            val items = listOf(migrationLive(clientId(1), 1, 1, "frame-old"))
            PullTransportResult.Answered(200, migrationPage(items, "n$n"))
        }
        val migration = RecordMigration(transport, RecordingQueueProbe(), uploader, keys)

        init {
            keys.version = 2
        }

        /** One ordinary pass. The answer is the listings it made, one pull request each. */
        fun ordinaryPass(): Int {
            val before = transport.requests.size
            migration.pass()
            return transport.requests.size - before
        }
    }

    /**
     * A failure here means a rekey pass that meets a failed upload leaves walkProblem set, so the ordinary
     * walk after it keeps pending and lists once more than the same passes list without the rekey pass.
     */
    @Test
    fun `a failed upload in a rekey pass does not change how many listings the next ordinary passes make`() {
        val control = Walk()
        control.uploader.script(UploadOutcome.UNREACHABLE)
        control.ordinaryPass()
        val controlPasses = listOf(control.ordinaryPass(), control.ordinaryPass())

        val walk = Walk()
        walk.uploader.script(UploadOutcome.UNREACHABLE)
        walk.ordinaryPass()
        walk.uploader.script(UploadOutcome.FAILED)
        val counts = walk.migration.rekeyPass()
        assertEquals("sync: rekeyPass: the failed upload is left, nothing converted", RekeyPassCounts(0, 1), counts)
        assertEquals("sync: rekeyPass: the failure was counted", 1, walk.migration.counts.failed)
        val rekeyPasses = listOf(walk.ordinaryPass(), walk.ordinaryPass())

        assertEquals("sync: rekeyPass: the control's ordinary passes list once, then stop", listOf(1, 0), controlPasses)
        assertEquals(
            "sync: rekeyPass: the ordinary passes after the rekey pass list as the control's do",
            controlPasses,
            rekeyPasses,
        )
    }

    /**
     * A failure here means an ordinary pass that meets a failed upload does not leave its walk problem for the
     * walk that completes next, so the listing that follows it stops one pass too early.
     */
    @Test
    fun `an ordinary pass that meets a failed upload keeps the walk listing for one more pass`() {
        val walk = Walk()
        walk.uploader.script(UploadOutcome.UNREACHABLE)
        walk.ordinaryPass()
        walk.uploader.script(UploadOutcome.FAILED)
        val failing = walk.ordinaryPass()

        assertEquals("sync: rekeyPass: the failing ordinary pass lists once", 1, failing)
        assertEquals("sync: rekeyPass: the failure was counted", 1, walk.migration.counts.failed)
        val after = listOf(walk.ordinaryPass(), walk.ordinaryPass(), walk.ordinaryPass())

        assertEquals(
            "sync: rekeyPass: the next pass lists again, the one after it lists, then no more",
            listOf(1, 1, 0),
            after,
        )
    }

    /**
     * A failure here means a rekey pass hands back a walk problem that an ordinary pass set before it as
     * something other than what it was, so the walk that completes next does not keep pending.
     */
    @Test
    fun `a rekey pass between a failed ordinary pass and the next keeps the walk problem the pass set`() {
        val walk = Walk()
        walk.uploader.script(UploadOutcome.FAILED)
        walk.ordinaryPass()
        assertEquals("sync: rekeyPass: the ordinary pass counted its failure", 1, walk.migration.counts.failed)

        val counts = walk.migration.rekeyPass()
        assertEquals("sync: rekeyPass: the record is converted by the rekey pass", RekeyPassCounts(1, 0), counts)
        val after = listOf(walk.ordinaryPass(), walk.ordinaryPass(), walk.ordinaryPass())

        assertEquals(
            "sync: rekeyPass: the walk the flag belongs to keeps pending when it completes, then it stops",
            listOf(1, 1, 0),
            after,
        )
    }
}
