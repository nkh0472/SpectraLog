package dev.spectralog.app

import dev.spectralog.core.dsp.MicCorrectionCurve
import dev.spectralog.core.dsp.MicCorrectionPoint
import java.util.Locale

/**
 * Pure state for the combined "edit frequency response curve" screen.
 *
 * The editor shows the stored calibration CSV as editable points and lets the
 * user add, edit or remove one point at a time. Imported and exported CSV is
 * validated by [MicCorrectionCsvValidator], the same validator the existing
 * import path uses, so the stored format, the SHA-256 identity and the config
 * keys stay unchanged. Nothing is persisted until the caller commits
 * [toUpdate].
 */
class MicCorrectionEditorState {
    enum class Issue {
        FREQUENCY_RANGE,
        GAIN_INVALID,
        FREQUENCY_DUPLICATE,
        TOO_MANY_POINTS,
    }

    /** Points sorted by ascending frequency. */
    var points: List<MicCorrectionPoint> = emptyList()
        private set

    /** True when the edit form is open (add or edit). */
    var editing: Boolean = false
        private set

    /** Index of the point being edited, or null while adding a new point. */
    var editingIndex: Int? = null
        private set

    /** True once the loaded curve was modified; false means the exact stored CSV is kept. */
    var dirty: Boolean = false
        private set

    /** Problem with the currently stored or imported CSV, when it could not be loaded. */
    var issue: MicCorrectionIssue? = null
        private set

    /** Validation problem of the last [commit] attempt. */
    var editError: Issue? = null
        private set

    /** Display name stored with the curve; the default name for a curve built from scratch. */
    var displayName: String = MicCorrectionCsvValidator.DEFAULT_NAME
        private set

    private var originalCsvText: String? = null
    private var originalName: String? = null

    val isEmpty: Boolean get() = points.isEmpty()
    val canApply: Boolean get() =
        points.size in MicCorrectionCurve.MIN_POINTS..MicCorrectionCurve.MAX_POINTS
    val canAddPoint: Boolean get() = points.size < MicCorrectionCurve.MAX_POINTS
    val canRemovePoint: Boolean get() = points.isNotEmpty()

    /** The point currently open in the edit form, if any. */
    val editingPoint: MicCorrectionPoint?
        get() = editingIndex?.let { points.getOrNull(it) }

    /**
     * Loads the stored curve for viewing/editing. A null [csvText] starts an
     * empty editor; invalid stored data is reported through [issue] and can be
     * replaced by importing a valid CSV or adding two valid points.
     */
    fun loadCurrent(csvText: String?, name: String?) {
        resetDraft()
        originalCsvText = csvText
        originalName = name
        dirty = false
        if (csvText == null) {
            points = emptyList()
            displayName = name ?: MicCorrectionCsvValidator.DEFAULT_NAME
            issue = null
            return
        }
        when (val validation = MicCorrectionCsvValidator.validate(csvText, name)) {
            is MicCorrectionValidation.Valid -> {
                points = validation.preview.curve.points
                displayName = validation.preview.displayName
                originalCsvText = validation.preview.csvText
                originalName = validation.preview.displayName
                issue = null
            }
            is MicCorrectionValidation.Invalid -> {
                points = emptyList()
                displayName = name ?: MicCorrectionCsvValidator.DEFAULT_NAME
                issue = validation.issue
            }
        }
    }

    /** Loads an imported CSV file. Returns false and records [issue] when it is invalid. */
    fun loadImport(bytes: ByteArray, name: String?): Boolean =
        accept(MicCorrectionCsvValidator.validate(bytes, name))

    /** Text overload used by tests and by callers that already decoded the file. */
    fun loadImport(text: String, name: String?): Boolean =
        accept(MicCorrectionCsvValidator.validate(text, name))

    private fun accept(validation: MicCorrectionValidation): Boolean = when (validation) {
        is MicCorrectionValidation.Valid -> {
            resetDraft()
            points = validation.preview.curve.points
            displayName = validation.preview.displayName
            originalCsvText = validation.preview.csvText
            originalName = validation.preview.displayName
            issue = null
            dirty = false
            true
        }
        is MicCorrectionValidation.Invalid -> {
            issue = validation.issue
            false
        }
    }

    /** Opens the form to add a new point; false when the curve already has the maximum points. */
    fun beginAdd(): Boolean {
        if (!canAddPoint) return false
        editingIndex = null
        editing = true
        editError = null
        return true
    }

    /** Opens the form to edit [index]; false when the index does not exist. */
    fun beginEdit(index: Int): Boolean {
        if (index !in points.indices) return false
        editingIndex = index
        editing = true
        editError = null
        return true
    }

    fun cancelEdit() {
        editing = false
        editingIndex = null
        editError = null
    }

    /**
     * Parses and stores the form values. Accepts '.' or ',' as decimal
     * separator. Frequency must be within 1 Hz .. 48 kHz, gain finite, and the
     * frequency must not duplicate another point. Returns false and sets
     * [editError] when the input is rejected; the form stays open.
     */
    fun commit(hzText: String, gainText: String): Boolean {
        if (!editing) return false
        val hz = parseDecimal(hzText)
        if (hz == null || !hz.isFinite() || hz < MIN_FREQUENCY_HZ || hz > MAX_FREQUENCY_HZ) {
            editError = Issue.FREQUENCY_RANGE
            return false
        }
        val gain = parseDecimal(gainText)
        if (gain == null || !gain.isFinite() || gain < MIN_GAIN_DB || gain > MAX_GAIN_DB) {
            editError = Issue.GAIN_INVALID
            return false
        }
        val others = points.filterIndexed { index, _ -> index != editingIndex }
        if (others.any { it.frequencyHz == hz }) {
            editError = Issue.FREQUENCY_DUPLICATE
            return false
        }
        if (others.size >= MicCorrectionCurve.MAX_POINTS) {
            editError = Issue.TOO_MANY_POINTS
            return false
        }
        points = (others + MicCorrectionPoint(hz, gain)).sortedBy { it.frequencyHz }
        dirty = true
        editing = false
        editingIndex = null
        editError = null
        return true
    }

    /** Removes the point at [index]; the edit form closes if it was editing that point. */
    fun removePoint(index: Int): Boolean {
        if (index !in points.indices) return false
        points = points.filterIndexed { i, _ -> i != index }
        dirty = true
        val editingAt = editingIndex
        if (editing && editingAt == index) {
            cancelEdit()
        } else if (editingAt != null && editingAt > index) {
            editingIndex = editingAt - 1
        }
        return true
    }

    /**
     * Canonical CSV text for the current points. When nothing was edited since
     * the curve was loaded or imported, the exact original CSV text is kept so
     * its SHA-256 identity does not change.
     */
    fun csvText(): String {
        val original = originalCsvText
        if (!dirty && original != null &&
            MicCorrectionCsvValidator.validate(original, originalName) is MicCorrectionValidation.Valid
        ) {
            return original
        }
        return buildString {
            append(HEADER)
            append('\n')
            for (point in points) {
                append(formatNumber(point.frequencyHz))
                append(',')
                append(formatNumber(point.gainDb))
                append('\n')
            }
        }
    }

    /** Parses the current CSV for the curve preview, or null while it is not a valid curve. */
    fun curveOrNull(): MicCorrectionCurve? {
        if (!canApply) return null
        return runCatching { MicCorrectionCurve.parseCsv(csvText()) }.getOrNull()
    }

    /**
     * Pending configuration update, or null when no valid curve is available.
     * The generated CSV is validated again so callers can never commit text
     * the existing import path would reject.
     */
    fun toUpdate(): MicCorrectionUpdate? {
        if (!dirty) {
            val original = originalCsvText ?: return null
            val validation = MicCorrectionCsvValidator.validate(original, originalName)
            if (validation !is MicCorrectionValidation.Valid) return null
            return MicCorrectionUpdate(
                micCorrectionEnabled = true,
                micCorrectionCsv = validation.preview.csvText,
                micCorrectionName = validation.preview.displayName,
            )
        }
        if (!canApply) return null
        val validation = MicCorrectionCsvValidator.validate(csvText(), displayName)
        if (validation !is MicCorrectionValidation.Valid) return null
        return MicCorrectionUpdate(
            micCorrectionEnabled = true,
            micCorrectionCsv = validation.preview.csvText,
            micCorrectionName = validation.preview.displayName,
        )
    }

    private fun resetDraft() {
        editing = false
        editingIndex = null
        editError = null
    }

    companion object {
        const val MIN_FREQUENCY_HZ = 1f
        const val MAX_FREQUENCY_HZ = 48_000f
        const val MIN_GAIN_DB = -120f
        const val MAX_GAIN_DB = 120f
        const val HEADER = "frequency_hz,gain_db"

        /** Parses a user-entered decimal number using '.' or ',' as separator. */
        fun parseDecimal(raw: String?): Float? =
            raw?.trim()?.replace(',', '.')?.toFloatOrNull()

        /** Locale-independent number text; trims trailing zeros and normalizes -0. */
        fun formatNumber(value: Float): String {
            var text = String.format(Locale.US, "%.4f", value)
            if (text.contains('.')) {
                text = text.trimEnd('0').trimEnd('.')
            }
            return if (text == "-0") "0" else text
        }
    }
}
