package dev.breaker.dictation.updater

import dev.breaker.dictation.core.model.ReleaseInfo

/** One offered update as it is kept: the release and the version code its manifest carried. */
public data class HeldOffer(val release: ReleaseInfo, val versionCode: Long)

/**
 * The app's store of the one kept offer. The app supplies the store; this module only names it.
 *
 * [load] answers null when nothing is kept or when the kept text cannot be read. [save] replaces the offer
 * that is kept. Each of them may throw: the updater catches it and changes no check answer.
 */
public interface HeldOfferStore {
    /** The kept offer, or null. */
    fun load(): HeldOffer?

    /** Keeps [offer] in place of the one before it. */
    fun save(offer: HeldOffer)

    /** Drops the kept offer. */
    fun clear()
}

/** A [HeldOfferStore] in memory only: a new process starts with nothing kept. */
public class InMemoryHeldOffers : HeldOfferStore {
    @Volatile
    private var kept: HeldOffer? = null

    override fun load(): HeldOffer? = kept

    override fun save(offer: HeldOffer) {
        kept = offer
    }

    override fun clear() {
        kept = null
    }
}

/**
 * Joins the code slot of the install side ([codes]) and the app's [store] of the kept offer.
 *
 * A check that offers a release calls [offered], and a check that is up to date calls [withdrawn]. [held]
 * gives the kept release back, after a restart too, and hands its code to the install side. It skips no
 * install check: the address, the digest, the signature and the APK's own code are all checked at the
 * install, for a kept offer as for a fresh one.
 *
 * One lock covers every load, save and clear, so a read never drops an offer that a check is saving.
 *
 * [onDropped] is told when an up-to-date check drops the offer and when [held] finds the installed build
 * equal or newer, after the lock is given back. It is told when nothing is kept or when the store cannot
 * clear, too. An exception from it changes no answer.
 */
internal class OfferKeeper(
    private val codes: OfferedVersionCodes,
    private val store: HeldOfferStore,
    private val installedVersionCode: () -> Long,
    private val isOwnAddress: (String) -> Boolean,
    private val onDropped: () -> Unit,
) {
    private val lock = Any()

    /** Records the code of this offer and keeps the offer. A store that throws changes nothing else. */
    fun offered(release: ReleaseInfo, versionCode: Long) {
        synchronized(lock) {
            record(release, versionCode)
            try {
                store.save(HeldOffer(release, versionCode))
            } catch (_: Exception) {
                clearQuietly() // the offer before this one is replaced even when this one cannot be kept
            }
        }
    }

    /** Drops the kept offer: the server offers nothing newer than the installed build. */
    fun withdrawn() {
        synchronized(lock) { clearQuietly() }
        tellDropped()
    }

    /**
     * The kept release, or null. An offer that is not newer than the installed build is dropped. An offer
     * whose address is not the configured server's stays kept and is not answered. Blocks on the store and
     * never throws: a store, a package read or an address read that throws answers null.
     */
    fun held(): ReleaseInfo? {
        var installed = false
        val release: ReleaseInfo? = synchronized(lock) {
            try {
                val offer: HeldOffer? = store.load()
                installed = offer != null && !UpdateOrder.isNewer(installedVersionCode(), offer.versionCode)
                if (installed) clearQuietly()
                if (offer == null || installed) null else usable(offer)
            } catch (_: Exception) {
                null
            }
        }
        if (installed) tellDropped()
        return release
    }

    private fun usable(offer: HeldOffer): ReleaseInfo? {
        if (!isOwnAddress(offer.release.apkUrl)) return null
        record(offer.release, offer.versionCode)
        return offer.release
    }

    private fun record(release: ReleaseInfo, versionCode: Long) {
        codes.record(release.version, release.sha256, release.apkUrl, versionCode)
    }

    private fun clearQuietly() {
        try {
            store.clear()
        } catch (_: Exception) {
            // best effort: the check answer does not depend on the store
        }
    }

    private fun tellDropped() {
        try {
            onDropped()
        } catch (_: Exception) {
            // best effort: no answer depends on the callback
        }
    }
}
