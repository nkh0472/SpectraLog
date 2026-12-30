package dev.spectralog.app

import dev.spectralog.R
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.widget.TextView

/**
 * Shared visual tokens for the app's programmatic UI. Buttons, pickers,
 * dialog content and input fields draw from these values so screens, wizards
 * and dialogs stay consistent without duplicating raw dp/sp numbers.
 */
object UiStyle {
    /** Corner radius shared by buttons, pickers and input containers. */
    const val CORNER_RADIUS_DP = 6

    /** Horizontal padding inside standard buttons. */
    const val BUTTON_PADDING_H_DP = 12

    /** Vertical padding inside standard buttons. */
    const val BUTTON_PADDING_V_DP = 8

    /** Label size of standard action buttons and about-style row buttons. */
    const val BUTTON_TEXT_SP = 13f

    /** Compact button text size used by tool bars and slot rows. */
    const val COMPACT_BUTTON_TEXT_SP = 12f

    /** Horizontal padding of the scrollable content inside dialogs and wizards. */
    const val DIALOG_PADDING_H_DP = 20

    /** Vertical padding of the scrollable content inside dialogs and wizards. */
    const val DIALOG_PADDING_V_DP = 8

    /** Vertical gap between stacked buttons. */
    const val BUTTON_GAP_DP = 6

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** Resolves a color resource through the active theme (including pure black). */
    fun color(context: Context, colorRes: Int): Int = UiTheme.color(context, colorRes)

    /** Rounded, outlined control background (buttons, pickers, chips). */
    fun controlBackground(
        context: Context,
        fillRes: Int = R.color.button_bg,
        strokeRes: Int = R.color.button_stroke,
        radiusDp: Int = CORNER_RADIUS_DP,
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(context, radiusDp).toFloat()
        setColor(color(context, fillRes))
        setStroke(dp(context, 1), color(context, strokeRes))
    }

    fun textView(
        context: Context,
        sizeSp: Float,
        colorRes: Int,
        bold: Boolean = false,
    ): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color(context, colorRes))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
}
