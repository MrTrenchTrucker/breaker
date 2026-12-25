package dev.breaker.dictation.ui.render

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.breaker.dictation.ui.render.controls.DownloadBarView
import dev.breaker.dictation.ui.screen.Space
import dev.breaker.dictation.ui.screen.settings.SettingsPhraseIds
import dev.breaker.dictation.ui.theme.Theme
import dev.breaker.dictation.ui.theme.ThemeController
import dev.breaker.dictation.ui.theme.Themes

/**
 * The download bar in the voice phrases' row of the settings screen.
 *
 * It is a bar of its own, so a report about the phrases never moves the speech model's bar, and the other way round.
 * The amount is kept while the bar is on no page: a report that comes while the row is not drawn shows at the next
 * drawing that has the row. Before the first report the total is not known, and the bar is whole and striped, as the
 * speech model's bar is when its download begins.
 *
 * Everything here runs on the main thread.
 */
internal class PhraseBar(context: Context, themes: ThemeController) {

    private val bar = DownloadBarView(context, Themes.of(themes.state.shown))

    /** Moves the bar to [doneMb] of [totalMb] megabytes; a [totalMb] of 0 is a total that is not known. */
    fun progress(doneMb: Int, totalMb: Int) = bar.setProgress(doneMb, totalMb)

    /** Shows the full bar of the checking state. */
    fun checking() = bar.setChecking()

    /** Forgets the amount, so the next download does not begin with the last one's. */
    fun stopped() = bar.setProgress(0, 0)

    /**
     * Puts the bar right under the line of the phrases' row in [column] while the phrases are [downloading], in the
     * colours of [theme]. In every other state, and while the row is not drawn, the bar is on no page.
     *
     * The row's gap is written here, because the renderer gives it only to the nodes it draws itself.
     */
    fun place(column: View, downloading: Boolean, theme: Theme) {
        (bar.parent as? ViewGroup)?.removeView(bar)
        bar.setTheme(theme)
        if (!downloading) return
        val line = findTagged(column, SettingsPhraseIds.LINE) ?: return
        val row = line.parent as? LinearLayout ?: return
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.topMargin = (spaceDp(theme.metrics, Space.S) * column.resources.displayMetrics.density).toInt()
        row.addView(bar, row.indexOfChild(line) + 1, params)
    }
}
