package dev.breaker.server.whisper.worker

import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which service is in use after each kind of answer of sync-api, and how often sync-api is asked. */
internal class ServiceSettingTest {

    private val environment = DownstreamConfig(
        baseUrl = "http://environment.example",
        model = "model-x",
        requestTimeout = Duration.ofSeconds(77),
        wordTimestamps = true,
    )
    private val answers = ArrayDeque<StoredSetting>()
    private var reads = 0
    private var nowNanos = -5_000_000_000L

    // A read more than the test has scripted fails: removeFirst throws on an empty queue.
    private val setting = ServiceSetting(
        SettingReader {
            reads += 1
            answers.removeFirst()
        },
        environment,
    ) { nowNanos }

    private fun saved(baseUrl: String, apiKey: String? = null, enabled: Boolean = true): StoredSetting =
        StoredSetting.Saved(baseUrl, enabled, apiKey)

    private fun passSeconds(seconds: Long) {
        nowNanos += Duration.ofSeconds(seconds).toNanos()
    }

    private fun targetOf(answer: ServiceAnswer): DownstreamConfig {
        assertTrue("whisper-server: a service must be in use, was $answer", answer is ServiceAnswer.Use)
        return (answer as ServiceAnswer.Use).target
    }

    @Test
    fun `a saved service wins and keeps the model, the timeout and the word flag of the environment`(): Unit =
        WorkerFixtures.runBounded {
            answers.add(saved("http://a.example", "key-of-a"))

            val target = targetOf(setting.current())

            assertEquals(
                "whisper-server: address and key are the saved ones, the rest is the environment's",
                environment.copy(baseUrl = "http://a.example", apiKey = "key-of-a", checked = true),
                target,
            )
        }

    @Test
    fun `the environment is used only when sync-api says that nothing is saved and it is not guarded`(): Unit =
        WorkerFixtures.runBounded {
            answers.add(StoredSetting.NothingSaved)

            val target = targetOf(setting.current())

            assertSame("whisper-server: the environment's service, unchanged", environment, target)
            assertFalse("whisper-server: the environment's address is not guarded", target.checked)
        }

    @Test
    fun `a saved service that is off is switched off and not the environment`(): Unit = WorkerFixtures.runBounded {
        answers.add(saved("http://a.example", enabled = false))

        assertSame(ServiceAnswer.SwitchedOff, setting.current())
        assertTrue(setting.isSwitchedOff())
    }

    @Test
    fun `without an answer the last known setting goes on`(): Unit = WorkerFixtures.runBounded {
        answers.addAll(listOf(saved("http://a.example", "key-of-a"), StoredSetting.NoAnswer))
        targetOf(setting.current())
        passSeconds(10)
        assertEquals("whisper-server: the last service goes on", "http://a.example", targetOf(setting.current()).baseUrl)

        answers.addAll(listOf(saved("http://a.example", enabled = false), StoredSetting.NoAnswer))
        passSeconds(10)
        assertSame(ServiceAnswer.SwitchedOff, setting.current())
        passSeconds(10)
        assertSame("whisper-server: switched off stays switched off", ServiceAnswer.SwitchedOff, setting.current())
        assertEquals("whisper-server: each look is a read", 4, reads)
    }

    @Test
    fun `without any answer since the start the setting is unknown and never the environment`(): Unit =
        WorkerFixtures.runBounded {
            repeat(3) {
                answers.add(StoredSetting.NoAnswer)
                assertSame(ServiceAnswer.Unknown, setting.current())
                passSeconds(10)
            }
            answers.add(StoredSetting.NoAnswer)
            assertFalse("whisper-server: unknown is not switched off", setting.isSwitchedOff())
        }

    @Test
    fun `one read serves ten seconds and the next one comes at ten`(): Unit = WorkerFixtures.runBounded {
        answers.add(saved("http://a.example"))
        repeat(3) { setting.current() }
        nowNanos += Duration.ofSeconds(10).toNanos() - 1
        setting.current()
        assertEquals("whisper-server: one read inside ten seconds", 1, reads)

        nowNanos += 1
        answers.add(saved("http://b.example"))
        assertEquals("http://b.example", targetOf(setting.current()).baseUrl)
        assertEquals("whisper-server: the second read at ten seconds", 2, reads)
    }

    @Test
    fun `a failed read is kept for ten seconds too`(): Unit = WorkerFixtures.runBounded {
        answers.add(StoredSetting.NoAnswer)
        repeat(3) { setting.current() }
        passSeconds(9)
        setting.current()
        assertEquals("whisper-server: a sync-api that hangs is not asked at each job", 1, reads)
    }

    @Test
    fun `fresh reads each time and the jobs use what it read`(): Unit = WorkerFixtures.runBounded {
        answers.addAll(listOf(saved("http://a.example"), saved("http://b.example"), saved("http://c.example")))
        setting.current()

        assertEquals("http://b.example", targetOf(setting.fresh()).baseUrl)
        assertEquals("http://c.example", targetOf(setting.fresh()).baseUrl)
        passSeconds(9)
        assertEquals("whisper-server: the answer of the check is kept", "http://c.example", targetOf(setting.current()).baseUrl)
        assertEquals(3, reads)
    }

    @Test
    fun `two callers at once make one read and get the same answer`(): Unit = WorkerFixtures.runBounded {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var slowReads = 0
        val slow = ServiceSetting(
            SettingReader {
                slowReads += 1
                entered.complete(Unit)
                release.await()
                saved("http://a.example")
            },
            environment,
        ) { nowNanos }

        val first = async { slow.current() }
        entered.await()
        val second = async { slow.current() }
        // The second caller runs up to the point where it waits for the first one.
        repeat(3) { yield() }
        release.complete(Unit)

        assertSame("whisper-server: both callers get the one answer", first.await(), second.await())
        assertEquals("whisper-server: one read for two callers", 1, slowReads)
    }

    @Test
    fun `the key of one service never stands beside the address of another`(): Unit = WorkerFixtures.runBounded {
        answers.addAll(listOf(saved("http://a.example", "key-of-a"), saved("http://b.example")))
        setting.current()

        val target = targetOf(setting.fresh())

        assertEquals("http://b.example", target.baseUrl)
        assertNull("whisper-server: b has no key", target.apiKey)
    }

    @Test
    fun `the text of a saved setting never holds the key`() {
        val withKey = saved("http://a.example", "key-of-a").toString()
        assertFalse("whisper-server: the key must not be printed: $withKey", withKey.contains("key-of-a"))
        assertTrue("whisper-server: the address is printed: $withKey", withKey.contains("http://a.example"))
        assertTrue(saved("http://a.example").toString().contains("apiKey=null"))
    }
}
