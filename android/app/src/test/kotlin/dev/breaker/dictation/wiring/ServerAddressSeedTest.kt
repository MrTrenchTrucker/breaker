package dev.breaker.dictation.wiring

import dev.breaker.dictation.FileCredentialRefHolder
import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.model.ThemeMode
import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.settings.SettingsFileStore
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The address a server puts into the app it serves: saved once on a phone that has none, never over an address
 * the phone has, and never again after the user deletes it. Every test starts the app the way the application
 * class does, over a real files folder.
 */
internal class ServerAddressSeedTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val carried = "http://breaker.example:8080"
    private val saved = "https://box.example"

    /** Settings in memory that count their saves and can fail the way a damaged file or a full disk does. */
    private class MemoryStore(var current: AppSettings = AppSettings()) : SettingsStore {
        var saves = 0
        var unreadable = false
        var full = false
        var onSave: () -> Unit = {}

        override fun load(): AppSettings = if (unreadable) throw IOException("unreadable settings") else current

        override fun save(settings: AppSettings) {
            onSave()
            if (full) throw IOException("no space")
            saves += 1
            current = settings
        }
    }

    /** The marker by the name it has on every phone: another name would seed all of them again. */
    private val mark: File get() = File(tmp.root, "server-address-seeded")

    /** The app's settings as a new process reads them. */
    private fun fileStore() =
        SettingsFileStore(File(tmp.root, "settings.properties"), FileCredentialRefHolder(File(tmp.root, "credential-ref")))

    /** One start of an app whose address asset holds [asset], or of an app without that asset. */
    private fun start(settings: SettingsStore, asset: ByteArray?) = seedServerAddressAtStart(
        { name -> if (asset != null && name == "server_address.txt") ByteArrayInputStream(asset) else throw FileNotFoundException(name) },
        settings,
        tmp.root,
    )

    private fun start(settings: SettingsStore, asset: String) = start(settings, asset.toByteArray())

    /** Nothing was saved and no marker stands, so a later start can still seed. */
    private fun assertNotSeeded(label: String, store: MemoryStore) {
        assertEquals("app: $label changed the settings", 0, store.saves)
        assertFalse("app: $label wrote the marker", mark.exists())
    }

    @Test
    fun `a new phone gets the carried address and keeps its other settings`() {
        val store = MemoryStore(AppSettings(themeMode = ThemeMode.DARK))
        start(store, "  $carried\n")
        assertEquals("app: the carried address", AppSettings(themeMode = ThemeMode.DARK, serverUrl = carried), store.current)
        assertTrue("app: the marker is missing after the seed", mark.isFile)
    }

    @Test
    fun `the seeded address is read back as the one saved address`() {
        start(fileStore(), carried)
        assertEquals("app: the seeded address after a restart", listOf(carried), fileStore().load().serverAddressList())
    }

    @Test
    fun `a phone with one saved address keeps it`() {
        fileStore().save(AppSettings(serverUrl = saved))
        assertTrue("app: one saved address must leave the list field empty, or this test proves nothing", fileStore().load().serverAddresses.isEmpty())
        start(fileStore(), carried)
        assertEquals("app: the one saved address was replaced", listOf(saved), fileStore().load().serverAddressList())
    }

    @Test
    fun `a phone with several saved addresses keeps them in order`() {
        val held = AppSettings(serverUrl = saved, serverAddresses = listOf(saved, "https://second.example"))
        val store = MemoryStore(held)
        start(store, carried)
        assertEquals("app: the saved addresses were changed", held, store.current)
        assertEquals("app: a phone that has addresses was written to", 0, store.saves)
    }

    @Test
    fun `a second start saves nothing`() {
        val store = MemoryStore()
        start(store, carried)
        start(store, "https://moved.example")
        assertEquals("app: the address after the second start", carried, store.current.serverUrl)
        assertEquals("app: the number of saves", 1, store.saves)
    }

    @Test
    fun `a seeded address the user deletes stays deleted at the next start`() {
        val store = MemoryStore()
        start(store, carried)
        store.current = AppSettings()
        start(store, carried)
        assertEquals("app: the deleted address came back", AppSettings(), store.current)
    }

    @Test
    fun `a typed address the user deletes is not replaced at the next start`() {
        val store = MemoryStore(AppSettings(serverUrl = saved))
        start(store, carried)
        assertTrue("app: a phone that has an address must get the marker", mark.isFile)
        store.current = AppSettings()
        start(store, carried)
        assertEquals("app: the deleted address was replaced", AppSettings(), store.current)
    }

    @Test
    fun `an app without the asset changes nothing, and a later app with it seeds`() {
        val store = MemoryStore()
        start(store, null)
        assertNotSeeded("an app without the asset", store)
        start(store, carried)
        assertEquals("app: the later app did not seed", carried, store.current.serverUrl)
    }

    @Test
    fun `an asset that is no address changes nothing, and a later app with one seeds`() {
        val store = MemoryStore()
        for (refused in listOf("", " \n\t", "breaker.example", "ftp://breaker.example", "$carried $carried", "http://user@breaker.example")) {
            start(store, refused)
            assertNotSeeded("the asset '$refused'", store)
        }
        start(store, carried)
        assertEquals("app: the later app did not seed", carried, store.current.serverUrl)
    }

    @Test
    fun `an asset that is not UTF-8 changes nothing`() {
        val store = MemoryStore()
        for (odd in listOf(0xA0, 0xE9, 0xFF)) {
            start(store, carried.toByteArray() + odd.toByte())
            assertNotSeeded("an asset that ends in the byte $odd", store)
        }
    }

    @Test
    fun `an asset of 256 bytes is taken and one of 257 bytes is not`() {
        val longest = "http://" + "a".repeat(249)
        val store = MemoryStore()
        start(store, longest + "a")
        assertNotSeeded("an asset of 257 bytes", store)
        start(store, longest)
        assertEquals("app: an asset of 256 bytes was refused", longest, store.current.serverUrl)
    }

    @Test
    fun `the marker is written after the address is saved`() {
        val store = MemoryStore()
        var markedAtSave: Boolean? = null
        store.onSave = { markedAtSave = mark.exists() }
        start(store, carried)
        assertEquals("app: the marker stood before the address was saved", false, markedAtSave)
    }

    @Test
    fun `settings that cannot be read or saved stop nothing, and the next start seeds`() {
        val store = MemoryStore()
        store.unreadable = true
        start(store, carried)
        assertNotSeeded("a start over unreadable settings", store)
        store.unreadable = false
        store.full = true
        start(store, carried)
        assertNotSeeded("a start over a full disk", store)
        store.full = false
        start(store, carried)
        assertEquals("app: the next start did not seed", carried, store.current.serverUrl)
    }

    /** A stream that hands out one byte at a time and says how far it was read and whether it was closed. */
    private class SlowStream(private val bytes: ByteArray) : InputStream() {
        var given = 0
        var closed = false

        override fun read(): Int = if (given < bytes.size) bytes[given++].toInt() and 0xFF else -1

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            val next = read()
            if (next < 0) return -1
            target[offset] = next.toByte()
            return 1
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `the reader joins short reads, stops one byte past the cap and closes the stream`() {
        val short = SlowStream(carried.toByteArray())
        assertArrayEquals("app: a short asset", carried.toByteArray(), readServerAddressAsset { short })
        assertTrue("app: the stream of a short asset was left open", short.closed)
        val long = SlowStream(ByteArray(1_000) { 'a'.code.toByte() })
        assertEquals("app: the bytes kept of a long asset", 257, readServerAddressAsset { long }?.size)
        assertEquals("app: the bytes read of a long asset", 257, long.given)
        assertTrue("app: the stream of a long asset was left open", long.closed)
        assertNull("app: an asset that is not there", readServerAddressAsset { throw FileNotFoundException("none") })
    }
}
