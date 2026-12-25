package dev.breaker.dictation.ui.screen.about

import dev.breaker.dictation.ui.screen.Action
import dev.breaker.dictation.ui.screen.Box
import dev.breaker.dictation.ui.screen.Emphasis
import dev.breaker.dictation.ui.screen.KitLook
import dev.breaker.dictation.ui.screen.Label
import dev.breaker.dictation.ui.screen.Node
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.TagPill
import dev.breaker.dictation.ui.screen.TypeRole
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.shared.infopages.AboutLayout
import dev.breaker.shared.infopages.AboutPart
import dev.breaker.shared.infopages.InfoPlatform
import dev.breaker.shared.infopages.SetupRow

/**
 * The "Your setup" card: its title, then each row of the shared layout that has a value, then the one status
 * sentence of [state], then the model updates of [modelUpdates]. The sentence is about the app's own rows, so it
 * stands before the models: under "Update model" a failed check would read as a failed model update.
 *
 * [versionLine] is the line of the installed build, or null for none. Which updater rows and which sentence stand
 * here is [decideAbout]'s answer. One row at a time is the raised main button: the install row while it is
 * offered, else the check row.
 */
internal fun setupCard(versionLine: String?, server: AboutServer?, state: AboutState, modelUpdates: AboutModelUpdates): Box {
    val decision = decideAbout(state)
    val installShown = AboutActions.INSTALL in decision.rows
    fun nodeOf(row: SetupRow): Node? = when (row) {
        SetupRow.APP_VERSION -> versionLine?.let { mutedLabel(AboutNodeIds.APP_VERSION, it) }
        SetupRow.SERVER_VERSION -> server?.version?.takeIf { it.isNotBlank() }
            ?.let { mutedLabel(AboutNodeIds.SERVER_VERSION, "${AboutLayout.SERVER_VERSION_LABEL}: $it") }
        SetupRow.SERVER_ADDRESS -> server?.address?.takeIf { it.isNotBlank() }?.let { addressRow(it, server.connected) }
        SetupRow.CHECK_FOR_UPDATES ->
            if (AboutActions.CHECK in decision.rows) {
                updaterButton(AboutNodeIds.CHECK, AboutLayout.CHECK_FOR_UPDATES, AboutActions.CHECK, main = !installShown)
            } else {
                null
            }
        SetupRow.INSTALL_UPDATE ->
            if (installShown) updaterButton(AboutNodeIds.INSTALL, AboutLayout.INSTALL_UPDATE, AboutActions.INSTALL, main = true) else null
    }
    return Box(
        id = AboutNodeIds.part(AboutPart.SETUP),
        background = PaletteSlot.SURFACE,
        outline = PaletteSlot.TRIM,
        pad = Space.M,
        gap = Space.S,
        children = buildList {
            add(Label(AboutNodeIds.SETUP_TITLE, AboutLayout.SETUP_TITLE, TypeRole.BODY, PaletteSlot.TEXT))
            AboutLayout.setupRows(InfoPlatform.APP).forEach { row -> nodeOf(row)?.let { add(it) } }
            decision.sentence?.let { add(mutedLabel(AboutNodeIds.STATUS, it)) }
            addAll(modelUpdateNodes(modelUpdates))
        },
    )
}

/**
 * The server's address with the chip that says whether it answers. The chip stands beside the address; while the
 * server is still being asked it stands under it, because its longer words would leave the address no room.
 */
private fun addressRow(address: String, connected: Boolean?): Box = Box(
    id = AboutNodeIds.SERVER_ADDRESS,
    background = PaletteSlot.SURFACE,
    horizontal = connected != null,
    gap = Space.S,
    children = listOf(
        mutedLabel(AboutNodeIds.SERVER_ADDRESS_TEXT, "${AboutLayout.SERVER_ADDRESS_LABEL}: $address"),
        when (connected) {
            true -> TagPill(AboutNodeIds.SERVER_ADDRESS_STATUS, AboutLayout.CONNECTED, PaletteSlot.STATE_SENT)
            false -> TagPill(AboutNodeIds.SERVER_ADDRESS_STATUS, AboutLayout.NOT_CONNECTED, PaletteSlot.STATE_DANGER)
            null -> TagPill(AboutNodeIds.SERVER_ADDRESS_STATUS, AboutLayout.CHECKING_CONNECTION, PaletteSlot.TEXT_MUTED)
        },
    ),
)

/** One updater button: the raised main button when [main] is true, else the outlined button. */
private fun updaterButton(id: String, text: String, action: String, main: Boolean): Action = Action(
    id, text, emphasis = if (main) Emphasis.PRIMARY else Emphasis.SECONDARY,
    intent = ScreenIntent.About(action), kit = if (main) KitLook.RAISED else KitLook.OUTLINED,
)
