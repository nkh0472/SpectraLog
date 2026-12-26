package dev.spectralog.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the v2 display defaults (snap to peak and smooth curve on by
 * default) and the one-time upgrade migration that enables both for existing
 * installs without overriding later manual changes.
 */
class DisplayDefaultsTest {
    /** Minimal in-memory stand-in for the SharedPreferences used by AppPrefs.load. */
    private class FakePrefs(initial: Map<String, Boolean> = emptyMap()) {
        val values = initial.toMutableMap()

        fun getBoolean(key: String, default: Boolean): Boolean = values[key] ?: default

        fun applyMigration() {
            DisplayDefaults.pendingEdits(getBoolean(DisplayDefaults.KEY_V2_APPLIED, false))
                ?.let { values.putAll(it) }
        }

        fun set(key: String, value: Boolean) {
            values[key] = value
        }
    }

    @Test
    fun freshInstallDefaultsEnableSnapAndSmooth() {
        val defaults = AnalysisConfig()
        assertTrue(defaults.snapToPeak)
        assertTrue(defaults.smoothCurve)
        // Unrelated display defaults are unchanged.
        assertTrue(defaults.logScale)
        assertTrue(defaults.maxHold)
        assertFalse(defaults.maxHoldDecay)
    }

    @Test
    fun upgradeMigrationTurnsBothOnOnceAndMarksApplied() {
        val prefs = FakePrefs(
            mapOf(
                DisplayDefaults.KEY_SNAP_TO_PEAK to false,
                DisplayDefaults.KEY_SMOOTH_CURVE to false,
            ),
        )
        assertFalse(prefs.getBoolean(DisplayDefaults.KEY_V2_APPLIED, false))
        prefs.applyMigration()
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_SNAP_TO_PEAK, false))
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_SMOOTH_CURVE, false))
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_V2_APPLIED, false))
        assertNull(DisplayDefaults.pendingEdits(applied = true))
    }

    @Test
    fun freshInstallWithNoStoredKeysGetsNewDefaultsAndMarker() {
        val prefs = FakePrefs()
        prefs.applyMigration()
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_SNAP_TO_PEAK, false))
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_SMOOTH_CURVE, false))
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_V2_APPLIED, false))
    }

    @Test
    fun laterManualChangesAreNotOverriddenByMigration() {
        val prefs = FakePrefs(
            mapOf(
                DisplayDefaults.KEY_SNAP_TO_PEAK to false,
                DisplayDefaults.KEY_SMOOTH_CURVE to false,
            ),
        )
        prefs.applyMigration()
        // The user turns snap to peak off after upgrading.
        prefs.set(DisplayDefaults.KEY_SNAP_TO_PEAK, false)
        // Next start: the migration is marked applied, so nothing is rewritten.
        prefs.applyMigration()
        assertFalse(prefs.getBoolean(DisplayDefaults.KEY_SNAP_TO_PEAK, true))
        assertTrue(prefs.getBoolean(DisplayDefaults.KEY_SMOOTH_CURVE, false))
    }
}
