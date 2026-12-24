package dev.breaker.dictation.wiring

/**
 * The way of a take that failed on Home to the tile, which has the one control that sends a kept take again.
 * [toTile] runs its block with the tile's coordinator on the main thread. [offer] and [withdraw] are safe from any
 * thread; [onChange], the answer of [offer] and the question it hands over belong to the main thread.
 */
internal class KeptOffer(private val toTile: ((TileCoordinator) -> Unit) -> Unit) {
    private var redraw: () -> Unit = {}

    /** [redraw] runs whenever the offer begins or ends. The last Home that asks is told. */
    fun onChange(redraw: () -> Unit) {
        this.redraw = redraw
    }

    /**
     * Asks the tile to offer the kept take. [answer] runs only when a tile on the screen does, and gets the question
     * Home asks at every drawing: does the tile offer it at this moment?
     */
    fun offer(answer: (() -> Boolean) -> Unit) = toTile { tile -> if (tile.offerKeptTake { redraw() }) answer(tile::offersKeptTake) }

    /** Home asked the runner for a take, which wipes the kept one also when the microphone does not open: the tile stops offering it. */
    fun withdraw() = toTile { tile -> tile.withdrawKeptOffer() }
}

/** Tells Home when the answer of [offers] changes. Main thread only. A Home that cannot draw never costs the tile its own step. */
internal class OfferWatch(private val offers: () -> Boolean) {
    private var onChange: () -> Unit = {}
    private var last: Boolean = false

    /** Watches one offer for [onChange]. The age of a take ends no offer: Home asks for the recording itself at every drawing. */
    fun start(onChange: () -> Unit) {
        this.onChange = onChange
        last = offers()
    }

    /** The tile changed: Home hears of it when the answer did too. */
    fun look() {
        val answer: Boolean = offers()
        if (answer == last) return
        last = answer
        guarded { onChange() }
    }
}

/**
 * What a tap on a tile that shows a failed take does when the audio of that take is kept: it asks the
 * record gate first. A gate that refuses is answered with its sentence, and the audio stays kept; a gate
 * that allows runs [retry]. With nothing kept the tap is not used, so the caller does what it always did.
 * Returns true when the tap was used.
 */
internal fun retryTapUsed(kept: Boolean, refusal: () -> String?, say: (String) -> Unit, retry: () -> Unit): Boolean {
    if (!kept) return false
    val refused: String? = refusal()
    if (refused != null) say(refused) else retry()
    return true
}
