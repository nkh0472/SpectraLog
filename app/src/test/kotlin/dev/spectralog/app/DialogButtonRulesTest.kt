package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

class DialogButtonRulesTest {
    @Test
    fun positiveButtonIsThePrimaryAction() {
        assertEquals(DialogButtonRole.PRIMARY, DialogButtonRules.roleFor(DialogButtonSlot.POSITIVE))
    }

    @Test
    fun negativeAndNeutralButtonsShareTheSecondaryTreatment() {
        assertEquals(DialogButtonRole.NEUTRAL, DialogButtonRules.roleFor(DialogButtonSlot.NEGATIVE))
        assertEquals(DialogButtonRole.NEUTRAL, DialogButtonRules.roleFor(DialogButtonSlot.NEUTRAL))
    }

    @Test
    fun everyButtonSlotHasARole() {
        for (slot in DialogButtonSlot.entries) {
            val role = DialogButtonRules.roleFor(slot)
            assertEquals(slot == DialogButtonSlot.POSITIVE, role == DialogButtonRole.PRIMARY)
        }
    }
}
