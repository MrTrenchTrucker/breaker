package dev.breaker.dictation.wiring

import dev.breaker.dictation.core.port.SettingsStore
import dev.breaker.dictation.ui.acceptServerAddress
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The asset in which a server puts its own phone address into the app it serves. */
private const val SERVER_ADDRESS_ASSET: String = "server_address.txt"

/** The marker of a finished seed, in the app's files folder. Its presence is the whole fact; it holds no text. */
private const val SERVER_SEED_MARK: String = "server-address-seeded"

/** The longest address asset accepted, in bytes. */
private const val MAX_ASSET_BYTES: Int = 256

/** The seed as the app runs it at every start: [open] opens an asset by name, and the marker stands in [filesDir]. */
internal fun seedServerAddressAtStart(open: (String) -> InputStream, settings: SettingsStore, filesDir: File) =
    seedServerAddress({ name -> readServerAddressAsset { open(name) } }, settings, File(filesDir, SERVER_SEED_MARK))

/**
 * Saves the address the app's own server put into it, once, so that a new phone needs no address step.
 *
 * A saved address always wins. The question is [dev.breaker.dictation.core.model.AppSettings.serverAddressList],
 * because a phone with one saved address keeps it outside the list field. [done] is written after the address is
 * saved, or when the phone has one already: from then on the user decides, and an address the user deletes stays
 * deleted. Without a usable asset [done] is not written, so a later app that carries an address can still seed it.
 *
 * It never throws: settings that cannot be read or written must not stop the app from starting.
 */
internal fun seedServerAddress(assets: (String) -> ByteArray?, settings: SettingsStore, done: File) {
    try {
        if (done.exists()) return
        val held = settings.load()
        if (held.serverAddressList().isEmpty()) {
            val address = carriedAddress(assets) ?: return
            settings.save(held.copy(serverUrl = address, serverAddresses = emptyList()))
        }
        done.createNewFile()
    } catch (e: Exception) {
        // No marker: the next start tries again.
    }
}

/** The usable address in the asset, or null when there is no asset, it is too long or the address rule refuses it. */
private fun carriedAddress(assets: (String) -> ByteArray?): String? {
    val bytes = assets(SERVER_ADDRESS_ASSET) ?: return null
    if (bytes.size > MAX_ASSET_BYTES) return null
    // A byte that is not UTF-8 turns into the replacement character, which the address rule refuses.
    return acceptServerAddress(bytes.toString(Charsets.UTF_8))
}

/**
 * The bytes of the asset [open] opens, or null when it is not there. It stops one byte past the longest asset
 * accepted, which is enough to refuse a longer one, and closes the stream.
 */
internal fun readServerAddressAsset(open: () -> InputStream): ByteArray? =
    try {
        open().use { stream ->
            val buffer = ByteArray(MAX_ASSET_BYTES + 1)
            var filled = 0
            while (filled < buffer.size) {
                val count = stream.read(buffer, filled, buffer.size - filled)
                if (count < 0) break
                filled += count
            }
            buffer.copyOf(filled)
        }
    } catch (e: IOException) {
        null
    }
