package dev.breaker.dictation.wiring

import dev.breaker.dictation.BreakerCompositionRoot
import dev.breaker.dictation.auth.client.AddressedSession
import dev.breaker.dictation.core.model.AccountKeys
import dev.breaker.dictation.core.model.BoxPrivateKey
import dev.breaker.dictation.core.model.DataEncryptionKey
import dev.breaker.dictation.core.model.PreviousKeySlot
import dev.breaker.dictation.core.model.SealedSignInPackage
import dev.breaker.dictation.core.model.SignInPrivateKey
import dev.breaker.dictation.core.model.StoredAccountKeys
import dev.breaker.dictation.core.port.CredentialVault
import dev.breaker.dictation.core.port.CryptoService
import dev.breaker.dictation.crypto.AccountKeyServiceImpl
import dev.breaker.dictation.crypto.RecordKeysImpl
import dev.breaker.dictation.sync.RekeyPassCounts
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Another person signs in while a finish runs, by password or by the website hand-off, over the same real parts
 * as [RekeyWithRealPartsTest].
 */
class RekeySecondPersonTest : RekeyRealPartsFixture() {
    private val cyd = FakeAccount("cyd", 11L, "cyds", 2).also { server.add(it) }

    /** The real crypto service, with a sign-in package that opens to a new key set. */
    private class HandedCrypto(private val real: CryptoService = defaultCryptoService()) : CryptoService by real {
        override fun openSignInPackage(
            sealedPackage: SealedSignInPackage,
            signInPrivateKey: SignInPrivateKey,
        ): AccountKeys {
            val service = AccountKeyServiceImpl()
            return AccountKeys(service.generateDataKey(), service.generateBoxKeyPair().privateKey)
        }
    }

    /** A key store that holds one data key at one key version, to open rows with. */
    private class OneKeyVault(
        private val key: ByteArray,
        private val box: ByteArray,
        private val version: Int,
    ) : CredentialVault {
        override fun readKeys(): StoredAccountKeys =
            StoredAccountKeys(AccountKeys(DataEncryptionKey(key), BoxPrivateKey(box)), version)

        override fun saveKeys(keys: AccountKeys, keyVersion: Int, previous: PreviousKeySlot): Unit =
            throw UnsupportedOperationException("this store is read only")

        override fun wipeAll(): Unit = throw UnsupportedOperationException("this store is read only")
    }

    /** Every row of ada opens with the current or the previous key of [held], at the version of the row. */
    private fun assertEveryRowOpensWithOneOf(held: StoredAccountKeys) {
        val box = held.keys.boxPrivateKey.copyBytes()
        val current = OneKeyVault(held.keys.dek.bytes, box, held.keyVersion)
        val previous = OneKeyVault(held.previousDek!!.bytes, box, held.previousKeyVersion!!)
        for ((clientId, row) in ada.rows) {
            val vault = if (row.keyVersion == held.keyVersion) current else previous
            val opened = RecordKeysImpl(AccountKeyServiceImpl(), vault).open(clientId, row.keyVersion, row.encrypted)
            assertArrayEquals("wiring: a row of ada opens with a key of ada", text(clientId), opened)
        }
    }

    private fun handOff(built: BreakerCompositionRoot) {
        val link = "breaker://handoff?code=" + "c".repeat(43)
        built.handoffReturnFlow.handle(HandoffIntentRule.ACTION_VIEW, link)
    }

    @Test
    fun `another person at the same key version signs in between two rows while the first token lives`() {
        val built = signedInWithRows()
        change(built, "first", "second")
        val adaKeys = built.credentialVault.readKeys()!!
        server.honourLogout = false
        var secondKeys: StoredAccountKeys? = null
        server.afterUpload = {
            if (it == 1) {
                built.authService.login("cyd", "cyds".toCharArray())
                secondKeys = built.credentialVault.readKeys()
            }
        }

        built.rekey.finish()

        assertEquals("wiring: both hold the same key version", adaKeys.keyVersion, secondKeys?.keyVersion)
        assertEquals("wiring: no further row is written", listOf(1, 1, 2), versions().sorted())
        assertEveryRowOpensWithOneOf(adaKeys)
    }

    @Test
    fun `a hand-off of another person between two rows writes no further row`() {
        val built = signedInWithRows(crypto = { HandedCrypto() })
        change(built, "first", "second")
        val adaKeys = built.credentialVault.readKeys()!!
        server.handoffAccount = cyd
        server.afterUpload = {
            if (it == 1) {
                built.signInHolder.begin()
                handOff(built)
            }
        }

        built.rekey.finish()

        assertTrue(
            "wiring: the hand-off signed the second person in",
            auth(built).currentSession()?.token.orEmpty().startsWith("token-cyd-"),
        )
        assertEquals("wiring: no further row is written", listOf(1, 1, 2), versions().sorted())
        assertEveryRowOpensWithOneOf(adaKeys)
    }

    @Test
    fun `the hand-off of the root stores nothing while the service lock is held`() {
        val built = root { HandedCrypto() }
        val service = auth(built)
        server.handoffAccount = cyd
        built.signInHolder.begin()
        val done = CountDownLatch(1)
        val second = Thread {
            handOff(built)
            done.countDown()
        }
        second.isDaemon = true
        var storedUnderTheLock: StoredAccountKeys? = null
        service.runExclusively {
            second.start()
            // The bounded wait gives a hand-off that ignores the lock the time to store its keys.
            done.await(1, TimeUnit.SECONDS)
            storedUnderTheLock = built.credentialVault.readKeys()
        }
        second.join(5000)

        assertNull("wiring: no key is stored while the lock is held", storedUnderTheLock)
        assertNotNull("wiring: the keys are stored after the lock is free", built.credentialVault.readKeys())
    }

    @Test
    fun `no pass is built when the address of the session changes while the keys are read`() {
        val built = signedInWithRows()
        val session = built.addressedSession()!!
        fun passOver(second: AddressedSession): (() -> RekeyPassCounts?)? {
            val reads = listOf(session, second).iterator()
            return resealPass({ reads.next() }, built.credentialVault, { "https://example.test" }, server) { false }
        }
        assertNotNull("wiring: the same session twice gives a pass", passOver(session))
        assertNull("wiring: the token is the same, the address is not", passOver(AddressedSession("https://other.test", session.session)))
    }
}
