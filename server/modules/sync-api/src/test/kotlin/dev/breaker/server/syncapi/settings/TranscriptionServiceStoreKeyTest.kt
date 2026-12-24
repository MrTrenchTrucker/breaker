package dev.breaker.server.syncapi.settings

import dev.breaker.server.syncapi.db.TempDatabase
import dev.breaker.server.syncapi.db.TempDatabaseTest
import dev.breaker.server.syncapi.db.TestDatabases
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** A key stays with the server it is saved for, and [TranscriptionServiceStore.clear] takes the row away. */
internal class TranscriptionServiceStoreKeyTest : TempDatabaseTest() {

    private lateinit var temp: TempDatabase
    private lateinit var store: TranscriptionServiceStore

    @Before
    fun openStore() {
        temp = openTemp()
        store = TranscriptionServiceStore(temp.db)
    }

    /** The key read back after a save of [first] with a key and then a save of [second] without one. */
    private fun keyAfter(first: String, second: String): String? = runBlocking {
        store.write("svc", first, true, "key-of-first")
        store.write("svc", second, true, null)
        val row = store.read()
        assertEquals("sync-api: the second address is saved", second, row?.baseUrl)
        row?.apiKey
    }

    private fun count(sql: String): Long =
        inTransaction<Long>(temp) { connection -> TestDatabases.longs(connection, sql).single() }

    @Test
    fun `a new scheme drops the key`() {
        assertNull(keyAfter("http://host:8000", "https://host:8000"))
    }

    @Test
    fun `a new host drops the key`() {
        assertNull(keyAfter("http://a.example:8000", "http://b.example:8000"))
    }

    @Test
    fun `a new port drops the key`() {
        assertNull(keyAfter("http://host:8000", "http://host:8001"))
    }

    @Test
    fun `another path keeps the key`() {
        assertEquals("key-of-first", keyAfter("http://host:8000/v1", "http://host:8000/other"))
    }

    @Test
    fun `another letter case keeps the key`() {
        assertEquals("key-of-first", keyAfter("http://host:8000", "HTTP://Host:8000"))
    }

    @Test
    fun `a written default port keeps the key`() {
        assertEquals("key-of-first", keyAfter("https://host", "https://host:443"))
    }

    @Test
    fun `a dropped key leaves the table`() {
        keyAfter("http://a.example", "http://b.example")
        assertEquals("sync-api: rows with a key", 0L, count("SELECT count(*) FROM transcription_service WHERE api_key IS NOT NULL"))
    }

    @Test
    fun `a key that comes with a new server is saved`() {
        runBlocking {
            store.write("svc", "http://a.example", true, "key-of-a")
            store.write("svc", "http://b.example", true, "key-of-b")
        }
        assertEquals("key-of-b", runBlocking { store.read() }?.apiKey)
    }

    @Test
    fun `a dropped key does not come back with the first server`() {
        keyAfter("http://a.example", "http://b.example")
        runBlocking { store.write("svc", "http://a.example", true, null) }
        assertNull(runBlocking { store.read() }?.apiKey)
    }

    @Test
    fun `a refused save changes neither the address nor the key`() {
        runBlocking { store.write("svc", "http://a.example", true, "key-of-a") }
        TestDatabases.expectFailure<Exception>("a save with an empty name") {
            runBlocking { store.write("", "http://b.example", true, null) }
        }
        val row = runBlocking { store.read() }
        assertEquals("sync-api: address", "http://a.example", row?.baseUrl)
        assertEquals("sync-api: key", "key-of-a", row?.apiKey)
        assertEquals("sync-api: in use", true, row?.inUse)
    }

    @Test
    fun `clear removes the row and its mark`() {
        runBlocking { store.write("svc", "http://a.example", true, "key-of-a") }
        assertNotNull("sync-api: control, a row is there", runBlocking { store.read() })
        runBlocking { store.clear() }
        assertNull("sync-api: read after clear", runBlocking { store.read() })
        assertEquals("sync-api: rows", 0L, count("SELECT count(*) FROM transcription_service"))
        assertEquals(
            "sync-api: marks",
            0L,
            count("SELECT count(*) FROM server_settings WHERE setting_key = 'transcription_service_in_use'"),
        )
    }

    @Test
    fun `clear on an empty table does nothing and does not fail`() {
        runBlocking {
            store.clear()
            store.clear()
        }
        assertNull(runBlocking { store.read() })
    }

    @Test
    fun `clear leaves the other server settings`() {
        val settings = ServerSettingsStore(temp.db)
        runBlocking {
            settings.setRateLimitsEnabled(false)
            store.write("svc", "http://a.example", true, null)
            store.clear()
        }
        assertEquals("sync-api: the rate limit switch", false, runBlocking { settings.rateLimitsEnabled() })
    }

    @Test
    fun `a key does not come back after clear`() {
        runBlocking {
            store.write("svc", "http://a.example", true, "key-of-a")
            store.clear()
            store.write("svc", "http://a.example", true, null)
        }
        assertNull(runBlocking { store.read() }?.apiKey)
    }

    @Test
    fun `clear on a closed database throws`() {
        temp.db.close()
        TestDatabases.expectFailure<IllegalStateException>("clear on a closed database") {
            runBlocking { store.clear() }
        }
    }
}
