package dev.breaker.dictation.settings

import dev.breaker.dictation.core.model.AppSettings
import dev.breaker.dictation.core.port.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SettingsStore.recordNoticesShown] writes the two account notice dates and nothing else.
 *
 * The two dates say which account notices this device has already shown. The promise is the
 * one [SettingsStore.recordServerLastGood] makes: the write changes only its own two fields,
 * survives a reload, writes nothing when both values are already stored, and reads and writes
 * under the lock a full save takes.
 */
class SettingsNoticesShownTest : SettingsFileStoreTestBase() {

    private val resetKey = "account_reset_shown_millis"
    private val credentialsKey = "credentials_changed_shown_millis"

    @Test
    fun `recording both notice dates changes only those two fields and a reload returns them`() {
        val file = newFile()
        val saved = validSettings().copy(
            serverAddresses = listOf("https://box.local", "https://road.local"),
            serverLastGood = "https://road.local",
            apiKeyRef = "REFNOTICES",
            wakeListening = true,
            serverWaitSeconds = 20,
        )
        store(file, FakeKeystore().apply { setActiveRef("REFNOTICES") }).save(saved)

        store(file, FakeKeystore().apply { setActiveRef("REFNOTICES") })
            .recordNoticesShown(1_700_000_000_111L, 1_700_000_000_222L)

        val reloaded = store(file, FakeKeystore().apply { setActiveRef("REFNOTICES") }).load()
        assertEquals(
            "only the two notice dates differ from the saved settings",
            saved.copy(accountResetShownMillis = 1_700_000_000_111L, keysChangedShownMillis = 1_700_000_000_222L),
            reloaded,
        )
        assertEquals("the file carries the account reset date", "1700000000111", propertyOf(file, resetKey))
        assertEquals("the file carries the credentials date", "1700000000222", propertyOf(file, credentialsKey))
    }

    @Test
    fun `the codec writes both notice dates under their own keys and reads them back`() {
        val encoded = SettingsPropertiesCodec.encode(
            AppSettings(accountResetShownMillis = 111L, keysChangedShownMillis = 222L),
        )
        assertEquals("the reset date is written under its key", "111", encoded.getProperty(resetKey))
        assertEquals("the credentials date is written under its key", "222", encoded.getProperty(credentialsKey))

        val decoded = SettingsPropertiesCodec.decode(encoded)
        assertEquals("the reset date reads back", 111L, decoded.accountResetShownMillis)
        assertEquals("the credentials date reads back", 222L, decoded.keysChangedShownMillis)
    }

    @Test
    fun `a non-numeric reset date reads as 0 and the other keys survive`() {
        val file = fileWith(resetKey, "not-a-date")

        val loaded = store(file).load()

        assertEquals("a non-numeric reset date reads as 0", 0L, loaded.accountResetShownMillis)
        // The nine other keys fileWith wrote, each read back by name. The shared helper is not
        // used: it asserts eight checks, which holds only when its exceptKey is one of its own
        // nine keys, and this test's exceptKey is the reset key, which is not.
        val written = validSettings()
        assertEquals("mode survived", written.mode, loaded.mode)
        assertEquals("model_size survived", written.modelSize, loaded.modelSize)
        assertEquals("server_url survived", written.serverUrl, loaded.serverUrl)
        assertEquals("wake_gesture_mode survived", written.wakeGestureMode, loaded.wakeGestureMode)
        assertEquals("tile_position x survived", written.tilePosition.x, loaded.tilePosition.x, 0f)
        assertEquals("tile_position y survived", written.tilePosition.y, loaded.tilePosition.y, 0f)
        assertEquals("language survived", written.language, loaded.language)
        assertEquals("preload_model survived", written.preloadModel, loaded.preloadModel)
        assertEquals("formatting_enabled survived", written.formattingEnabled, loaded.formattingEnabled)
        assertEquals("theme_mode survived", written.themeMode, loaded.themeMode)
    }

    @Test
    fun `a negative credentials date reads as 0`() {
        val file = fileWith(credentialsKey, "-7")

        assertEquals("a negative credentials date reads as 0", 0L, store(file).load().keysChangedShownMillis)
    }

    @Test
    fun `recording the dates already stored writes nothing`() {
        val file = newFile()
        var writes = 0
        val counting = SettingsFileStore(
            file,
            FakeKeystore(),
            { target, properties -> writes += 1; AtomicFileReplace.write(target, properties) },
            AtomicFileReplace::move,
        )

        counting.recordNoticesShown(5L, 6L)
        assertEquals("the first record writes once", 1, writes)

        writes = 0
        counting.recordNoticesShown(5L, 6L)
        assertEquals("the same two dates are already stored and write nothing", 0, writes)
    }

    @Test
    fun `the read behind the notice write happens under the lock a save takes`() {
        val file = newFile()
        val heldWhenRead = mutableListOf<Boolean>()
        val keystore = object : Keystore {
            override fun setActiveRef(ref: String?) = Unit

            override fun activeRef(): String? {
                heldWhenRead += Thread.holdsLock(AtomicFileReplace.lock)
                return null
            }
        }

        store(file, keystore).recordNoticesShown(7L, 8L)

        assertTrue(
            "every read ran under the lock; reads seen: $heldWhenRead",
            heldWhenRead.isNotEmpty() && heldWhenRead.all { it },
        )
    }

    @Test
    fun `the port default writes both dates and changes no other field`() {
        val holder = MemoryStore(AppSettings(serverLastGood = "https://road.local", wakeListening = true))

        holder.recordNoticesShown(9L, 10L)

        assertEquals(
            AppSettings(
                serverLastGood = "https://road.local",
                wakeListening = true,
                accountResetShownMillis = 9L,
                keysChangedShownMillis = 10L,
            ),
            holder.current,
        )
    }

    @Test
    fun `a fresh install and a missing file show no notice date`() {
        assertEquals(0L, AppSettings().accountResetShownMillis)
        assertEquals(0L, AppSettings().keysChangedShownMillis)
        assertEquals(0L, store(newFile()).load().keysChangedShownMillis)
    }

    /** A store with no override, so the port's default method is the one under test. */
    private class MemoryStore(var current: AppSettings) : SettingsStore {
        override fun load(): AppSettings = current

        override fun save(settings: AppSettings) {
            current = settings
        }
    }
}
