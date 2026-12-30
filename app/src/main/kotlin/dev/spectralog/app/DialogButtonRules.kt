package dev.spectralog.app

/**
 * Platform alert-dialog button slots that receive the shared app button style.
 * Mirrors `DialogInterface.BUTTON_*` without importing Android so the mapping
 * stays pure and unit-testable on the JVM.
 */
enum class DialogButtonSlot { POSITIVE, NEGATIVE, NEUTRAL }

/** Shared visual role a platform dialog button slot maps to. */
enum class DialogButtonRole { PRIMARY, NEUTRAL }

/**
 * Pure mapping from platform alert-dialog button slots to shared button roles.
 * Positive buttons use the accent-filled PRIMARY style; negative and neutral
 * buttons use the outlined primary-text NEUTRAL style, matching the rest of the
 * app's dialog buttons.
 */
object DialogButtonRules {
    fun roleFor(slot: DialogButtonSlot): DialogButtonRole = when (slot) {
        DialogButtonSlot.POSITIVE -> DialogButtonRole.PRIMARY
        DialogButtonSlot.NEGATIVE, DialogButtonSlot.NEUTRAL -> DialogButtonRole.NEUTRAL
    }
}
