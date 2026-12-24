package dev.breaker.server.syncapi.settings

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * A row counts only with the mark of its own server and key. A release that does not know the mark writes the row
 * alone and keeps the stored key when none is given, whatever the address is; [writeWithoutMark] plays that release.
 */
internal class TranscriptionServiceStoreMarkTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var store: TranscriptionServiceStore

    @Before
    fun openStore() {
        temp = openTemp()
        store = TranscriptionServiceStore(temp.db)
    }

    private fun sql(text: String) {
        inTransaction<Int>(temp) { connection -> connection.createStatement().use { it.executeUpdate(text) } }
    }

    private fun longs(text: String): List<Long> =
        inTransaction<List<Long>>(temp) { connection -> TestDatabases.longs(connection, text) }

    private fun insertRowWithoutMark() = sql(
        "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) " +
            "VALUES (1, 'svc', 'http://b.example:8000', 'key-of-a', 1)",
    )

    private fun writeWithoutMark(baseUrl: String, apiKey: String?) {
        val key = if (apiKey == null) "NULL" else "'$apiKey'"
        sql(
            "INSERT INTO transcription_service (id, name, base_url, api_key, enabled) VALUES (1, 'svc', '$baseUrl', $key, 1) " +
                "ON CONFLICT(id) DO UPDATE SET name = excluded.name, base_url = excluded.base_url, enabled = excluded.enabled, " +
                "api_key = COALESCE(excluded.api_key, transcription_service.api_key)",
        )
    }

    private fun storedKeys(): List<String> =
        inTransaction<List<String>>(temp) { connection ->
            TestDatabases.strings(connection, "SELECT api_key FROM transcription_service WHERE api_key IS NOT NULL")
        }

    private fun read(): StoredTranscriptionService = checkNotNull(runBlocking { store.read() }) { "sync-api test: no row" }

    @Test
    fun `a saved row carries the mark of its server and key`() {
        runBlocking { store.write("svc", "http://a.example:8000/v1", true, "key-of-a") }
        assertEquals("sync-api: in use", true, read().inUse)
        assertEquals("sync-api: the key", "key-of-a", read().apiKey)
        assertEquals(
            "sync-api: the stored number",
            listOf(3604350748016209813L),
            longs("SELECT int_value FROM server_settings WHERE setting_key = 'transcription_service_in_use'"),
        )
    }

    @Test
    fun `a row without a mark does not count and its key is not handed out`() {
        insertRowWithoutMark()
        val row = read()
        assertEquals("sync-api: in use", false, row.inUse)
        assertNull("sync-api: the key", row.apiKey)
        assertEquals("sync-api: the address is readable for the page", "http://b.example:8000", row.baseUrl)
        assertFalse("sync-api: the key is in no text of the row", row.toString().contains("key-of-a"))
    }

    @Test
    fun `an address changed without the mark does not count and its key is not handed out`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        sql("UPDATE transcription_service SET base_url = 'http://b.example:8000' WHERE id = 1")
        assertEquals("sync-api: in use", false, read().inUse)
        assertNull("sync-api: the key", read().apiKey)
    }

    @Test
    fun `another path on the marked server counts and keeps its key`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        sql("UPDATE transcription_service SET base_url = 'HTTP://A.example:8000/v1' WHERE id = 1")
        assertEquals("sync-api: in use", true, read().inUse)
        assertEquals("sync-api: the key", "key-of-a", read().apiKey)
    }

    @Test
    fun `a mark that holds another number does not count`() {
        for (number in listOf("0", "1", "-1", "3604350748016209812", "4156438811978302910")) {
            runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
            sql("UPDATE server_settings SET int_value = $number WHERE setting_key = 'transcription_service_in_use'")
            assertEquals("sync-api: in use with $number", false, read().inUse)
            assertNull("sync-api: the key with $number", read().apiKey)
        }
    }

    @Test
    fun `the next save without a key drops the key of a row without a mark, also for the same address`() {
        insertRowWithoutMark()
        runBlocking { store.write("svc", "http://b.example:8000", true, null) }
        assertEquals("sync-api: in use", true, read().inUse)
        assertNull("sync-api: the key", read().apiKey)
        assertEquals(
            "sync-api: rows with a key",
            listOf(0L),
            longs("SELECT count(*) FROM transcription_service WHERE api_key IS NOT NULL"),
        )
    }

    @Test
    fun `the next save with a key takes that key`() {
        insertRowWithoutMark()
        runBlocking { store.write("svc", "http://b.example:8000", true, "key-of-b") }
        assertEquals("sync-api: in use", true, read().inUse)
        assertEquals("sync-api: the key", "key-of-b", read().apiKey)
    }

    @Test
    fun `the key of B that such a release leaves beside A does not count, and the next save drops it`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        writeWithoutMark("http://b.example:8000", "key-of-b")
        writeWithoutMark("http://a.example:8000", null)
        assertEquals("sync-api: control, the key of B stands beside A", listOf("key-of-b"), storedKeys())
        assertEquals("sync-api: in use", false, read().inUse)
        assertNull("sync-api: the key", read().apiKey)
        runBlocking { store.write("svc", "http://a.example:8000", true, null) }
        assertEquals("sync-api: in use after the save", true, read().inUse)
        assertEquals("sync-api: keys left", emptyList<String>(), storedKeys())
    }

    @Test
    fun `a key changed without the mark for the same server does not count until it is saved here`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        writeWithoutMark("http://a.example:8000", "key-two")
        assertEquals("sync-api: control, the stored key", listOf("key-two"), storedKeys())
        assertEquals("sync-api: in use", false, read().inUse)
        assertNull("sync-api: the key", read().apiKey)
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-two") }
        assertEquals("sync-api: in use after the save", true, read().inUse)
        assertEquals("sync-api: the key after the save", "key-two", read().apiKey)
    }

    @Test
    fun `a key added without the mark to a row that has none does not count`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, null) }
        assertEquals("sync-api: control, in use without a key", true, read().inUse)
        writeWithoutMark("http://a.example:8000", "key-two")
        assertEquals("sync-api: in use", false, read().inUse)
        assertNull("sync-api: the key", read().apiKey)
    }

    // The number is made of what is stored, so a save that keeps the key counts too, and so does the one after it.
    @Test
    fun `a save that keeps the key is in use, also twice`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        for (path in listOf("/v1", "/v2")) {
            runBlocking { store.write("svc", "http://a.example:8000$path", true, null) }
            assertEquals("sync-api: in use with $path", true, read().inUse)
            assertEquals("sync-api: the key with $path", "key-of-a", read().apiKey)
        }
    }

    @Test
    fun `clear removes a row without a mark`() {
        insertRowWithoutMark()
        runBlocking { store.clear() }
        assertNull(runBlocking { store.read() })
    }

    @Test
    fun `the row and its mark survive a new start`() {
        runBlocking { store.write("svc", "http://a.example:8000", true, "key-of-a") }
        val again = TranscriptionServiceStore(reopen(temp).db)
        val row = runBlocking { again.read() }
        assertEquals("sync-api: in use", true, row?.inUse)
        assertEquals("sync-api: the key", "key-of-a", row?.apiKey)
    }
}
