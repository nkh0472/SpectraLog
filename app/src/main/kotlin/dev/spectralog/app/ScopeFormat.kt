package dev.spectralog.app

import android.content.Context
import dev.spectralog.R
import java.util.Locale
import kotlin.math.abs

enum class ScopeRange(val maxAbs: Float?) {
    AUTO(null),
    FULL(1f),
    HALF(0.5f),
    QUARTER(0.25f),
    TENTH(0.1f),
}

/** Compact number formatting shared by the scope view and its settings dialog. */
internal fun formatScopeNumber(value: Float): String {
    if (value.isNaN() || value.isInfinite()) return "—"
    return String.format(Locale.getDefault(), "%.3f", value)
        .trimEnd('0')
        .trimEnd('.')
        .let { if (it == "-0") "0" else it }
}

internal fun formatScopeAmplitude(value: Float): String = formatScopeNumber(value)

internal fun formatScopeTime(context: Context, milliseconds: Float): String =
    if (milliseconds < 1f) {
        context.getString(R.string.scope_us, formatScopeNumber(milliseconds * 1000f))
    } else {
        context.getString(R.string.scope_ms, formatScopeNumber(milliseconds))
    }

internal fun formatScopeFrequency(context: Context, hertz: Float): String = when {
    hertz.isNaN() || hertz <= 0f -> "—"
    hertz >= 1000f -> context.getString(R.string.scope_khz, formatScopeNumber(hertz / 1000f))
    else -> context.getString(R.string.scope_hz, formatScopeNumber(hertz))
}

internal fun scopeRangeLabel(context: Context, range: ScopeRange): String =
    if (range.maxAbs == null) {
        context.getString(R.string.scope_auto)
    } else {
        context.getString(R.string.scope_range_value, formatScopeNumber(abs(range.maxAbs)))
    }
