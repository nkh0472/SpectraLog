package dev.spectralog.app

import dev.spectralog.R
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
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
        applyActionStyle(
            button = this,
            context = context,
            role = role,
            textSizeSp = textSizeSp,
            paddingHDp = paddingHDp,
            paddingVDp = paddingVDp,
        )
        setOnClickListener { onClick() }
    }

    /** Applies the shared label, padding, background and color treatment to a button. */
    private fun applyActionStyle(
        button: Button,
        context: Context,
        role: ActionRole,
        textSizeSp: Float = UiStyle.BUTTON_TEXT_SP,
        paddingHDp: Int = UiStyle.BUTTON_PADDING_H_DP,
        paddingVDp: Int = UiStyle.BUTTON_PADDING_V_DP,
    ) {
        button.isAllCaps = false
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        button.setPadding(
            UiStyle.dp(context, paddingHDp),
            UiStyle.dp(context, paddingVDp),
            UiStyle.dp(context, paddingHDp),
            UiStyle.dp(context, paddingVDp),
        )
        when (role) {
            ActionRole.PRIMARY -> {
                button.setTextColor(UiStyle.color(context, R.color.bg))
                button.background = UiStyle.controlBackground(
                    context,
                    fillRes = R.color.accent,
                    strokeRes = R.color.accent,
                )
            }
            ActionRole.SECONDARY, ActionRole.NEUTRAL, ActionRole.DANGER -> {
                button.setTextColor(
                    UiStyle.color(
                        context,
                        when (role) {
                            ActionRole.DANGER -> R.color.max_hold
                            ActionRole.NEUTRAL -> R.color.text_primary
                            else -> R.color.accent
                        },
                    ),
                )
                button.background = UiStyle.controlBackground(context)
            }
            ActionRole.TEXT -> {
                button.setTextColor(UiStyle.color(context, R.color.accent))
                button.background = null
            }
        }
        button.stateListAnimator = null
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

    /**
     * Shared entry point for all app dialogs. Dialogs created from this builder
     * receive the shared app button style on their positive, negative and
     * neutral buttons when shown, whether the caller uses [show] or builds the
     * dialog with [AlertDialog.Builder.create] first.
     */
    fun builder(context: Context): AlertDialog.Builder = StyledAlertDialogBuilder(context)

    private class StyledAlertDialogBuilder(context: Context) : AlertDialog.Builder(context) {
        override fun create(): AlertDialog {
            val dialog = super.create()
            styleDialogButtonsOnFirstLayout(dialog)
            return dialog
        }

        override fun show(): AlertDialog {
            val dialog = super.show()
            // Buttons exist as soon as show() returns; styling now avoids a
            // frame with the platform defaults.
            styleDialogButtons(dialog)
            return dialog
        }
    }

    /**
     * Applies the shared app button style (rounded background, 13sp label,
     * accent/primary-text colors, padding, minimum height and spacing) to the
     * positive, negative and neutral buttons of [dialog].
     *
     * Safe to call repeatedly. Missing buttons are skipped, so single-button,
     * two-button, three-button, choice/list and custom-view dialogs all keep
     * working unchanged.
     */
    fun styleDialogButtons(dialog: AlertDialog) {
        if (dialog.isShowing) allowSoftInput(dialog)
        val context = dialog.context
        styleDialogButton(dialog, context, DialogButtonSlot.POSITIVE, DialogInterface.BUTTON_POSITIVE)
        styleDialogButton(dialog, context, DialogButtonSlot.NEGATIVE, DialogInterface.BUTTON_NEGATIVE)
        styleDialogButton(dialog, context, DialogButtonSlot.NEUTRAL, DialogInterface.BUTTON_NEUTRAL)
    }

    private fun styleDialogButton(
        dialog: AlertDialog,
        context: Context,
        slot: DialogButtonSlot,
        whichButton: Int,
    ) {
        val button = dialog.getButton(whichButton) ?: return
        val role = when (DialogButtonRules.roleFor(slot)) {
            DialogButtonRole.PRIMARY -> ActionRole.PRIMARY
            DialogButtonRole.NEUTRAL -> ActionRole.NEUTRAL
        }
        applyActionStyle(button, context, role)
        button.minHeight = UiStyle.dp(context, UiStyle.DIALOG_BUTTON_MIN_HEIGHT_DP)
        button.minimumHeight = button.minHeight
        (button.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            params.marginStart = UiStyle.dp(context, UiStyle.BUTTON_GAP_DP)
            button.layoutParams = params
        }
    }

    /**
     * Styles a dialog's buttons after its first layout when it was built with
     * `create()` and shown later by the caller. Using the view tree observer
     * (instead of an OnShowListener) means a caller-installed listener on the
     * created dialog is never overwritten.
     */
    private fun styleDialogButtonsOnFirstLayout(dialog: AlertDialog) {
        val decorView = dialog.window?.decorView ?: return
        decorView.viewTreeObserver.addOnGlobalLayoutListener(
            object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    styleDialogButtons(dialog)
                    val observer = decorView.viewTreeObserver
                    if (observer.isAlive) observer.removeOnGlobalLayoutListener(this)
                }
            },
        )
    }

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
        // The content is still empty at show() time, so the platform marks the
        // window FLAG_ALT_FOCUSABLE_IM; input fields are added afterwards by the
        // wizard render functions and could never raise the keyboard.
        allowSoftInput(dialog)
        return dialog
    }

    /**
     * Makes a dialog with text input resize (instead of panning) when the soft
     * keyboard opens. Call it before [AlertDialog.show]; if the dialog is
     * already showing it also allows the input method on the dialog window.
     */
    @Suppress("DEPRECATION")
    fun configureInputWindow(dialog: AlertDialog) {
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED,
        )
        if (dialog.isShowing) allowSoftInput(dialog)
    }

    /**
     * Clears [WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM] from the dialog
     * window so text fields inside it can raise the soft keyboard. The platform
     * sets that flag when a dialog is shown with empty custom content and text
     * fields are added later (wizard/render-after-show patterns); the flag is
     * not revisited automatically, so every dialog window must allow input.
     */
    fun allowSoftInput(dialog: AlertDialog) {
        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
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
        setText(if (decimal) initial?.let { NumericInputRules.normalizeDecimal(it) } else initial)
        this.hint = hint
        inputType = InputType.TYPE_CLASS_NUMBER or
            (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0) or
            (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
        if (decimal) {
            // Placed before the key listener's own digits filter (TextView
            // prepends explicit filters), so a comma is rewritten to a dot
            // before the en-US digits filter can drop it. Integer fields keep
            // the platform filter untouched.
            filters = arrayOf(decimalCommaFilter)
        }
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
                // Defensive fallback for any window that still carries the
                // "alternative focusable" flag: the IME cannot target such a
                // window regardless of showSoftInput. Normal dialog windows are
                // cleared by allowSoftInput()/styleDialogButtons().
                clearAltFocusableIm(field)
                manager?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private val decimalCommaFilter = InputFilter { source, start, end, _, _, _ ->
        var hasComma = false
        for (index in start until end) {
            if (source[index] == ',') {
                hasComma = true
                break
            }
        }
        if (!hasComma) {
            null
        } else {
            NumericInputRules.normalizeDecimal(source.subSequence(start, end).toString())
        }
    }

    private fun clearAltFocusableIm(field: View) {
        val root = field.rootView
        val params = root.layoutParams as? WindowManager.LayoutParams ?: return
        if (params.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM == 0) return
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
        val windowManager = field.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return
        try {
            windowManager.updateViewLayout(root, params)
        } catch (_: RuntimeException) {
            // Window already detached or not registered; nothing more to clear.
        }
    }
}
