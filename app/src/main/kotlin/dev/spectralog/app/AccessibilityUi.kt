package dev.spectralog.app

import android.os.Build
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Sets a stable label plus a spoken state. API 30+ exposes the state through
 * `stateDescription`; older releases append it to the label so the state is
 * still spoken by TalkBack. Repeating identical text is skipped to avoid
 * spurious accessibility announcements while the UI refreshes.
 */
internal fun View.setAccessibleLabelAndState(label: CharSequence, state: CharSequence?) {
    val labelText = label.toString()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        if (contentDescription?.toString() == labelText && stateDescription == state) return
        contentDescription = labelText
        stateDescription = state
    } else {
        val combined = if (state.isNullOrEmpty()) labelText else "$labelText. $state"
        if (contentDescription?.toString() == combined) return
        contentDescription = combined
    }
}

/** Announces a user action or state transition; safe to call before attachment. */
internal fun View.announceAction(message: CharSequence) {
    if (message.isEmpty() || !isAttachedToWindow) return
    announceForAccessibility(message)
}

/** Builds a framework accessibility action with a spoken label. */
internal fun View.accessibilityAction(id: Int, labelRes: Int): AccessibilityNodeInfo.AccessibilityAction =
    AccessibilityNodeInfo.AccessibilityAction(id, context.getString(labelRes))

/**
 * Adds [state] to a node's spoken description. On API 30+ `stateDescription`
 * is enough; the validated state is also copied for pre-30 services.
 */
internal fun applyNodeState(info: AccessibilityNodeInfo, label: CharSequence, state: CharSequence) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        info.stateDescription = state
    } else {
        info.contentDescription = "$label. $state"
    }
}
