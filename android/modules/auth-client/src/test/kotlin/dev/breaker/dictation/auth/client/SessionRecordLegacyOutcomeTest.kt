package dev.breaker.dictation.auth.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The record codec's answer for a legacy six-member record and for the session seven-member
 * record. A legacy record never yields a session; a seven-member record decodes to one that
 * carries its account id. Five and eight members, a foreign six-member shape, and hostile
 * account_id values are all refused.
 */
class SessionRecordLegacyOutcomeTest {

    private val server = "https://h.example"

    /** The six legacy member names with valid values, in the order [SessionRecord.encode] writes. */
    private val six =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"scopes\":[\"transcribe\"],\"server\":\"$server\"}"

    /** The [six] record with an account_id member appended; [idText] is the raw JSON value. */
    private fun seven(idText: String): String = six.dropLast(1) + ",\"account_id\":" + idText + "}"

    /** Five members: the six with scopes removed. */
    private val five =
        "{\"user_id\":\"u-1\",\"username\":\"alice\",\"token\":\"tok\",\"role\":\"user\"," +
            "\"server\":\"$server\"}"

    /** Eight members: the six plus account_id and one extra key. */
    private val eight = seven("7").dropLast(1) + ",\"extra\":\"x\"}"

    /** Six members where a foreign name (host) stands in for server. */
    private val foreignSix = six.replace("\"server\":", "\"host\":")

    @Test
    fun `a legacy six-member record never yields a session`() {
        assertNull("a legacy record must not yield a session", SessionRecord.decode(six))
    }

    @Test
    fun `a seven-member record decodes to a session`() {
        val stored = SessionRecord.decode(seven("7"))
        assertNotNull("a seven-member record must decode", stored)
    }

    @Test
    fun `a five-member record is refused`() {
        assertNull("five members must be refused", SessionRecord.decode(five))
    }

    @Test
    fun `an eight-member record is refused`() {
        assertNull("eight members must be refused", SessionRecord.decode(eight))
    }

    @Test
    fun `a foreign six-member shape is refused`() {
        assertNull("a foreign six-member shape must be refused", SessionRecord.decode(foreignSix))
    }

    @Test
    fun `hostile seven-member account_id values are refused`() {
        for (bad in listOf("\"7\"", "0", "9223372036854775808", "07", "7.5")) {
            assertNull("account_id " + bad, SessionRecord.decode(seven(bad)))
        }
    }

    @Test
    fun `a duplicate account_id is refused`() {
        val text = six.dropLast(1) + ",\"account_id\":7,\"account_id\":8}"
        assertNull("a duplicate account_id must be refused", SessionRecord.decode(text))
    }

    @Test
    fun `decodeOutcome reports legacy for a valid six-member record`() {
        assertSame("a valid six-member record is legacy", DecodedRecord.Legacy, SessionRecord.decodeOutcome(six))
    }

    @Test
    fun `decodeOutcome reports a session carrying the account id for a seven-member record`() {
        val outcome = SessionRecord.decodeOutcome(seven("7"))
        val session = outcome as? DecodedRecord.Session
        assertNotNull("a seven-member record must be a session", session)
        assertEquals("the session carries the account id", 7L, session!!.stored.session.accountId)
    }

    @Test
    fun `decodeOutcome is null for a foreign six-member shape`() {
        assertNull("a foreign six-member shape is not legacy", SessionRecord.decodeOutcome(foreignSix))
    }

    @Test
    fun `decodeOutcome is null for five and eight members`() {
        assertNull("five members are not legacy", SessionRecord.decodeOutcome(five))
        assertNull("eight members are not legacy", SessionRecord.decodeOutcome(eight))
    }

    @Test
    fun `a six-member record with a refused value is null and not legacy`() {
        val corrupt = listOf(
            six.replace("\"role\":\"user\"", "\"role\":\"root\""),
            six.replace("\"token\":\"tok\"", "\"token\":5"),
            six.replace("\"scopes\":[\"transcribe\"]", "\"scopes\":\"transcribe\""),
            six.replace("\"scopes\":[\"transcribe\"]", "\"scopes\":[\"transcribe\",\"transcribe\"]"),
            six.replace("\"server\":\"$server\"", "\"server\":\"\""),
        )
        for (record in corrupt) {
            assertNull("a corrupt six-member record must be null, not legacy", SessionRecord.decodeOutcome(record))
        }
    }
}