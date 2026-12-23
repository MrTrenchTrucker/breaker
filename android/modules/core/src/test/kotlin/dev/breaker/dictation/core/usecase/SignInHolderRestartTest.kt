package dev.breaker.dictation.core.usecase

import dev.breaker.dictation.core.model.SignInAttempt
import dev.breaker.dictation.core.model.SignInPrivateKey
import dev.breaker.dictation.core.port.HandoffReceipt
import dev.breaker.dictation.core.port.HandoffReceiver
import dev.breaker.dictation.core.port.SignInStarter
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val HERE = "https://h.example"
private const val ELSEWHERE = "https://other.example"
private val RESTART_LINK: String = "breaker://handoff?code=" + "Q".repeat(43)

/** Makes a fresh attempt at each call; the public key bytes carry the number of the call. */
private class CountingStarter : SignInStarter {
    var calls: Int = 0
        private set

    override fun begin(): SignInAttempt {
        calls++
        return SignInAttempt(
            "A".repeat(43).toByteArray(Charsets.US_ASCII),
            SignInPrivateKey(ByteArray(32) { 9 }),
            ByteArray(32) { calls.toByte() },
            "C".repeat(43),
        )
    }
}

/** Keeps every attempt it is handed. */
private class KeepingReceiver : HandoffReceiver {
    val attempts: MutableList<SignInAttempt> = mutableListOf()

    override fun onHandoff(code: String, attempt: SignInAttempt): HandoffReceipt {
        attempts += attempt
        return HandoffReceipt.TAKEN
    }
}

/**
 * The rule of a second start: while an attempt waits, the same server address gets the same attempt, so a
 * page that is finished stays good. Another address, a cancel and a return each lead to a fresh attempt.
 * While a return is being finished there is no start and no cancel, so one sign-in is alive at a time.
 */
class SignInHolderRestartTest {
    private val starter = CountingStarter()
    private val holder = SignInHolder(starter)

    private fun startFor(server: String): SignInAttempt =
        checkNotNull(holder.startFor(server) { it }) { "the start must get an attempt" }

    @Test
    fun `a second start for the same server gives the waiting attempt unwiped`() {
        val first = startFor(HERE)
        val second = startFor(HERE)
        assertSame("the second start must give the waiting attempt", first, second)
        assertFalse("the second start must not wipe the waiting attempt", first.isWiped)
        assertEquals("the second start must not make an attempt", 1, starter.calls)
    }

    @Test
    fun `the page of the first start finishes after a second start and only one return is taken`() {
        val first = startFor(HERE)
        startFor(HERE)
        val receiver = KeepingReceiver()
        assertTrue("the first page's return must be handed on", holder.receive(RESTART_LINK, receiver) is HandoffOutcome.Handed)
        assertSame("the return must meet the secret of its page", first, receiver.attempts.single())
        assertSame("the second page's return must find no attempt", HandoffOutcome.NoAttempt, holder.receive(RESTART_LINK, receiver))
        assertEquals("the receiver must be called once", 1, receiver.attempts.size)
    }

    @Test
    fun `a start for another server wipes the waiting attempt and makes a fresh one`() {
        val first = startFor(HERE)
        val second = startFor(ELSEWHERE)
        assertNotSame("another server must not get the waiting attempt", first, second)
        assertTrue("the attempt for the first server must be wiped", first.isWiped)
        assertFalse("the fresh attempt must be alive", second.isWiped)
        assertSame("the fresh attempt must wait for its own server", second, startFor(ELSEWHERE))
    }

    @Test
    fun `a start after an abandon makes a fresh attempt`() {
        val first = startFor(HERE)
        holder.abandon()
        val second = startFor(HERE)
        assertTrue("the abandoned attempt must be wiped", first.isWiped)
        assertNotSame("an abandoned attempt must not come back", first, second)
        assertFalse("the fresh attempt must be alive", second.isWiped)
    }

    @Test
    fun `a start after a return makes a fresh attempt`() {
        val first = startFor(HERE)
        holder.receive(RESTART_LINK, KeepingReceiver())
        assertNotSame("a handed attempt must not be given again", first, startFor(HERE))
        assertEquals("the start after the return must make one", 2, starter.calls)
    }

    @Test
    fun `an attempt begun for no named server is not given to a start`() {
        startFor(HERE)
        val unnamed = holder.begin()
        assertNotSame("begin must forget the server of the attempt it replaced", unnamed, startFor(HERE))
        assertTrue("the replaced attempt must be wiped", unnamed.isWiped)
    }

    @Test
    fun `while a return is being finished a start and a cancel are refused`() {
        startFor(HERE)
        val receiver = object : HandoffReceiver {
            override fun onHandoff(code: String, attempt: SignInAttempt): HandoffReceipt {
                assertNull("a start must not get an attempt beside the one being finished", holder.startFor(HERE) { it })
                assertFalse("a cancel must say that it dropped nothing", holder.cancel())
                assertFalse("the attempt being finished must not be wiped", attempt.isWiped)
                return HandoffReceipt.TAKEN
            }
        }
        assertTrue("the return must be handed on", holder.receive(RESTART_LINK, receiver) is HandoffOutcome.Handed)
        assertEquals("the refused start must not make an attempt", 1, starter.calls)
        assertFalse("the refused start must leave the holder empty", holder.hasAttempt())
    }

    @Test
    fun `a start and a cancel work again after a return that is finished and after one that fails`() {
        startFor(HERE)
        holder.receive(RESTART_LINK, KeepingReceiver())
        startFor(HERE)
        val failing = object : HandoffReceiver {
            override fun onHandoff(code: String, attempt: SignInAttempt): HandoffReceipt = throw IllegalStateException("the receiver failed")
        }
        try {
            holder.receive(RESTART_LINK, failing)
            fail("the receiver exception must reach the caller")
        } catch (expected: IllegalStateException) {
            assertFalse("a failed return must leave the holder empty", holder.hasAttempt())
        }
        val next = startFor(HERE)
        assertTrue("a cancel must say that it dropped the waiting attempt", holder.cancel())
        assertTrue("a cancel must wipe the waiting attempt", next.isWiped)
    }

    @Test
    fun `a return waits while a start uses the attempt`() {
        val outcome = AtomicReference<HandoffOutcome?>(null)
        val returning = Thread { outcome.set(holder.receive(RESTART_LINK, KeepingReceiver())) }
        returning.isDaemon = true
        holder.startFor(HERE) {
            returning.start()
            returning.join(200)
            assertEquals("no return may take the attempt during its use", null, outcome.get())
        }
        returning.join(5_000)
        assertTrue("the return must be handed on after the use", outcome.get() is HandoffOutcome.Handed)
    }
}
