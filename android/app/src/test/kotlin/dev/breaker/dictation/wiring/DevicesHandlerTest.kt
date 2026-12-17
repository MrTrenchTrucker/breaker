package dev.breaker.dictation.wiring

import dev.breaker.dictation.auth.client.AuthFailure
import dev.breaker.dictation.auth.client.AuthFailureReason
import dev.breaker.dictation.auth.client.DeviceRow
import dev.breaker.dictation.ui.DeviceItem
import dev.breaker.dictation.ui.DevicesControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The devices handler over fake parts: a list source and sign-out calls that record each call, a control that records
 * each answer in order, a main post that records its own calls, and one single-thread background.
 */
class DevicesHandlerTest {

    private val kitchen = DeviceRow(id = 11L, name = "Kitchen tablet", lastSeenMs = 1_000L, current = false)
    private val phone = DeviceRow(id = 12L, name = null, lastSeenMs = 2_000L, current = true)

    /** A control that records each answer in order. */
    private class DevAnswerControl(private val events: MutableList<String>) : DevicesControl {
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

    /** The list call: records each call, then answers the rows it holds, or throws what it holds. */
    private class DevListSource(private val events: MutableList<String>) : DevicesSource {
        var rows: List<DeviceRow>? = emptyList()
        var throwing: RuntimeException? = null

        override fun devices(): List<DeviceRow>? {
            events += "list"
            throwing?.let { throw it }
            return rows
        }
    }

    /** The sign-out calls: each records its call, then answers the value it holds, or throws what it holds. */
    private class DevSignActions(private val events: MutableList<String>) {
        var one: Boolean? = true
        var oneThrow: RuntimeException? = null
        var others: Int? = 1
        var othersThrow: RuntimeException? = null
        val ids = mutableListOf<Long>()

        fun actions(): DevicesActions = DevicesActions(
            signOutDevice = { id ->
                ids += id
                events += "signOutDevice:$id"
                oneThrow?.let { throw it }
                one
            },
            signOutOthers = {
                events += "signOutOthers"
                othersThrow?.let { throw it }
                others
            },
        )
    }

    /** A main post that records its own call, then runs the block at once. */
    private class DevInlineMain(private val events: MutableList<String>) : MainPost {
        override fun post(block: () -> Unit) {
            events += "post"
            block()
        }
    }

    /** One single-thread executor as the background; records the thread that ran the block; returns after it ran. */
    private class DevWorkerBackground : Background {
        private val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "devices-test").apply { isDaemon = true } }

        @Volatile var runOn: Thread? = null

        override fun submit(block: () -> Unit) {
            val done = CountDownLatch(1)
            ex.execute {
                try {
                    runOn = Thread.currentThread()
                    block()
                } finally {
                    done.countDown()
                }
            }
            check(done.await(5_000, TimeUnit.MILLISECONDS)) { "the submitted block did not finish in 5 s" }
        }
    }

    /** The parts of one run: the events in order, the list source, the sign-out calls, the background and the handler. */
    private class DevRun(
        val events: MutableList<String>,
        val source: DevListSource,
        val sign: DevSignActions,
        val background: DevWorkerBackground,
        val handler: DevicesHandler,
    )

    private fun build(withControl: Boolean = true): DevRun {
        val events = mutableListOf<String>()
        val source = DevListSource(events)
        source.rows = listOf(kitchen, phone)
        val sign = DevSignActions(events)
        val background = DevWorkerBackground()
        val handler = DevicesHandler(source, sign.actions(), { millis -> "d$millis" }, DevInlineMain(events), background)
        if (withControl) handler.control = DevAnswerControl(events)
        return DevRun(events, source, sign, background, handler)
    }

    private val badCredentialsLine = "The username or password was not accepted."

    @Test
    fun `load lists the devices and shows them on the main side in the order given`() {
        val run = build()
        run.handler.load()

        assertEquals(listOf("list", "post", "showDevices:11,12"), run.events)
    }

    @Test
    fun `a null list answer is a failure with no line`() {
        val run = build()
        run.source.rows = null
        run.handler.load()

        assertEquals(listOf("list", "post", "failed:null"), run.events)
    }

    @Test
    fun `an AuthFailure on the list is a failure with its own sentence`() {
        val run = build()
        run.source.throwing = AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        run.handler.load()

        assertEquals(listOf("list", "post", "failed:$badCredentialsLine"), run.events)
    }

    @Test
    fun `any other exception on the list is a failure with no line`() {
        val run = build()
        run.source.throwing = IllegalStateException("source broke")
        run.handler.load()

        assertEquals(listOf("list", "post", "failed:null"), run.events)
    }

    @Test
    fun `a sign-out posts the done line and then lists the devices again`() {
        val run = build()
        run.source.rows = listOf(phone)
        run.handler.signOut(11L)

        assertEquals(listOf("signOutDevice:11", "post", "doneOne", "list", "post", "showDevices:12"), run.events)
    }

    @Test
    fun `a device already gone counts as done and the devices are listed again`() {
        val run = build()
        run.sign.one = false
        run.source.rows = listOf(phone)
        run.handler.signOut(11L)

        assertEquals(listOf("signOutDevice:11", "post", "doneOne", "list", "post", "showDevices:12"), run.events)
    }

    @Test
    fun `a sign-out that sent nothing is a failure with no line and the devices are not listed again`() {
        val run = build()
        run.sign.one = null
        run.handler.signOut(11L)

        assertEquals(listOf("signOutDevice:11", "post", "failed:null"), run.events)
    }

    @Test
    fun `a failed sign-out posts its own sentence and then lists the devices again`() {
        val run = build()
        run.source.rows = listOf(phone)
        run.sign.oneThrow = AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        run.handler.signOut(11L)

        assertEquals(
            listOf("signOutDevice:11", "post", "failed:$badCredentialsLine", "list", "post", "showDevices:12"),
            run.events,
        )
    }

    @Test
    fun `a sign-out that throws another exception posts failed with no line and then lists the devices again`() {
        val run = build()
        run.source.rows = listOf(phone)
        run.sign.oneThrow = IllegalStateException("sign-out broke")
        run.handler.signOut(11L)

        assertEquals(listOf("signOutDevice:11", "post", "failed:null", "list", "post", "showDevices:12"), run.events)
    }

    @Test
    fun `a sign-out is given the id of the row that was tapped`() {
        val run = build()
        run.handler.signOut(11L)

        assertEquals(listOf(11L), run.sign.ids)
    }

    @Test
    fun `signing out the other devices posts the done line for others and then lists again`() {
        val run = build()
        run.source.rows = listOf(phone)
        run.handler.signOutOthers()

        assertEquals(listOf("signOutOthers", "post", "doneOthers", "list", "post", "showDevices:12"), run.events)
    }

    @Test
    fun `signing out the other devices that sent nothing is a failure with no line and the devices are not listed again`() {
        val run = build()
        run.sign.others = null
        run.handler.signOutOthers()

        assertEquals(listOf("signOutOthers", "post", "failed:null"), run.events)
    }

    @Test
    fun `a failed sign-out of the other devices posts its own sentence and then lists the devices again`() {
        val run = build()
        run.source.rows = listOf(phone)
        run.sign.othersThrow = AuthFailure(AuthFailureReason.BAD_CREDENTIALS)
        run.handler.signOutOthers()

        assertEquals(
            listOf("signOutOthers", "post", "failed:$badCredentialsLine", "list", "post", "showDevices:12"),
            run.events,
        )
    }

    @Test
    fun `an answer with no control open is dropped and the devices are still listed`() {
        val run = build(withControl = false)
        run.handler.signOut(11L)

        assertEquals(listOf("signOutDevice:11", "post", "list", "post"), run.events)
    }

    @Test
    fun `the calls run off the calling thread`() {
        val run = build()
        run.handler.load()
        val ran = run.background.runOn

        assertTrue("the background must have run the list call", ran != null)
        assertNotEquals(Thread.currentThread(), ran)
    }
}
