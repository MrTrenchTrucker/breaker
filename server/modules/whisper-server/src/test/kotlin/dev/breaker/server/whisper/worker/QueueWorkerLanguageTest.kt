package dev.breaker.server.whisper.worker

import dev.breaker.server.whisper.db.TempDatabaseTest
import dev.breaker.server.whisper.jobs.JobFixtures
import org.junit.Assert.assertEquals
import org.junit.Test

/** The worker hands each job's stored language to the forwarder, on every attempt. */
internal class QueueWorkerLanguageTest : TempDatabaseTest() {

    @Test
    fun `each forward carries the language of its own job, or none`(): Unit = WorkerFixtures.runBounded {
        val rig = WorkerFixtures.rig(openTemp())
        val withLanguage = rig.store.enqueue(1L, JobFixtures.audio(1), "sv")
        val without = rig.store.enqueue(2L, JobFixtures.audio(2))

        while (rig.worker.runOnce()) {
            // drain
        }

        assertEquals(
            "whisper-server: the forwards must carry the jobs' own languages in order",
            listOf(withLanguage to "sv", without to null),
            rig.forwarder.calls.map { call -> call.jobId to call.language },
        )
    }

    @Test
    fun `a retry carries the language again`(): Unit = WorkerFixtures.runBounded {
        val rig = WorkerFixtures.rig(
            openTemp(),
            script = listOf({ _ -> ForwardOutcome.Failure("the service is busy") }),
        )
        rig.store.enqueue(1L, JobFixtures.audio(1), "fi")

        while (rig.worker.runOnce()) {
            // drain
        }

        assertEquals(
            "whisper-server: both attempts must carry the language",
            listOf("fi", "fi"),
            rig.forwarder.calls.map { call -> call.language },
        )
    }
}
