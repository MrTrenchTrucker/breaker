package dev.breaker.dictation.updater

/** The app's offer store as a test sees it: one kept offer, and each call can be told to throw. */
internal class FakeHeldOffers(var kept: HeldOffer? = null) : HeldOfferStore {
    var failLoad = false
    var failSave = false
    var failClear = false

    override fun load(): HeldOffer? {
        if (failLoad) throw IllegalStateException("the store cannot read")
        return kept
    }

    override fun save(offer: HeldOffer) {
        if (failSave) throw IllegalStateException("the store cannot write")
        kept = offer
    }

    override fun clear() {
        if (failClear) throw IllegalStateException("the store cannot clear")
        kept = null
    }
}

/** A time store that never checked, so every daily check is due. */
internal class NeverCheckedTimes : UpdateTimes {
    override fun lastCheckAtMs(): Long? = null

    override fun recordCheckAtMs(atMs: Long) {
    }

    override fun recordUpdateAtMs(atMs: Long) {
    }
}
