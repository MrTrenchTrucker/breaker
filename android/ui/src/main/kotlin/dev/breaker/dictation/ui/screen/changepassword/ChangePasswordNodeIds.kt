package dev.breaker.dictation.ui.screen.changepassword

/** The ids of the change password screen, its controls and its gaps, as the screen renders them. */
internal object ChangePasswordNodeIds {

    /** The id of the screen, and the start of every id on it. */
    const val SCREEN = "changepassword"

    /** The id of the one control that submits the change. */
    const val SUBMIT = "changepassword.submit"

    /** The id of the control that changes the password although agent results would be lost. */
    const val ANYWAY = "changepassword.anyway"

    /** The id of the control that leaves the password as it is. */
    const val LEAVE = "changepassword.leave"

    /** The gap under the title bar. */
    const val GAP_HEAD = "changepassword.gap.head"

    /** The gap over the first control. */
    const val GAP_BUTTON = "changepassword.gap.button"

    /** The gap between the two controls of the question. */
    const val GAP_BETWEEN = "changepassword.gap.between"

    /** The gap between the submit control and the state line. */
    const val GAP_LINE = "changepassword.gap.line"
}
