package dev.breaker.dictation.ui.screen.devices

/** The ids and action names of the Devices screen's controls, as the screen renders them. */
internal object DevicesNodeIds {

    /** The action of the one button under the list that signs out every other device. */
    const val OTHERS = "devices.signout.others"

    /** The prefix every per-device action starts with. */
    private const val ROW_PREFIX = "devices.signout."

    /** A device id written as it is read back: zero alone, or digits with no leading zero and an optional minus sign in front. */
    private val CANONICAL_ID = Regex("""0|-?[1-9][0-9]*""")

    /** The action of the Sign out button on the row of the device [id]. */
    fun rowAction(id: Long): String = ROW_PREFIX + id

    /** The device id a row action names, or null when [action] is not a row action. */
    fun idOf(action: String): Long? {
        if (!action.startsWith(ROW_PREFIX)) return null
        val digits = action.substring(ROW_PREFIX.length)
        if (!CANONICAL_ID.matches(digits)) return null
        return digits.toLongOrNull()
    }
}
