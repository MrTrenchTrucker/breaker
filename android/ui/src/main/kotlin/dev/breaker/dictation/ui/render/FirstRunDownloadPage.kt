package dev.breaker.dictation.ui.render

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.breaker.dictation.ui.controls.DownloadBarMath
import dev.breaker.dictation.ui.render.controls.DownloadBarView
import dev.breaker.dictation.ui.render.controls.NeutralButtonView
import dev.breaker.dictation.ui.screen.firstrun.DownloadPhase
import dev.breaker.dictation.ui.screen.firstrun.FirstRunLayout
import dev.breaker.dictation.ui.screen.firstrun.FirstRunShown
import dev.breaker.dictation.ui.screen.firstrun.FirstRunTexts
import dev.breaker.dictation.ui.screen.firstrun.FirstRunWords

/*
 * The model download page: the reason, the source, the button, and the bar while the download runs.
 *
 * The page shows one bar at most. While the download runs the bar takes the megabytes it is
 * given, and the percent and the megabytes sit under it. Once every byte is in, the same full
 * bar shows the checking line instead. In both states the app's sentence follows, and the last line says where
 * the file comes from, once the app knows it.
 */

/**
 * The download page as it was drawn. [hasBar] is true when a bar is on the page; then
 * [showProgress] moves the bar and its captions, and [showLines] changes the two lines under them, without drawing
 * the page again.
 */
internal class DownloadPage(
    /** The page's column, the view that goes into the scroll area. */
    val root: View,
    private val bar: DownloadBarView?,
    private val percent: TextView?,
    private val mb: TextView?,
    private val sentence: TextView? = null,
    private val source: TextView? = null,
) {
    /** Whether a bar is on this page. */
    val hasBar: Boolean
        get() = bar != null

    /** Puts the megabytes done into the bar and its two captions, in place. */
    fun showProgress(doneMb: Int, totalMb: Int) {
        bar?.setProgress(doneMb, totalMb)
        val pct = DownloadBarMath.percent(doneMb, totalMb)
        percent?.apply {
            text = if (pct == null) "" else FirstRunTexts.percentLine(pct)
            visibility = if (pct == null) View.GONE else View.VISIBLE
        }
        mb?.text = FirstRunTexts.mbLine(doneMb, totalMb)
    }

    /** Puts the app's sentence [line] and, under it, its words [from] about the source, as given; null takes no room. */
    fun showLines(line: String?, from: String?) {
        put(sentence, line)
        put(source, from)
    }

    private fun put(view: TextView?, line: String?) {
        view?.text = line.orEmpty()
        view?.visibility = if (line == null) View.GONE else View.VISIBLE
    }
}

/**
 * The download page for [shown]. [onDownload] is what the one download button does. When [shown] offers it, a
 * later button under the buttons calls [onLater] (issue #718); it is not drawn while the model is checked. When [onModel] is given and the
 * shown state offers models, the page draws one button per model instead, and each button hands its id to [onModel].
 * A model's credit stands as a muted line under its button, exactly as given; a model without one has no line.
 */
internal fun PageBuilder.downloadPage(shown: FirstRunShown, onDownload: () -> Unit, onModel: ((String) -> Unit)? = null, onLater: () -> Unit = {}): DownloadPage {
    val page = downloadPageBody(shown, onDownload, onModel)
    val phase = shown.download.phase
    val column = page.root as? LinearLayout
    if (shown.laterOffered && column != null && phase != DownloadPhase.CHECKING && phase != DownloadPhase.READY) {
        column.addView(mutedText(FirstRunWords.laterWhy()))
        column.addView(NeutralButtonView(context, FirstRunWords.laterButton(), theme).apply {
            setOnClickListener { onLater() }
            layoutParams = rowParams(true)
        })
    }
    return page
}

/** The download page without the later button. */
private fun PageBuilder.downloadPageBody(shown: FirstRunShown, onDownload: () -> Unit, onModel: ((String) -> Unit)?): DownloadPage {
    val page = column()
    shown.notice?.let { page.addView(dangerText(it)) }
    page.addView(bodyText(FirstRunWords.modelWhy()))
    val download = shown.download
    return when (download.phase) {
        DownloadPhase.IDLE, DownloadPhase.FAILED -> {
            if (download.phase == DownloadPhase.FAILED) download.line?.let { page.addView(dangerText(it)) }
            val models = shown.models.takeIf { onModel != null }.orEmpty()
            if (models.isEmpty()) {
                page.addView(mutedText(FirstRunWords.modelSource(shown.state.modelDownloadMb)))
                val button = fullButton(FirstRunWords.modelButton(), onDownload)
                button.tag = FirstRunLayout.DOWNLOAD_BUTTON_TAG
                page.addView(button)
            } else {
                val toDownload = FirstRunWords.modelsToDownload(models)
                if (toDownload.isEmpty()) page.addView(mutedText(FirstRunWords.modelsReady()))
                toDownload.forEachIndexed { index, model ->
                    val button = fullButton(FirstRunWords.modelButtonText(model)) { onModel?.invoke(model.id) }
                    if (index == 0) button.tag = FirstRunLayout.DOWNLOAD_BUTTON_TAG
                    page.addView(button)
                    if (!model.credit.isNullOrBlank()) page.addView(mutedText(model.credit))
                }
            }
            DownloadPage(page, null, null, null)
        }
        DownloadPhase.RUNNING -> {
            val bar = DownloadBarView(context, theme)
            bar.setProgress(download.doneMb, download.totalMb)
            page.addView(bar, rowParams(true))
            val pct = DownloadBarMath.percent(download.doneMb, download.totalMb)
            val percent = monoText(if (pct == null) "" else FirstRunTexts.percentLine(pct))
            percent.visibility = if (pct == null) View.GONE else View.VISIBLE
            page.addView(percent)
            val mb = monoText(FirstRunTexts.mbLine(download.doneMb, download.totalMb))
            page.addView(mb)
            DownloadPage(page, bar, percent, mb, sentence = lineUnder(page), source = lineUnder(page))
        }
        DownloadPhase.CHECKING, DownloadPhase.READY -> {
            val bar = DownloadBarView(context, theme)
            bar.setChecking()
            page.addView(bar, rowParams(true))
            DownloadPage(page, bar, null, null, sentence = lineUnder(page), source = lineUnder(page))
        }
    }
}

/** Adds a muted line at the end of [page], for [DownloadPage.showLines]; it takes no room until it gets a text. */
private fun PageBuilder.lineUnder(page: LinearLayout): TextView =
    mutedText("").apply { visibility = View.GONE }.also { page.addView(it) }
