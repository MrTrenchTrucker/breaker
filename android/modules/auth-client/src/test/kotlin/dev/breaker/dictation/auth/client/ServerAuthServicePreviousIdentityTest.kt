package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * previousIdentity() reads the stored record through decodeOutcome and says whose identity the
 * phone holds: a known account id, an unknown previous account, or none. A legacy or corrupt
 * record is Unknown -- a previous account existed and we cannot say which -- never None and never
 * a guessed id. This read is the production caller of decodeOutcome on the startup path.
 */
class ServerAuthServicePreviousIdentityTest {

    private val server = BASE_URL

    /** The six legacy member names with valid values, in the order SessionRecord.encode writes. */
    private val six =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$server\"}"

    /** The six record with an account_id member appended; idText is the raw JSON value. */
    private fun seven(idText: String): String = six.dropLast(1) + ",\"account_id\":" + idText + "}"

    private fun identityOf(record: String?): PreviousIdentity {
        val rig = Rig()
        rig.vault.stored = record
        return rig.service().previousIdentity()
    }

    @Test
    fun `a seven-member record gives the known account id`() {
        val identity = identityOf(seven("7"))
        val known = identity as? PreviousIdentity.Known
        assertNotNull("a seven-member record must give a known identity", known)
        assertEquals("the known identity carries the account id", 7L, known!!.accountId)
    }

    @Test
    fun `a legacy six-member record is an unknown previous identity`() {
        assertSame("a legacy record is unknown, not none", PreviousIdentity.Unknown, identityOf(six))
    }

    @Test
    fun `a six-member record with a refused value is an unknown previous identity`() {
        val corrupt = six.replace("\"role\":\"user\"", "\"role\":\"root\"")
        assertSame("a corrupt record is unknown, not none", PreviousIdentity.Unknown, identityOf(corrupt))
    }

    @Test
    fun `garbage text is an unknown previous identity`() {
        assertSame("garbage text is unknown, not none", PreviousIdentity.Unknown, identityOf("not a record"))
    }

    @Test
    fun `no record gives no previous identity`() {
        assertSame("no record is none", PreviousIdentity.None, identityOf(null))
    }
}