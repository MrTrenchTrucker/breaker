package dev.breaker.dictation.ui.screen.firstrun

import dev.breaker.dictation.ui.screen.model.ModelRatingText
import dev.breaker.dictation.ui.screen.onboarding.FirstRunModel
import dev.breaker.dictation.ui.screen.onboarding.OpenAction
import dev.breaker.dictation.ui.screen.onboarding.SetupState
import dev.breaker.dictation.ui.screen.onboarding.SetupStep
import dev.breaker.dictation.ui.screen.onboarding.SetupTexts
import dev.breaker.dictation.ui.screen.onboarding.StepStatus

/*
 * The words the first-run pages show, picked from the set-up texts.
 *
 * This object writes no sentence of its own. Every word it returns is one of the
 * constants in SetupTexts, chosen for the page or the button it belongs to, so the
 * wording stays in one place. Which page gets which words is decided here and nowhere
 * else, so it can be checked on a plain JVM with no device.
 */

/** The words of the first-run pages, picked from the set-up texts. */
internal object FirstRunWords {
    /** The heading of a permission page, or null on the welcome page and the download page. */
    fun heading(page: FirstRunPage): String? = when (page) {
        FirstRunPage.MICROPHONE -> SetupTexts.HEADING_MICROPHONE
        FirstRunPage.OVERLAY -> SetupTexts.HEADING_OVERLAY
        FirstRunPage.NOTIFICATIONS -> SetupTexts.HEADING_NOTIFICATIONS
        FirstRunPage.ACCESSIBILITY -> SetupTexts.HEADING_ACCESSIBILITY
        FirstRunPage.KEYBOARD_TILE -> SetupTexts.HEADING_KEYBOARD_TILE
        FirstRunPage.WELCOME, FirstRunPage.DOWNLOAD -> null
    }

    /** The short reason shown under a permission page's heading, or null on the welcome page and the download page. */
    fun why(page: FirstRunPage): String? = when (page) {
        FirstRunPage.MICROPHONE -> SetupTexts.WHY_MICROPHONE
        FirstRunPage.OVERLAY -> SetupTexts.WHY_OVERLAY
        FirstRunPage.NOTIFICATIONS -> SetupTexts.WHY_NOTIFICATIONS
        FirstRunPage.ACCESSIBILITY -> SetupTexts.WHY_ACCESSIBILITY
        FirstRunPage.KEYBOARD_TILE -> SetupTexts.WHY_KEYBOARD_TILE
        FirstRunPage.WELCOME, FirstRunPage.DOWNLOAD -> null
    }

    /** The text of the one button for [action]. */
    fun buttonFor(action: OpenAction): String = when (action) {
        OpenAction.REQUEST_MICROPHONE -> SetupTexts.BUTTON_REQUEST_MICROPHONE
        OpenAction.REQUEST_NOTIFICATIONS -> SetupTexts.BUTTON_REQUEST_NOTIFICATIONS
        OpenAction.OVERLAY_PAGE -> SetupTexts.BUTTON_OVERLAY_PAGE
        OpenAction.NOTIFICATION_PAGE -> SetupTexts.BUTTON_NOTIFICATION_PAGE
        OpenAction.ACCESSIBILITY_LIST -> SetupTexts.BUTTON_ACCESSIBILITY_LIST
        OpenAction.APP_INFO -> SetupTexts.BUTTON_APP_INFO
    }

    /** The state word beside a step: the granted word when [granted], the not granted word otherwise. */
    fun status(granted: Boolean): String =
        if (granted) SetupTexts.STATUS_GRANTED else SetupTexts.STATUS_NOT_GRANTED

    /**
     * The extra lines of [page] below its reason.
     *
     * The accessibility page lists the limits Breaker keeps, and on Android 13 and newer,
     * while accessibility is not on, the three steps of the restricted-setting help. The
     * notifications page lists what is lost without them, for as long as they are not
     * granted. The keyboard tile page lists its privacy line. Every other page has no extra lines.
     */
    fun extras(page: FirstRunPage, state: SetupState): List<String> = when (page) {
        FirstRunPage.ACCESSIBILITY -> buildList {
            add(SetupTexts.ACCESSIBILITY_LIMITS)
            addAll(restrictedLines(state).filterNot { it == SetupTexts.RESTRICTED_STEP_2_NOTE })
        }
        FirstRunPage.NOTIFICATIONS ->
            if (state.statusOf(SetupStep.NOTIFICATIONS) == StepStatus.NOT_GRANTED) {
                listOf(SetupTexts.NOTIFICATIONS_LOST)
            } else {
                emptyList()
            }
        FirstRunPage.KEYBOARD_TILE -> listOf(SetupTexts.KEYBOARD_TILE_LIMITS)
        FirstRunPage.WELCOME, FirstRunPage.MICROPHONE, FirstRunPage.OVERLAY, FirstRunPage.DOWNLOAD -> emptyList()
    }

    /**
     * The restricted-setting lines of the accessibility page, in the order they are drawn: the intro,
     * step one, step two, the note under step two, and step three. Empty unless the help shows.
     */
    fun restrictedLines(state: SetupState): List<String> =
        if (state.showRestrictedHelp) {
            listOf(
                SetupTexts.RESTRICTED_INTRO,
                SetupTexts.RESTRICTED_STEP_1,
                SetupTexts.RESTRICTED_STEP_2,
                SetupTexts.RESTRICTED_STEP_2_NOTE,
                SetupTexts.RESTRICTED_STEP_3,
            )
        } else {
            emptyList()
        }

    /** Whether the app info button is offered on [page]: only on the accessibility page, and only while the restricted help shows. */
    fun appInfoOffered(page: FirstRunPage, state: SetupState): Boolean =
        page == FirstRunPage.ACCESSIBILITY && state.showRestrictedHelp

    /** The reason shown on the model page. */
    fun modelWhy(): String = SetupTexts.WHY_MODEL

    /** The source line under the model button, with the size in decimal megabytes put in place of its placeholder. */
    fun modelSource(sizeMb: Int): String = SetupTexts.MODEL_STEP_LINE.replace("{size}", sizeMb.toString())

    /**
     * The text of a speech model's button: its spoken rating, its trucks and its size, in that order.
     * A model with no label or no rating has nothing to speak, so it gets the one download sentence.
     */
    fun modelButtonText(model: FirstRunModel): String {
        val spoken = model.label?.let { ModelRatingText.spoken(it, model.rating) }
        val trucks = ModelRatingText.trucks(model.rating)
        if (spoken == null || trucks == null) return SetupTexts.BUTTON_DOWNLOAD_MODEL
        return "$spoken $trucks, ${model.sizeMb} ${SetupTexts.MODEL_SIZE_UNIT}"
    }

    /**
     * The models the model page draws a download button for: the offered ones not on the phone yet, in their
     * offered order. A model already on the phone gets no button.
     */
    fun modelsToDownload(models: List<FirstRunModel>): List<FirstRunModel> = models.filter { !it.ready }

    /** The line the model page shows in place of the buttons when every offered model is already on the phone. */
    fun modelsReady(): String = SetupTexts.STATUS_GRANTED

    /** The text of the model page's download button. */
    fun modelButton(): String = SetupTexts.BUTTON_DOWNLOAD_MODEL

    /** The text of the model page's button that ends the first run without the download. */
    fun laterButton(): String = SetupTexts.BUTTON_LATER

    /** The line above the later button: why a driver may leave the download for now. */
    fun laterWhy(): String = SetupTexts.WHY_LATER
}
