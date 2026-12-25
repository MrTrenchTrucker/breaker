package dev.breaker.dictation.ui.screen.howitworks

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.ScrollView
import dev.breaker.dictation.ui.render.ScreenRenderer
import dev.breaker.dictation.ui.render.openForBleed
import dev.breaker.dictation.ui.render.placePictures
import dev.breaker.dictation.ui.screen.ScreenIntent
import dev.breaker.dictation.ui.theme.PaletteSlot
import dev.breaker.dictation.ui.theme.Theme
import dev.breaker.shared.infopages.InfoPages

/**
 * The view the app puts on the display for the How it works screen.
 *
 * A simple scroll view: the screen is static, so the view renders it once and
 * holds it. The screen's words come from [HowItWorksScreen], which reads the
 * shared source of the information pages; the view then puts each picture into its
 * slot, moving when the phone's animations are on. The back arrow asks the activity for its own back press.
 */
internal class HowItWorksHostView(
    context: Context,
    private val screen: HowItWorksScreen,
    private val theme: Theme,
    private val renderer: ScreenRenderer,
) : ScrollView(context) {

    init {
        openForBleed()
        draw()
    }

    /** Renders the screen and adds it as the one child. */
    private fun draw() {
        val rendered = renderer.render(screen.render(), theme, ::onIntent)
        addView(rendered, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        placePictures(rendered, screen.sections, { HowItWorksNodeIds.picture(it) }, { InfoPages.picture(it) },
            { InfoPages.animation(it) }, ValueAnimator.areAnimatorsEnabled())
        setBackgroundColor(theme.color(PaletteSlot.BACKGROUND).argb)
    }

    /** Back goes to the activity, which closes the screen the way its own Back does. The screen has no other intent. */
    private fun onIntent(intent: ScreenIntent) {
        if (intent == ScreenIntent.Back) (context as? Activity)?.onBackPressed()
    }
}
