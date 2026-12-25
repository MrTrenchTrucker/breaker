package dev.breaker.server.modelmirror

import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * An upload that was downloaded and refused is not downloaded again for 24 hours, while the runs still come every
 * hour. The pause moves the hand-set time on by what it was asked for, so no test waits.
 */
class MirrorRefusedUploadTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val upstream = ScriptedUpstream()
    private val log = ArrayList<String>()
    private val pauses = ArrayList<Duration>()
    private var nanos = 0L
    private val v1 = "one".toByteArray()
    private val v2 = "two".toByteArray()

    /** Lets the schedule go on until its pause number [last], and calls [during] with the number of each pause. */
    private fun schedule(last: Int, during: (Int) -> Unit = {}) = runBlocking {
        val store = MirrorStore(tmp.root.toPath(), HandClock()) { Long.MAX_VALUE }
        val mirror = MirrorRun(
            entries = listOf(PARAKEET),
            store = store,
            list = upstream::list,
            download = upstream::download,
            check = upstream::check,
            log = { log.add(it.substringAfter(".bz2 ")) },
            nanoTime = { nanos },
        )
        val pause: suspend (Duration) -> Unit = {
            pauses.add(it)
            nanos += it.toNanos()
            during(pauses.size)
            if (pauses.size == last) throw CancellationException("the test has seen enough")
        }
        launch { MirrorSchedule.runForever(mirror, { line -> log.add(line) }, pause) }.join()
    }

    @Test
    fun `a refused upload is downloaded once in 24 hours and every run in between says the same`() {
        upstream.offer(PARAKEET, 1, v1)
        upstream.checkFailure = MirrorFailure(MirrorReason.DIGEST_MISMATCH)
        val downloads = ArrayList<Int>()
        schedule(last = 26) { downloads.add(upstream.downloaded.size) }
        // Pause 1 is before the first run; run 25 begins 24 hours after the refusal.
        assertEquals(listOf(0) + List(24) { 1 } + 2, downloads)
        assertEquals(listOf(Duration.ofMinutes(2)) + List(25) { Duration.ofHours(1) }, pauses)
        assertEquals(List(25) { "NONE_YET DIGEST_MISMATCH" }, log)
    }

    @Test
    fun `a new upload is downloaded at the next run, under a new id or with a new date`() {
        upstream.offer(PARAKEET, 1, v1)
        upstream.checkFailure = MirrorFailure(MirrorReason.UNPACK_REFUSED)
        schedule(last = 4) { pause ->
            if (pause == 2) upstream.offer(PARAKEET, 2, v1)
            if (pause == 3) {
                upstream.checkFailure = null
                upstream.offer(PARAKEET, 2, v2, updatedAt = "2026-12-25T00:00:00Z")
            }
        }
        assertEquals(listOf(1L, 2L, 2L), upstream.downloaded)
        assertEquals(listOf("NONE_YET UNPACK_REFUSED", "NONE_YET UNPACK_REFUSED", "ADDED"), log)
    }

    @Test
    fun `an upload that differs in its size alone is a new one and is downloaded at the next run`() {
        upstream.offer(PARAKEET, 1, v1)
        upstream.checkFailure = MirrorFailure(MirrorReason.SIZE_MISMATCH)
        schedule(last = 3) { pause ->
            if (pause == 2) {
                upstream.checkFailure = null
                upstream.offer(PARAKEET, 1, v1 + v2)
            }
        }
        assertEquals(listOf(1L, 1L), upstream.downloaded)
        assertEquals(listOf("NONE_YET SIZE_MISMATCH", "ADDED"), log)
    }

    @Test
    fun `a download that failed or a part that could not be read is tried again at the next run`() {
        upstream.offer(PARAKEET, 1, v1)
        upstream.downloadFailure = MirrorFailure(MirrorReason.DOWNLOAD_FAILED)
        schedule(last = 4) { pause ->
            if (pause == 2) {
                upstream.downloadFailure = null
                upstream.checkFailure = MirrorFailure(MirrorReason.STORE_FAILED)
            }
            if (pause == 3) upstream.checkFailure = null
        }
        assertEquals(listOf(1L, 1L, 1L), upstream.downloaded)
        assertEquals(listOf("NONE_YET DOWNLOAD_FAILED", "NONE_YET STORE_FAILED", "ADDED"), log)
    }
}
