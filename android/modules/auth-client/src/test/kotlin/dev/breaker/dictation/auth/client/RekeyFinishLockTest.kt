package dev.breaker.dictation.auth.client

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The finish converts without the service lock, and drops nothing when the store changed meanwhile. */
class RekeyFinishLockTest {
    private fun holding(): KeepingWiring {
        val w = KeepingWiring()
        w.vault.seedHolding(2, OLD_DATA_KEY, 1)
        return w
    }

    @Test
    fun `another thread reads the session while the converter runs`() {
        val w = holding()
        val read = CountDownLatch(1)
        val seen = AtomicReference<AddressedSession?>()
        var readInTime = false
        val reader = Thread {
            seen.set(w.service.currentAddressedSession())
            read.countDown()
        }
        reader.isDaemon = true
        w.converter.onRun = {
            reader.start()
            readInTime = read.await(5, TimeUnit.SECONDS)
        }
        assertEquals(RekeyFinish.DROPPED, w.service.finishUnfinishedRekey())
        reader.join(5000)
        assertTrue("the session read waited for the converter", readInTime)
        assertNotNull(seen.get())
    }

    @Test
    fun `keys wiped during the conversion stay wiped`() {
        val w = holding()
        w.converter.onRun = { w.vault.wipeAll() }
        assertEquals(RekeyFinish.WAITING, w.service.finishUnfinishedRekey())
        assertNull(w.vault.readKeys())
        assertEquals(0, w.vault.slots.size)
    }

    @Test
    fun `keys of a newer version stored during the conversion are left alone`() {
        val w = holding()
        val later = keyPattern(32, 0x55)
        w.converter.onRun = { w.vault.seedHolding(3, later, 2) }
        assertEquals(RekeyFinish.WAITING, w.service.finishUnfinishedRekey())
        val stored = w.vault.readKeys()!!
        assertEquals(3, stored.keyVersion)
        assertEquals(2, stored.previousKeyVersion)
        assertArrayEquals(later, stored.previousDek!!.bytes)
        assertEquals(0, w.vault.slots.size)
    }

    @Test
    fun `other keys at the same versions stored during the conversion are left alone`() {
        val w = holding()
        val others = keyPattern(32, 0x66)
        w.converter.onRun = { w.vault.seedHolding(2, others, 1, keyPattern(32, 0x77)) }
        assertEquals(RekeyFinish.WAITING, w.service.finishUnfinishedRekey())
        assertArrayEquals(others, w.vault.readKeys()!!.previousDek!!.bytes)
        assertEquals(0, w.vault.slots.size)
    }
}
