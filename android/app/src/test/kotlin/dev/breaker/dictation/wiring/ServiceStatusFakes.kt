package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.Clock
import dev.breaker.dictation.http.BytesReply
import dev.breaker.dictation.http.CallRequest
import dev.breaker.dictation.http.HttpTransport
import dev.breaker.dictation.http.StreamReply

/** A fake [ServiceStatusAsker]: a script of answers, and the count of the asks it served. */
internal class FakeAsker : ServiceStatusAsker {
    val answers = ArrayDeque<ServiceStatusAnswer>()
    var asks = 0
        private set

    /** When set, [ask] throws it after the ask is counted, the way a broken asker would. */
    var thrown: Throwable? = null

    override fun ask(): ServiceStatusAnswer {
        asks++
        thrown?.let { throw it }
        return answers.removeFirstOrNull() ?: ServiceStatusAnswer.Failed
    }
}

/** A fake [HttpTransport]: it records every request and answers with a canned reply or a throw. No network. */
internal class FakeStatusTransport : HttpTransport {
    val requests = mutableListOf<CallRequest>()
    var reply: BytesReply = BytesReply(200, ByteArray(0))
    var failure: Exception? = null

    override fun send(request: CallRequest): BytesReply {
        requests.add(request)
        val thrown = failure
        if (thrown != null) throw thrown
        return reply
    }

    override fun open(request: CallRequest): StreamReply =
        throw UnsupportedOperationException("open is not used by the status probe")
}

/**
 * The core clock over the fake post's own clock, so a test advances the two-hour rule by hand: the
 * schedule reads the time and the queue from the same source, as it does from one looper in the app.
 */
internal fun statusClock(post: FakeDelayedPost): Clock = Clock { post.now }

/** A background that only queues: each block runs when the test calls [runAll]. */
internal class StatusQueuedBackground : Background {
    val queue: ArrayDeque<() -> Unit> = ArrayDeque()

    /** When set, [submit] throws it and queues nothing, the way a background that cannot start a thread would. */
    var refusal: RuntimeException? = null

    override fun submit(block: () -> Unit) {
        refusal?.let { throw it }
        queue.addLast(block)
    }

    fun runAll() {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }
}

/** A main post that only queues: each block runs when the test calls [runAll]. */
internal class StatusQueuedMain : MainPost {
    val queue: ArrayDeque<() -> Unit> = ArrayDeque()

    override fun post(block: () -> Unit) {
        queue.addLast(block)
    }

    fun runAll() {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }
}

/** A main post that runs each block at once, for the tests that need the answer in the same call. */
internal object StatusInlineMain : MainPost {
    override fun post(block: () -> Unit) {
        block()
    }
}
