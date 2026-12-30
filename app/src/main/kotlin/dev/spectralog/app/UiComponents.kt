package dev.spectralog.app

import dev.spectralog.R
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Reusable programmatic UI building blocks: action buttons, dialog containers,
 * message/confirm/wizard dialogs and text inputs. Screens, wizards and dialogs
 * use these instead of styling raw views locally so the look (height, corner
 * radius, colors, padding, text style) and the primary/secondary button order
 * stay consistent across the app.
 */
object UiComponents {
    /** Visual role of an action button. */
    enum class ActionRole { PRIMARY, SECONDARY, NEUTRAL, DANGER, TEXT }

    // --- Buttons ------------------------------------------------------------

    /**
     * Builds a rounded, outlined button in the style of the settings "about"
     * buttons. [ActionRole.PRIMARY] is filled with the accent color and uses
     * the background color for its label; [ActionRole.SECONDARY] is the
     * neutral button; [ActionRole.DANGER] uses the warning/red label color.
     */
    fun actionButton(
        context: Context,
        label: String,
        role: ActionRole = ActionRole.SECONDARY,
        textSizeSp: Float = UiStyle.BUTTON_TEXT_SP,
        paddingHDp: Int = UiStyle.BUTTON_PADDING_H_DP,
        paddingVDp: Int = UiStyle.BUTTON_PADDING_V_DP,
        minHeightDp: Int? = null,
        minWidthDp: Int? = null,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        if (minWidthDp != null) {
            minWidth = UiStyle.dp(context, minWidthDp)
            minimumWidth = UiStyle.dp(context, minWidthDp)
        }
        if (minHeightDp != null) {
            minHeight = UiStyle.dp(context, minHeightDp)
            minimumHeight = UiStyle.dp(context, minHeightDp)
        }
        setPadding(
            UiStyle.dp(context, paddingHDp),
            UiStyle.dp(context, paddingVDp),
            UiStyle.dp(context, paddingHDp),
            UiStyle.dp(context, paddingVDp),
        )
        when (role) {
            ActionRole.PRIMARY -> {
                setTextColor(UiStyle.color(context, R.color.bg))
                background = UiStyle.controlBackground(
                    context,
                    fillRes = R.color.accent,
                    strokeRes = R.color.accent,
                )
            }
            ActionRole.SECONDARY, ActionRole.NEUTRAL, ActionRole.DANGER -> {
                setTextColor(
                    UiStyle.color(
                        context,
                        when (role) {
                            ActionRole.DANGER -> R.color.max_hold
                            ActionRole.NEUTRAL -> R.color.text_primary
                            else -> R.color.accent
                        },
                    ),
                )
                background = UiStyle.controlBackground(context)
            }
            ActionRole.TEXT -> {
                setTextColor(UiStyle.color(context, R.color.accent))
                background = null
            }
        }
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    /**
     * Full-width dialog/wizard action button (about-button system: 13sp,
     * 12x8dp padding, 6dp corners, 6dp top margin).
     */
    fun dialogButton(
        context: Context,
        label: String,
        role: ActionRole = ActionRole.SECONDARY,
        onClick: () -> Unit,
    ): Button = actionButton(context, label, role, onClick = onClick).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = UiStyle.dp(context, UiStyle.BUTTON_GAP_DP) }
    }

    /** Compact button used inside tool bars and slot rows (12sp). */
    fun compactButton(
        context: Context,
        label: String,
        role: ActionRole = ActionRole.SECONDARY,
        paddingHDp: Int = 10,
        paddingVDp: Int = 6,
        onClick: () -> Unit,
    ): Button = actionButton(
        context,
        label,
        role,
        textSizeSp = UiStyle.COMPACT_BUTTON_TEXT_SP,
        paddingHDp = paddingHDp,
        paddingVDp = paddingVDp,
        onClick = onClick,
    )

    /** Compact button that shares its row width equally (slot rows). */
    fun rowButton(
        context: Context,
        label: String,
        role: ActionRole = ActionRole.SECONDARY,
        onClick: () -> Unit,
    ): Button = compactButton(context, label, role, paddingHDp = 8, onClick = onClick).apply {
        layoutParams = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f,
        ).apply { marginEnd = UiStyle.dp(context, 6) }
    }

    // --- Dialogs ------------------------------------------------------------

    /** Shared entry point for all app dialogs. */
    fun builder(context: Context): AlertDialog.Builder = AlertDialog.Builder(context)

    /** Vertical container for custom dialog/wizard content. */
    fun dialogContent(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(
            UiStyle.dp(context, UiStyle.DIALOG_PADDING_H_DP),
            UiStyle.dp(context, UiStyle.DIALOG_PADDING_V_DP),
            UiStyle.dp(context, UiStyle.DIALOG_PADDING_H_DP),
            UiStyle.dp(context, UiStyle.DIALOG_PADDING_V_DP),
        )
    }

    /** Scrollable wrapper used by dialogs and wizards with custom content. */
    fun scrollContent(context: Context, content: LinearLayout): ScrollView =
        ScrollView(context).apply { addView(content) }

    /** Simple message dialog with a single OK/positive button. */
    fun showMessage(
        context: Context,
        titleRes: Int,
        messageRes: Int,
        positiveRes: Int = android.R.string.ok,
        onPositive: (() -> Unit)? = null,
    ): AlertDialog = showMessage(context, titleRes, context.getString(messageRes), positiveRes, onPositive)

    /** Simple message dialog whose body is already-resolved text. */
    fun showMessage(
        context: Context,
        titleRes: Int,
        message: CharSequence,
        positiveRes: Int = android.R.string.ok,
        onPositive: (() -> Unit)? = null,
    ): AlertDialog = builder(context)
        .setTitle(titleRes)
        .setMessage(message)
        .setPositiveButton(positiveRes) { _, _ -> onPositive?.invoke() }
        .show()

    /** Confirmation dialog with a positive and a negative button. */
    fun showConfirm(
        context: Context,
        titleRes: Int,
        message: CharSequence,
        positiveRes: Int,
        negativeRes: Int = R.string.action_cancel,
        onPositive: (() -> Unit)? = null,
    ): AlertDialog = builder(context)
        .setTitle(titleRes)
        .setMessage(message)
        .setPositiveButton(positiveRes) { _, _ -> onPositive?.invoke() }
        .setNegativeButton(negativeRes, null)
        .show()

    /**
     * Multi-step wizard dialog: title, scrollable [content], cancel button and
     * a dismiss callback. The window resizes for the soft keyboard so input
     * fields inside the wizard stay visible while typing.
     */
    fun showWizardDialog(
        activity: Activity,
        titleRes: Int,
        content: LinearLayout,
        onDismiss: () -> Unit,
    ): AlertDialog {
        val dialog = builder(activity)
            .setTitle(titleRes)
            .setView(scrollContent(activity, content))
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { onDismiss() }
        configureInputWindow(dialog)
        dialog.show()
        return dialog
    }

    /**
     * Makes a dialog with text input resize (instead of panning) when the soft
     * keyboard opens. Must be called on a dialog that has not been shown yet.
     */
    @Suppress("DEPRECATION")
    fun configureInputWindow(dialog: AlertDialog) {
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED,
        )
    }

    // --- Text inputs --------------------------------------------------------

    /**
     * Numeric (optionally signed/decimal) input field in the shared input
     * style. Tapping the field explicitly focuses it and lets the platform
     * show its number/decimal soft keyboard, so dB fields in dialogs accept
     * input with a single tap.
     */
    fun numericField(
        context: Context,
        initial: String? = null,
        hint: String? = null,
        signed: Boolean = true,
        decimal: Boolean = true,
        imeAction: Int = EditorInfo.IME_ACTION_DONE,
    ): EditText = EditText(context).apply {
        setText(initial)
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER or
            (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0) or
            (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
        setSingleLine(true)
        imeOptions = imeAction
        setTextColor(UiStyle.color(context, R.color.text_primary))
        setHintTextColor(UiStyle.color(context, R.color.text_secondary))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        makeImeFriendly(this)
    }

    /** Single-line plain text input field in the shared input style. */
    fun textField(
        context: Context,
        initial: String = "",
        hint: String? = null,
    ): EditText = EditText(context).apply {
        setText(initial)
        this.hint = hint
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setTextColor(UiStyle.color(context, R.color.text_primary))
        setHintTextColor(UiStyle.color(context, R.color.text_secondary))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        if (initial.isNotEmpty()) setSelection(initial.length)
        makeImeFriendly(this)
    }

    /**
     * Makes sure an input field accepts focus on tap and that the soft
     * keyboard is requested explicitly (not just left to the platform's
     * default focus-in heuristic, which can skip keyboard display for fields
     * added to a dialog after it was shown).
     */
    fun makeImeFriendly(field: EditText) {
        field.isFocusable = true
        field.isFocusableInTouchMode = true
        field.setShowSoftInputOnFocus(true)
        field.setOnClickListener { requestIme(field) }
        // Focus can also arrive through the touch-mode focus change itself (or
        // programmatically) without a click callback; the global observer does
        // not clobber an OnFocusChangeListener a caller may set later.
        field.viewTreeObserver.addOnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus === field) requestIme(field)
        }
    }

    /** Focuses [field] and asks the input method to show its keyboard. */
    fun requestIme(field: EditText) {
        field.requestFocus()
        val manager = field.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        field.post {
            if (field.isAttachedToWindow) {
                manager?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }
}
