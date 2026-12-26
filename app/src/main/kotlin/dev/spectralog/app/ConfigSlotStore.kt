package dev.spectralog.app

import android.content.Context

/**
 * Persists configuration slots in their own preferences file.
 *
 * Keeping slots out of the analysis preferences file means existing preferences
 * and defaults are untouched, and slot storage is independent from the active
 * configuration. Saving a library only writes slot metadata plus configuration
 * snapshots; it never touches capture files or runtime state.
 */
object ConfigSlotStore {
    private const val FILE = "config_slots"
    private const val KEY_LIBRARY = "library"

    fun load(context: Context): ConfigSlotLibrary {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return ConfigSlotCodec.decodeLibrary(prefs.getString(KEY_LIBRARY, null))
    }

    fun save(context: Context, library: ConfigSlotLibrary) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_LIBRARY, ConfigSlotCodec.encodeLibrary(library)).apply()
    }
}
