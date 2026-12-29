package dev.spectralog.app

/**
 * Pure evaluation model for the first-run / on-demand device capability check.
 *
 * Everything in this file is Android-free so the classification, evidence,
 * next-action and first-run decisions can be JVM-tested. Android probes live in
 * `CapabilityProbes.kt` and only produce the outcome values below.
 */

/** Status reported for one capability row. */
enum class CapabilityStatus {
    /** The check passed on this device. */
    SUPPORTED,

    /** The requested option is unavailable, but the app has a working fallback. */
    FALLBACK,

    /** The device rejected the option or it cannot be used. */
    UNSUPPORTED,

    /** A runtime permission needed for the check is not granted. */
    DENIED,

    /** The check could not establish a result. */
    UNVERIFIED,

    /** The probe ran on an emulator, so hardware support is not established. */
    EMULATOR_ONLY,

    /** The check does not apply to this device or Android version. */
    NOT_APPLICABLE,
}

/** One check row subject. Audio rows are per preset and per offered rate. */
sealed interface CapabilitySubject {
    data object MicrophonePermission : CapabilitySubject
    data class AudioSource(val preset: AudioSourcePreset) : CapabilitySubject
    data class SampleRate(val hz: Int) : CapabilitySubject
    data class InputDevice(val deviceId: Int, val label: String) : CapabilitySubject
    data object NativeFft : CapabilitySubject
    data object Storage : CapabilitySubject
    data object Notifications : CapabilitySubject
    data object ScreenWake : CapabilitySubject
    data object Display : CapabilitySubject
}

/** What the real `AudioRecord` probe observed for one source preset. */
sealed interface SourceProbeOutcome {
    /** Initialized with the requested preset; the handle was released. */
    data object Initialized : SourceProbeOutcome

    /** The requested preset failed and initialization fell back to DEFAULT. */
    data object FallbackToDefault : SourceProbeOutcome

    /** Neither the requested preset nor DEFAULT initialized. */
    data class Failed(val detail: String?) : SourceProbeOutcome

    /** The probe itself could not complete (unexpected exception). */
    data class Error(val detail: String?) : SourceProbeOutcome

    /** Not attempted, for example because RECORD_AUDIO is not granted. */
    data object NotTested : SourceProbeOutcome
}

/** What the real `AudioRecord` probe observed for one offered sample rate. */
sealed interface RateProbeOutcome {
    /** Initialized at this rate; the handle was released. */
    data object Initialized : RateProbeOutcome

    /** The device did not initialize `AudioRecord` at this rate. */
    data class Rejected(val detail: String?) : RateProbeOutcome

    /** The probe itself could not complete (unexpected exception). */
    data class Error(val detail: String?) : RateProbeOutcome

    /** Not attempted, for example because RECORD_AUDIO is not granted. */
    data object NotTested : RateProbeOutcome
}

/**
 * What the input-device probe observed for one selectable capture route.
 *
 * Routes that fail or do not answer within the probe timeout are disabled so
 * the user can never pick them again and hang capture on this device.
 */
sealed interface InputProbeOutcome {
    /** Initialized through the requested route; the handle was released. */
    data object Initialized : InputProbeOutcome

    /** The route rejected initialization or could not be preferred. */
    data class Failed(val detail: String?) : InputProbeOutcome

    /** The route did not answer within the probe timeout and was disabled. */
    data object TimedOut : InputProbeOutcome

    /** Not attempted, for example because RECORD_AUDIO is not granted. */
    data object NotTested : InputProbeOutcome
}

/** Native PFFFT library availability and setup result. */
sealed interface NativeFftOutcome {
    data object Available : NativeFftOutcome
    data class LibraryUnavailable(val detail: String?) : NativeFftOutcome
    data class SetupFailed(val detail: String?) : NativeFftOutcome
    data class Error(val detail: String?) : NativeFftOutcome
}

/** Captures destination write test and free space result. */
sealed interface StorageProbeOutcome {
    data class Ready(val destination: String, val freeBytes: Long?) : StorageProbeOutcome
    data class NotWritable(val destination: String?, val detail: String?) : StorageProbeOutcome
    data class Error(val detail: String?) : StorageProbeOutcome
}

/** POST_NOTIFICATIONS permission result. */
sealed interface NotificationProbeOutcome {
    data object Granted : NotificationProbeOutcome
    data object Denied : NotificationProbeOutcome
    data object NotRequired : NotificationProbeOutcome
}

/** Display refresh information. */
sealed interface DisplayProbeOutcome {
    data class Available(val hz: Float, val modesHz: List<Float> = emptyList()) : DisplayProbeOutcome
    data class Unavailable(val detail: String? = null) : DisplayProbeOutcome
}

data class SourceProbe(val preset: AudioSourcePreset, val outcome: SourceProbeOutcome)

data class RateProbe(val hz: Int, val outcome: RateProbeOutcome)

data class InputProbe(val deviceId: Int, val label: String, val outcome: InputProbeOutcome)

/** Raw outcome of one capability probe run. */
data class CapabilityProbeResult(
    val isEmulator: Boolean,
    val microphonePermissionGranted: Boolean,
    val sources: List<SourceProbe>,
    val rates: List<RateProbe>,
    val nativeFft: NativeFftOutcome,
    val storage: StorageProbeOutcome,
    val notifications: NotificationProbeOutcome,
    val keepScreenOn: Boolean,
    val display: DisplayProbeOutcome,
    val inputs: List<InputProbe> = emptyList(),
)

/** Evidence shown for a row; wording is selected by the UI text layer. */
sealed interface CapabilityEvidence {
    data object PermissionGranted : CapabilityEvidence
    data object PermissionDenied : CapabilityEvidence
    data class SourceInitialized(val hz: Int) : CapabilityEvidence
    data class SourceFallback(val hz: Int) : CapabilityEvidence
    data class SourceFailed(val detail: String?) : CapabilityEvidence
    data class RateInitialized(val hz: Int) : CapabilityEvidence
    data class RateRejected(val hz: Int, val detail: String?) : CapabilityEvidence
    data class InputInitialized(val hz: Int) : CapabilityEvidence
    data class InputFailed(val label: String, val detail: String?) : CapabilityEvidence
    data class InputTimedOut(val label: String) : CapabilityEvidence
    data object NativeAvailable : CapabilityEvidence
    data class NativeUnavailable(val detail: String?) : CapabilityEvidence
    data class NativeSetupFailed(val detail: String?) : CapabilityEvidence
    data class StorageReady(val destination: String, val freeBytes: Long) : CapabilityEvidence
    data class StorageFreeUnknown(val destination: String) : CapabilityEvidence
    data class StorageNoSpace(val destination: String) : CapabilityEvidence
    data class StorageNotWritable(val destination: String?, val detail: String?) : CapabilityEvidence
    data object NotificationGranted : CapabilityEvidence
    data object NotificationDenied : CapabilityEvidence
    data object NotificationNotRequired : CapabilityEvidence
    data object ScreenWakeEnabled : CapabilityEvidence
    data object ScreenWakeDisabled : CapabilityEvidence
    data class DisplayRefresh(val hz: Float, val modesHz: List<Float>) : CapabilityEvidence
    data class DisplayUnavailable(val detail: String?) : CapabilityEvidence
    data class ProbeFailed(val detail: String?) : CapabilityEvidence
}

/** Suggested next action for a row; never applies a setting by itself. */
enum class CapabilityAction {
    NONE,
    GRANT_MICROPHONE_PERMISSION,
    TRY_ANOTHER_SOURCE,
    CHOOSE_SUPPORTED_RATE,
    RECHECK_STORAGE,
    GRANT_NOTIFICATIONS,
    ENABLE_SCREEN_WAKE,
    VERIFY_ON_PHYSICAL_DEVICE,
    RE_RUN,
}

data class CapabilityRow(
    val subject: CapabilitySubject,
    val status: CapabilityStatus,
    val evidence: CapabilityEvidence,
    val action: CapabilityAction,
)

/** Evaluated rows in display order, with status counts for the summary line. */
data class CapabilityReport(val rows: List<CapabilityRow>) {
    fun count(status: CapabilityStatus): Int = rows.count { it.status == status }

    /** Counts in [CapabilityStatus] declaration order for the summary template. */
    fun statusCounts(): List<Int> = CapabilityStatus.entries.map { count(it) }
}

/**
 * Classifies probe outcomes into rows. The same probe outcomes always map to the
 * same status/evidence/action so no preference or capture setting is touched.
 */
object CapabilityCheckEvaluator {
    /** Rate used for the per-preset `AudioRecord` probe (the app default). */
    const val SOURCE_PROBE_RATE_HZ: Int = 48000

    /** Sample rates offered by the settings UI. */
    val SAMPLE_RATES: List<Int> = listOf(8000, 16000, 44100, 48000, 96000)

    fun evaluate(result: CapabilityProbeResult): CapabilityReport {
        val rows = ArrayList<CapabilityRow>()
        rows += permissionRow(result)
        for (probe in result.sources) rows += sourceRow(result, probe)
        for (probe in result.rates) rows += rateRow(result, probe)
        for (probe in result.inputs) rows += inputRow(result, probe)
        rows += nativeRow(result.nativeFft)
        rows += storageRow(result.storage)
        rows += notificationRow(result.notifications)
        rows += screenWakeRow(result.keepScreenOn)
        rows += displayRow(result)
        return CapabilityReport(rows)
    }

    /** Probe rate shared by the per-route input probe. */
    const val INPUT_PROBE_RATE_HZ: Int = SOURCE_PROBE_RATE_HZ

    private fun inputRow(result: CapabilityProbeResult, probe: InputProbe): CapabilityRow {
        val subject = CapabilitySubject.InputDevice(probe.deviceId, probe.label)
        if (!result.microphonePermissionGranted) {
            return CapabilityRow(
                subject = subject,
                status = CapabilityStatus.DENIED,
                evidence = CapabilityEvidence.PermissionDenied,
                action = CapabilityAction.GRANT_MICROPHONE_PERMISSION,
            )
        }
        val row = when (probe.outcome) {
            InputProbeOutcome.Initialized -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.InputInitialized(INPUT_PROBE_RATE_HZ),
                action = CapabilityAction.NONE,
            )
            is InputProbeOutcome.Failed -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNSUPPORTED,
                evidence = CapabilityEvidence.InputFailed(probe.label, probe.outcome.detail),
                action = CapabilityAction.NONE,
            )
            InputProbeOutcome.TimedOut -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNSUPPORTED,
                evidence = CapabilityEvidence.InputTimedOut(probe.label),
                action = CapabilityAction.NONE,
            )
            InputProbeOutcome.NotTested -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(null),
                action = CapabilityAction.RE_RUN,
            )
        }
        return emulatorOnlyIfNeeded(result.isEmulator, row, row.status == CapabilityStatus.UNVERIFIED)
    }

    private fun permissionRow(result: CapabilityProbeResult): CapabilityRow =
        if (result.microphonePermissionGranted) {
            CapabilityRow(
                subject = CapabilitySubject.MicrophonePermission,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.PermissionGranted,
                action = CapabilityAction.NONE,
            )
        } else {
            CapabilityRow(
                subject = CapabilitySubject.MicrophonePermission,
                status = CapabilityStatus.DENIED,
                evidence = CapabilityEvidence.PermissionDenied,
                action = CapabilityAction.GRANT_MICROPHONE_PERMISSION,
            )
        }

    private fun sourceRow(result: CapabilityProbeResult, probe: SourceProbe): CapabilityRow {
        val subject = CapabilitySubject.AudioSource(probe.preset)
        if (!result.microphonePermissionGranted) {
            return CapabilityRow(
                subject = subject,
                status = CapabilityStatus.DENIED,
                evidence = CapabilityEvidence.PermissionDenied,
                action = CapabilityAction.GRANT_MICROPHONE_PERMISSION,
            )
        }
        val row = when (val outcome = probe.outcome) {
            SourceProbeOutcome.Initialized -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.SourceInitialized(SOURCE_PROBE_RATE_HZ),
                action = CapabilityAction.NONE,
            )
            SourceProbeOutcome.FallbackToDefault -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.FALLBACK,
                evidence = CapabilityEvidence.SourceFallback(SOURCE_PROBE_RATE_HZ),
                action = CapabilityAction.TRY_ANOTHER_SOURCE,
            )
            is SourceProbeOutcome.Failed -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNSUPPORTED,
                evidence = CapabilityEvidence.SourceFailed(outcome.detail),
                action = CapabilityAction.TRY_ANOTHER_SOURCE,
            )
            is SourceProbeOutcome.Error -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(outcome.detail),
                action = CapabilityAction.RE_RUN,
            )
            SourceProbeOutcome.NotTested -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(null),
                action = CapabilityAction.RE_RUN,
            )
        }
        return emulatorOnlyIfNeeded(result.isEmulator, row, row.status == CapabilityStatus.UNVERIFIED)
    }

    private fun rateRow(result: CapabilityProbeResult, probe: RateProbe): CapabilityRow {
        val subject = CapabilitySubject.SampleRate(probe.hz)
        if (!result.microphonePermissionGranted) {
            return CapabilityRow(
                subject = subject,
                status = CapabilityStatus.DENIED,
                evidence = CapabilityEvidence.PermissionDenied,
                action = CapabilityAction.GRANT_MICROPHONE_PERMISSION,
            )
        }
        val row = when (val outcome = probe.outcome) {
            RateProbeOutcome.Initialized -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.RateInitialized(probe.hz),
                action = CapabilityAction.NONE,
            )
            is RateProbeOutcome.Rejected -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNSUPPORTED,
                evidence = CapabilityEvidence.RateRejected(probe.hz, outcome.detail),
                action = CapabilityAction.CHOOSE_SUPPORTED_RATE,
            )
            is RateProbeOutcome.Error -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(outcome.detail),
                action = CapabilityAction.RE_RUN,
            )
            RateProbeOutcome.NotTested -> CapabilityRow(
                subject = subject,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(null),
                action = CapabilityAction.RE_RUN,
            )
        }
        return emulatorOnlyIfNeeded(result.isEmulator, row, row.status == CapabilityStatus.UNVERIFIED)
    }

    private fun emulatorOnlyIfNeeded(
        isEmulator: Boolean,
        row: CapabilityRow,
        unverified: Boolean,
    ): CapabilityRow {
        if (!isEmulator || unverified) return row
        return row.copy(
            status = CapabilityStatus.EMULATOR_ONLY,
            action = CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE,
        )
    }

    private fun nativeRow(outcome: NativeFftOutcome): CapabilityRow =
        when (outcome) {
            NativeFftOutcome.Available -> CapabilityRow(
                subject = CapabilitySubject.NativeFft,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.NativeAvailable,
                action = CapabilityAction.NONE,
            )
            is NativeFftOutcome.LibraryUnavailable -> CapabilityRow(
                subject = CapabilitySubject.NativeFft,
                status = CapabilityStatus.FALLBACK,
                evidence = CapabilityEvidence.NativeUnavailable(outcome.detail),
                action = CapabilityAction.NONE,
            )
            is NativeFftOutcome.SetupFailed -> CapabilityRow(
                subject = CapabilitySubject.NativeFft,
                status = CapabilityStatus.FALLBACK,
                evidence = CapabilityEvidence.NativeSetupFailed(outcome.detail),
                action = CapabilityAction.NONE,
            )
            is NativeFftOutcome.Error -> CapabilityRow(
                subject = CapabilitySubject.NativeFft,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(outcome.detail),
                action = CapabilityAction.RE_RUN,
            )
        }

    private fun storageRow(outcome: StorageProbeOutcome): CapabilityRow =
        when (outcome) {
            is StorageProbeOutcome.Ready -> {
                val free = outcome.freeBytes
                when {
                    free == null -> CapabilityRow(
                        subject = CapabilitySubject.Storage,
                        status = CapabilityStatus.UNVERIFIED,
                        evidence = CapabilityEvidence.StorageFreeUnknown(outcome.destination),
                        action = CapabilityAction.RECHECK_STORAGE,
                    )
                    free <= 0L -> CapabilityRow(
                        subject = CapabilitySubject.Storage,
                        status = CapabilityStatus.UNSUPPORTED,
                        evidence = CapabilityEvidence.StorageNoSpace(outcome.destination),
                        action = CapabilityAction.RECHECK_STORAGE,
                    )
                    else -> CapabilityRow(
                        subject = CapabilitySubject.Storage,
                        status = CapabilityStatus.SUPPORTED,
                        evidence = CapabilityEvidence.StorageReady(outcome.destination, free),
                        action = CapabilityAction.NONE,
                    )
                }
            }
            is StorageProbeOutcome.NotWritable -> CapabilityRow(
                subject = CapabilitySubject.Storage,
                status = CapabilityStatus.UNSUPPORTED,
                evidence = CapabilityEvidence.StorageNotWritable(outcome.destination, outcome.detail),
                action = CapabilityAction.RECHECK_STORAGE,
            )
            is StorageProbeOutcome.Error -> CapabilityRow(
                subject = CapabilitySubject.Storage,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.ProbeFailed(outcome.detail),
                action = CapabilityAction.RECHECK_STORAGE,
            )
        }

    private fun notificationRow(outcome: NotificationProbeOutcome): CapabilityRow =
        when (outcome) {
            NotificationProbeOutcome.Granted -> CapabilityRow(
                subject = CapabilitySubject.Notifications,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.NotificationGranted,
                action = CapabilityAction.NONE,
            )
            NotificationProbeOutcome.Denied -> CapabilityRow(
                subject = CapabilitySubject.Notifications,
                status = CapabilityStatus.DENIED,
                evidence = CapabilityEvidence.NotificationDenied,
                action = CapabilityAction.GRANT_NOTIFICATIONS,
            )
            NotificationProbeOutcome.NotRequired -> CapabilityRow(
                subject = CapabilitySubject.Notifications,
                status = CapabilityStatus.NOT_APPLICABLE,
                evidence = CapabilityEvidence.NotificationNotRequired,
                action = CapabilityAction.NONE,
            )
        }

    private fun screenWakeRow(enabled: Boolean): CapabilityRow =
        if (enabled) {
            CapabilityRow(
                subject = CapabilitySubject.ScreenWake,
                status = CapabilityStatus.SUPPORTED,
                evidence = CapabilityEvidence.ScreenWakeEnabled,
                action = CapabilityAction.NONE,
            )
        } else {
            CapabilityRow(
                subject = CapabilitySubject.ScreenWake,
                status = CapabilityStatus.FALLBACK,
                evidence = CapabilityEvidence.ScreenWakeDisabled,
                action = CapabilityAction.ENABLE_SCREEN_WAKE,
            )
        }

    private fun displayRow(result: CapabilityProbeResult): CapabilityRow =
        when (val outcome = result.display) {
            is DisplayProbeOutcome.Available -> {
                val row = CapabilityRow(
                    subject = CapabilitySubject.Display,
                    status = CapabilityStatus.SUPPORTED,
                    evidence = CapabilityEvidence.DisplayRefresh(outcome.hz, outcome.modesHz),
                    action = CapabilityAction.NONE,
                )
                emulatorOnlyIfNeeded(result.isEmulator, row, unverified = false)
            }
            is DisplayProbeOutcome.Unavailable -> CapabilityRow(
                subject = CapabilitySubject.Display,
                status = CapabilityStatus.UNVERIFIED,
                evidence = CapabilityEvidence.DisplayUnavailable(outcome.detail),
                action = CapabilityAction.RE_RUN,
            )
        }

    /** Builds an outcome list for every offered preset; used by probes and tests. */
    fun sourceProbes(
        presets: List<AudioSourcePreset>,
        outcomeFor: (AudioSourcePreset) -> SourceProbeOutcome,
    ): List<SourceProbe> = presets.map { SourceProbe(it, outcomeFor(it)) }

    /** Builds an outcome list for every offered rate; used by probes and tests. */
    fun rateProbes(outcomeFor: (Int) -> RateProbeOutcome): List<RateProbe> =
        SAMPLE_RATES.map { RateProbe(it, outcomeFor(it)) }

    /** Builds an outcome list for the discovered input routes. */
    fun inputProbes(
        devices: List<InputDeviceInfo>,
        outcomeFor: (InputDeviceInfo) -> InputProbeOutcome,
    ): List<InputProbe> = devices.map { InputProbe(it.id, it.label, outcomeFor(it)) }
}

/**
 * Display ordering for the capability report: items that need attention come
 * first so unsupported inputs are not buried below working ones.
 */
object CapabilityDisplay {
    private val PRIORITY = listOf(
        CapabilityStatus.UNSUPPORTED,
        CapabilityStatus.DENIED,
        CapabilityStatus.EMULATOR_ONLY,
        CapabilityStatus.UNVERIFIED,
        CapabilityStatus.FALLBACK,
        CapabilityStatus.NOT_APPLICABLE,
        CapabilityStatus.SUPPORTED,
    )

    fun order(rows: List<CapabilityRow>): List<CapabilityRow> =
        rows.sortedBy { PRIORITY.indexOf(it.status).let { i -> if (i < 0) PRIORITY.size else i } }

    /** True for statuses that indicate something is not working as requested. */
    fun isUnsupported(status: CapabilityStatus): Boolean =
        status == CapabilityStatus.UNSUPPORTED || status == CapabilityStatus.DENIED

    /** True for statuses that indicate the capability works on this device. */
    fun isSupported(status: CapabilityStatus): Boolean = status == CapabilityStatus.SUPPORTED
}

/** Heuristic emulator detection kept pure for JVM tests. */
object EmulatorDetector {
    fun isEmulator(
        fingerprint: String,
        model: String,
        product: String,
        hardware: String,
        manufacturer: String,
        brand: String,
        device: String,
    ): Boolean {
        val fp = fingerprint.lowercase()
        if (fp.startsWith("generic") || fp.startsWith("unknown") || fp.contains("emulator")) {
            return true
        }
        val values = listOf(model, product, hardware, manufacturer, brand, device)
            .map { it.lowercase() }
        return values.any { value ->
            value.contains("generic") ||
                value.contains("emulator") ||
                value.contains("sdk") ||
                value.contains("vbox") ||
                value.contains("android-x86") ||
                value == "goldfish" ||
                value == "ranchu"
        }
    }
}

/** Remembered first-run completion, abstracted for JVM tests. */
interface CapabilityCheckStore {
    fun isCompleted(): Boolean
    fun markCompleted()
}

/** Pure first-run prompt decision and skip/run bookkeeping. */
object CapabilityFirstRun {
    /**
     * Shows the one-time prompt only in the normal analyzer screen when it has
     * not been completed and no other modal flow is running. A skipped prompt
     * marks completion so the app never nags on later launches.
     */
    fun shouldPrompt(
        completed: Boolean,
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = !completed &&
        !tunerMode &&
        !blackoutActive &&
        !dialogShowing &&
        !permissionRequestInFlight
}

/** Controller for the one-time prompt: both skip and run mark it answered. */
class CapabilityFirstRunPrompt(private val store: CapabilityCheckStore) {
    fun shouldShow(
        tunerMode: Boolean,
        blackoutActive: Boolean,
        dialogShowing: Boolean,
        permissionRequestInFlight: Boolean,
    ): Boolean = CapabilityFirstRun.shouldPrompt(
        completed = store.isCompleted(),
        tunerMode = tunerMode,
        blackoutActive = blackoutActive,
        dialogShowing = dialogShowing,
        permissionRequestInFlight = permissionRequestInFlight,
    )

    /** Records completion for a Skip, back press or outside dismissal. */
    fun dismiss() {
        store.markCompleted()
    }

    /** Records completion and opens the check. */
    fun runCheck(onOpen: () -> Unit) {
        store.markCompleted()
        onOpen()
    }
}

/** Resource-layer text for capability rows, kept abstract for JVM tests. */
interface CapabilityStrings {
    fun rowTitle(subject: CapabilitySubject): String
    fun statusLabel(status: CapabilityStatus): String
    fun evidenceText(evidence: CapabilityEvidence): String
    fun actionText(action: CapabilityAction): String
    fun nextLine(action: String): String
}

data class CapabilityRowText(
    val title: String,
    val status: String,
    val evidence: String,
    val nextAction: String,
)

/** Selects title/status/evidence/next-action text for each row. */
object CapabilityTextFormatter {
    fun format(row: CapabilityRow, strings: CapabilityStrings): CapabilityRowText =
        CapabilityRowText(
            title = strings.rowTitle(row.subject),
            status = strings.statusLabel(row.status),
            evidence = strings.evidenceText(row.evidence),
            nextAction = strings.nextLine(strings.actionText(row.action)),
        )

    fun formatAll(report: CapabilityReport, strings: CapabilityStrings): List<CapabilityRowText> =
        report.rows.map { format(it, strings) }
}
