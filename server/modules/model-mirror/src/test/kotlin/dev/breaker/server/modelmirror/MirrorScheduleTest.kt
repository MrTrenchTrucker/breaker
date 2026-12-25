package dev.breaker.server.modelmirror

import java.nio.file.Files
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** When the runs come. The pause only writes down what it was asked for, so no test waits. */
class MirrorScheduleTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val upstream = ScriptedUpstream()

    /** What happened, in order: the pauses, the lines of the runs and the lines of the schedule. */
    private val events = ArrayList<String>()
    private lateinit var volume: Volume
    private lateinit var store: MirrorStore

    @Before
    fun setUp() {
        volume = Volume(tmp.root.toPath())
        store = MirrorStore(volume.root, HandClock()) { Long.MAX_VALUE }
    }

    private fun mirror(log: (String) -> Unit = { events.add(it.substringAfter(".bz2 ")) }) =
        upstream.run(listOf(SMALL, PARAKEET), store, log)

    /** Lets the schedule go on until its pause number [last], and calls [during] in each pause. */
    private fun schedule(mirror: MirrorRun, last: Int, during: (Int) -> Unit = {}) = runBlocking {
        var count = 0
        val pause: suspend (Duration) -> Unit = {
            events.add("pause $it")
            count++
            during(count)
            if (count == last) throw CancellationException("the test has seen enough")
        }
        launch { MirrorSchedule.runForever(mirror, { events.add(it) }, pause) }.join()
    }

    @Test
    fun `the first run comes after 2 minutes, the next after an hour while a copy is missing, then after a day`() {
        upstream.offer(SMALL, 1, "one".toByteArray())
        schedule(mirror(), last = 4) { if (it == 2) upstream.offer(PARAKEET, 2, "two".toByteArray()) }
        val expected = listOf(
            "pause PT2M", "ADDED", "NONE_YET UPSTREAM_NAME_MISSING",
            "pause PT1H", "UNCHANGED", "ADDED",
            "pause PT24H", "UNCHANGED", "UNCHANGED",
            "pause PT24H",
        )
        assertEquals(expected, events)
    }

    @Test
    fun `a failed update of a model that has a copy waits the whole day`() {
        upstream.offer(SMALL, 1, "one".toByteArray())
        upstream.offer(PARAKEET, 2, "two".toByteArray())
        mirror().run()
        events.clear()
        upstream.offer(PARAKEET, 3, "three".toByteArray())
        upstream.checkFailure = MirrorFailure(MirrorReason.UNPACK_REFUSED)
        schedule(mirror(), last = 2)
        assertEquals(listOf("pause PT2M", "UNCHANGED", "KEPT_OLD UNPACK_REFUSED", "pause PT24H"), events)
    }

    @Test
    fun `a run that throws is one line with the class name and the next run still comes`() {
        var runs = 0
        val mirror = mirror {
            runs++
            throw UnsupportedOperationException("https://secret/path")
        }
        schedule(mirror, last = 3)
        val failed = "model-mirror run FAILED UnsupportedOperationException"
        assertEquals(listOf("pause PT2M", failed, "pause PT1H", failed, "pause PT1H"), events)
        assertEquals(2, runs)
    }

    @Test
    fun `a cancelled run ends the schedule and is no failed run`() {
        schedule(mirror { throw CancellationException("stop") }, last = 3)
        assertEquals(listOf("pause PT2M"), events)
    }

    @Test
    fun `what a crash left behind is cleared before the first wait`() {
        store.prepare()
        store.beginFetch(SMALL.archiveName)
        Files.write(store.stagingFile(SMALL.archiveName), ByteArray(3))
        schedule(mirror(), last = 1) { events.add(volume.fetching() + volume.parts()) }
        assertEquals(listOf("pause PT2M", "[][]"), events)
    }

    @Test
    fun `a volume that cannot be read is told and counts as a missing copy`() {
        Files.createDirectory(volume.manifestFile)
        schedule(mirror(), last = 2)
        assertEquals(
            listOf(
                "model-mirror run FAILED MirrorFailure", "pause PT2M",
                "NONE_YET STORE_FAILED", "NONE_YET STORE_FAILED", "pause PT1H",
            ),
            events,
        )
    }
}
