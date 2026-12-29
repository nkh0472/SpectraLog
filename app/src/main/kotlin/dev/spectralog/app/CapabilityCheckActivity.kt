package dev.spectralog.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import dev.spectralog.R
import java.util.Locale

/**
 * First-run / on-demand device capability check.
 *
 * Probes run on a short background thread, never start recording, release every
 * audio handle immediately and only touch one temporary probe file that is
 * removed. The activity can be re-run at any time and never changes settings.
 */
class CapabilityCheckActivity : LocalizedActivity() {
    private var summary: TextView? = null
    private var rowsContainer: LinearLayout? = null
    private var statusText: TextView? = null
    private var progress: ProgressBar? = null
    private var runButton: Button? = null
    private var grantButton: Button? = null
    private var running = false
    private var destroyed = false
    private var generation = 0
    private var probeThread: Thread? = null
    private val benchmark = BenchmarkRunner(this)
    private lateinit var text: AndroidCapabilityStrings
    private var maxFrameRateDetails: LinearLayout? = null
    private var maxFrameRateToggle: LinearLayout? = null
    private var maxFrameRateChevron: TextView? = null
    private var maxFrameRateValue: TextView? = null
    private var maxFrameRateSeek: SeekBar? = null
    private var maxFrameRateMaxFps = FrameRateCap.FALLBACK_MAX_FPS
    private var maxFrameRateUpdating = false
    private var maxFrameRateExpanded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        text = AndroidCapabilityStrings(this)
        buildUi()
        runChecks()
    }

    override fun onResume() {
        super.onResume()
        if (recreateIfLocaleStale()) return
    }

    override fun onDestroy() {
        destroyed = true
        generation++
        probeThread?.interrupt()
        probeThread = null
        benchmark.destroy()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MICROPHONE) runChecks()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(this, res)

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        toolbar.addView(TextView(this).apply {
            text = getString(R.string.title_capability_check)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toolbar.addView(Button(this).apply {
            text = getString(R.string.action_done)
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isAllCaps = false
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = null
            stateListAnimator = null
            setOnClickListener { finish() }
        })
        root.addView(toolbar)

        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(20))
        }
        scroll.addView(list)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        list.addView(TextView(this).apply {
            text = getString(R.string.capability_intro)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })

        val progressBar = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        progress = progressBar
        list.addView(progressBar)

        list.addView(TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
            statusText = this
        })

        list.addView(actionButton(R.string.capability_rerun) { runChecks() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            runButton = this
        })

        list.addView(actionButton(R.string.capability_grant_microphone) {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQ_MICROPHONE,
            )
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            visibility = View.GONE
            grantButton = this
        })

        list.addView(TextView(this).apply {
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(10), 0, dp(4))
            summary = this
        })

        list.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            rowsContainer = this
        })

        list.addView(TextView(this).apply {
            text = getString(R.string.capability_guidance)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(14), 0, dp(4))
        })

        list.addView(actionButton(R.string.capability_open_validation) {
            openValidationGuidance()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        })

        // The performance benchmark used to live in Settings; it is now part
        // of the device check screen so all device/performance tools sit together.
        list.addView(TextView(this).apply {
            text = getString(R.string.pref_benchmark)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(16), 0, dp(4))
        })
        list.addView(TextView(this).apply {
            text = getString(R.string.benchmark_note)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        list.addView(actionButton(R.string.benchmark_run) { benchmark.start() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        })

        list.addView(buildMaxFrameRateSection())

        setContentView(root)
        UiTheme.applySystemBars(this, root)
    }

    /**
     * Display-rate cap control. Kept collapsed so the page stays a submenu-like
     * list; the value is read from and stored to [AppPrefs].
     */
    private fun buildMaxFrameRateSection(): View {
        maxFrameRateMaxFps = deviceMaxFrameRateHz()
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(18), 0, 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.capability_frame_rate_title)
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(this).apply {
            setTextColor(color(R.color.accent))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), 0, dp(6), 0)
        }
        header.addView(valueView)
        val chevronView = TextView(this).apply {
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        header.addView(chevronView)
        section.addView(header)
        maxFrameRateToggle = header
        maxFrameRateValue = valueView
        maxFrameRateChevron = chevronView

        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        details.addView(TextView(this).apply {
            text = getString(R.string.capability_frame_rate_note, maxFrameRateMaxFps)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        val seek = SeekBar(this).apply {
            max = FrameRateCap.PROGRESS_MAX
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        details.addView(seek, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        val scale = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scale.addView(TextView(this).apply {
            text = getString(R.string.capability_frame_rate_scale_min)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        scale.addView(TextView(this).apply {
            text = getString(R.string.capability_frame_rate_unlimited)
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        details.addView(scale)
        section.addView(details)
        maxFrameRateDetails = details
        maxFrameRateSeek = seek

        val stored = AppPrefs.maxFrameRateHz(this)
        val progress = FrameRateCap.progressForStored(stored, maxFrameRateMaxFps)
        maxFrameRateUpdating = true
        seek.progress = progress
        maxFrameRateUpdating = false
        val normalized = FrameRateCap.capForProgress(progress, maxFrameRateMaxFps)
        if (normalized != stored) AppPrefs.storeMaxFrameRateHz(this, normalized)
        applyMaxFrameRateValue(normalized)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progressValue: Int, fromUser: Boolean) {
                if (!fromUser || maxFrameRateUpdating) return
                if (progressValue > FrameRateCap.LIMITED_MAX_PROGRESS &&
                    progressValue < FrameRateCap.PROGRESS_MAX
                ) {
                    // Snap across the unlimited zone so the right end is clean.
                    maxFrameRateUpdating = true
                    bar?.progress = FrameRateCap.PROGRESS_MAX
                    maxFrameRateUpdating = false
                }
                val cap = FrameRateCap.capForProgress(
                    bar?.progress ?: FrameRateCap.PROGRESS_MAX,
                    maxFrameRateMaxFps,
                )
                AppPrefs.storeMaxFrameRateHz(this@CapabilityCheckActivity, cap)
                applyMaxFrameRateValue(cap)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) = Unit

            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
        header.setOnClickListener { setMaxFrameRateExpanded(!maxFrameRateExpanded) }
        setMaxFrameRateExpanded(false)
        return section
    }

    private fun setMaxFrameRateExpanded(expanded: Boolean) {
        maxFrameRateExpanded = expanded
        maxFrameRateDetails?.visibility = if (expanded) View.VISIBLE else View.GONE
        maxFrameRateChevron?.text = if (expanded) "▾" else "▸"
        updateMaxFrameRateToggleLabel()
    }

    private fun applyMaxFrameRateValue(hz: Int) {
        val label = frameRateLabel(hz)
        maxFrameRateValue?.text = label
        maxFrameRateSeek?.contentDescription = getString(R.string.capability_frame_rate_a11y, label)
        updateMaxFrameRateToggleLabel()
    }

    private fun updateMaxFrameRateToggleLabel() {
        val label = frameRateLabel(currentMaxFrameRate())
        val state = getString(
            if (maxFrameRateExpanded) R.string.capability_frame_rate_expanded
            else R.string.capability_frame_rate_collapsed,
        )
        maxFrameRateToggle?.contentDescription = getString(
            R.string.capability_frame_rate_a11y,
            label,
        ) + ". " + state
    }

    private fun currentMaxFrameRate(): Int = AppPrefs.maxFrameRateHz(this)

    private fun frameRateLabel(hz: Int): String =
        if (hz <= 0) {
            getString(R.string.capability_frame_rate_unlimited)
        } else {
            getString(R.string.capability_frame_rate_value_fps, hz)
        }

    private fun deviceMaxFrameRateHz(): Int {
        val display = runCatching {
            getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
        val current = display?.let { runCatching { it.refreshRate }.getOrNull() }
        val modes = display?.let {
            runCatching { it.supportedModes.map { mode -> mode.refreshRate } }
                .getOrDefault(emptyList())
        } ?: emptyList()
        return FrameRateCap.deviceMaxFps(current, modes)
    }

    private fun actionButton(labelRes: Int, onClick: () -> Unit): Button = Button(this).apply {
        text = getString(labelRes)
        setTextColor(color(R.color.accent))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        isAllCaps = false
        minWidth = dp(48)
        minimumWidth = dp(48)
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(color(R.color.button_bg))
            setStroke(dp(1), color(R.color.button_stroke))
        }
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun runChecks() {
        if (running) return
        running = true
        val runGeneration = ++generation
        runButton?.isEnabled = false
        grantButton?.visibility = View.GONE
        progress?.visibility = View.VISIBLE
        statusText?.text = getString(R.string.capability_running)
        statusText?.visibility = View.VISIBLE
        summary?.text = ""
        rowsContainer?.removeAllViews()
        val probes = AndroidCapabilityProbes(applicationContext)
        val thread = Thread({
            val outcome = runCatching { probes.probe() }
            runOnUiThread {
                if (destroyed || runGeneration != generation) return@runOnUiThread
                running = false
                progress?.visibility = View.GONE
                runButton?.isEnabled = true
                outcome.fold(
                    onSuccess = { result ->
                        AppPrefs.markCapabilityCheckSeen(this@CapabilityCheckActivity)
                        applyCapabilityAvailability(this@CapabilityCheckActivity, result)
                        showReport(
                            report = CapabilityCheckEvaluator.evaluate(result),
                            microphoneGranted = result.microphonePermissionGranted,
                        )
                    },
                    onFailure = { error ->
                        statusText?.text = text.evidenceText(
                            CapabilityEvidence.ProbeFailed(
                                error.message ?: error.javaClass.simpleName,
                            ),
                        )
                        statusText?.visibility = View.VISIBLE
                    },
                )
            }
        }, "capability-check")
        probeThread = thread
        thread.start()
    }

    private fun showReport(report: CapabilityReport, microphoneGranted: Boolean) {
        statusText?.visibility = View.GONE
        val counts = report.statusCounts()
        summary?.text = getString(
            R.string.capability_summary,
            counts[0],
            counts[1],
            counts[2],
            counts[3],
            counts[4],
            counts[5],
            counts[6],
        )
        grantButton?.visibility = if (microphoneGranted) View.GONE else View.VISIBLE
        val container = rowsContainer ?: return
        container.removeAllViews()
        for (row in CapabilityDisplay.order(report.rows)) {
            container.addView(
                buildRow(
                    CapabilityTextFormatter.format(row, text),
                    statusColor(row.status),
                ),
            )
        }
    }

    private fun statusColor(status: CapabilityStatus): Int = when {
        CapabilityDisplay.isUnsupported(status) -> color(R.color.record_red)
        CapabilityDisplay.isSupported(status) -> color(R.color.capability_supported)
        status == CapabilityStatus.FALLBACK -> color(R.color.accent)
        else -> color(R.color.text_secondary)
    }

    private fun buildRow(row: CapabilityRowText, statusColor: Int): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(color(R.color.button_bg))
                setStroke(dp(1), color(R.color.button_stroke))
            }
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = row.title
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = row.status
            setTextColor(statusColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8), 0, 0, 0)
        })
        card.addView(header)
        card.addView(TextView(this).apply {
            text = row.evidence
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = row.nextAction
            setTextColor(color(R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, 0)
        })
        return card
    }

    private fun openValidationGuidance() {
        val opened = runCatching {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/nkh0472/SpectraLog/blob/main/docs/VALIDATION.md"),
                ),
            )
        }.isSuccess
        if (!opened) {
            Toast.makeText(this, R.string.capability_link_failed, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        private const val REQ_MICROPHONE = 200
    }
}

/** Resource-backed text for [CapabilityStrings]; JVM logic lives in CapabilityCheck.kt. */
class AndroidCapabilityStrings(private val context: Context) : CapabilityStrings {
    override fun rowTitle(subject: CapabilitySubject): String = when (subject) {
        CapabilitySubject.MicrophonePermission ->
            context.getString(R.string.capability_row_microphone_permission)
        is CapabilitySubject.AudioSource -> context.getString(
            R.string.capability_row_source,
            AppPrefs.sourceLabel(context, subject.preset),
        )
        is CapabilitySubject.SampleRate -> context.getString(
            R.string.capability_row_sample_rate,
            subject.hz,
        )
        is CapabilitySubject.InputDevice -> context.getString(
            R.string.capability_row_input_device,
            subject.label,
        )
        CapabilitySubject.NativeFft -> context.getString(R.string.capability_row_native_fft)
        CapabilitySubject.Storage -> context.getString(R.string.capability_row_storage)
        CapabilitySubject.Notifications -> context.getString(R.string.capability_row_notifications)
        CapabilitySubject.ScreenWake -> context.getString(R.string.capability_row_screen_wake)
        CapabilitySubject.Display -> context.getString(R.string.capability_row_display)
    }

    override fun statusLabel(status: CapabilityStatus): String = when (status) {
        CapabilityStatus.SUPPORTED -> context.getString(R.string.capability_status_supported)
        CapabilityStatus.FALLBACK -> context.getString(R.string.capability_status_fallback)
        CapabilityStatus.UNSUPPORTED -> context.getString(R.string.capability_status_unsupported)
        CapabilityStatus.DENIED -> context.getString(R.string.capability_status_denied)
        CapabilityStatus.UNVERIFIED -> context.getString(R.string.capability_status_unverified)
        CapabilityStatus.EMULATOR_ONLY -> context.getString(R.string.capability_status_emulator_only)
        CapabilityStatus.NOT_APPLICABLE -> context.getString(R.string.capability_status_not_applicable)
    }

    override fun evidenceText(evidence: CapabilityEvidence): String = when (evidence) {
        CapabilityEvidence.PermissionGranted ->
            context.getString(R.string.capability_evidence_permission_granted)
        CapabilityEvidence.PermissionDenied ->
            context.getString(R.string.capability_evidence_permission_denied)
        is CapabilityEvidence.SourceInitialized -> context.getString(
            R.string.capability_evidence_source_initialized,
            evidence.hz,
        )
        is CapabilityEvidence.SourceFallback -> context.getString(
            R.string.capability_evidence_source_fallback,
            evidence.hz,
        )
        is CapabilityEvidence.SourceFailed -> withDetail(
            context.getString(R.string.capability_evidence_source_failed),
            evidence.detail,
        )
        is CapabilityEvidence.RateInitialized -> context.getString(
            R.string.capability_evidence_rate_initialized,
            evidence.hz,
        )
        is CapabilityEvidence.RateRejected -> withDetail(
            context.getString(R.string.capability_evidence_rate_rejected, evidence.hz),
            evidence.detail,
        )
        is CapabilityEvidence.InputInitialized -> context.getString(
            R.string.capability_evidence_input_initialized,
            evidence.hz,
        )
        is CapabilityEvidence.InputFailed -> withDetail(
            context.getString(R.string.capability_evidence_input_failed),
            evidence.detail,
        )
        is CapabilityEvidence.InputTimedOut ->
            context.getString(R.string.capability_evidence_input_timed_out)
        CapabilityEvidence.NativeAvailable ->
            context.getString(R.string.capability_evidence_native_available)
        is CapabilityEvidence.NativeUnavailable -> withDetail(
            context.getString(R.string.capability_evidence_native_unavailable),
            evidence.detail,
        )
        is CapabilityEvidence.NativeSetupFailed -> withDetail(
            context.getString(R.string.capability_evidence_native_setup_failed),
            evidence.detail,
        )
        is CapabilityEvidence.StorageReady -> context.getString(
            R.string.capability_evidence_storage_ready,
            evidence.destination,
            StorageEstimate.formatDecimalMegabytes(evidence.freeBytes),
        )
        is CapabilityEvidence.StorageFreeUnknown -> context.getString(
            R.string.capability_evidence_storage_free_unknown,
            evidence.destination,
        )
        is CapabilityEvidence.StorageNoSpace -> context.getString(
            R.string.capability_evidence_storage_no_space,
            evidence.destination,
        )
        is CapabilityEvidence.StorageNotWritable -> withDetail(
            context.getString(R.string.capability_evidence_storage_not_writable),
            listOfNotNull(
                evidence.destination,
                evidence.detail?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" — ").takeIf { it.isNotEmpty() },
        )
        CapabilityEvidence.NotificationGranted ->
            context.getString(R.string.capability_evidence_notification_granted)
        CapabilityEvidence.NotificationDenied ->
            context.getString(R.string.capability_evidence_notification_denied)
        CapabilityEvidence.NotificationNotRequired ->
            context.getString(R.string.capability_evidence_notification_not_required)
        CapabilityEvidence.ScreenWakeEnabled ->
            context.getString(R.string.capability_evidence_screen_wake_enabled)
        CapabilityEvidence.ScreenWakeDisabled ->
            context.getString(R.string.capability_evidence_screen_wake_disabled)
        is CapabilityEvidence.DisplayRefresh -> {
            val hz = formatHz(evidence.hz)
            if (evidence.modesHz.isEmpty()) {
                context.getString(R.string.capability_evidence_display_refresh, hz)
            } else {
                context.getString(
                    R.string.capability_evidence_display_refresh_modes,
                    hz,
                    evidence.modesHz.joinToString(", ") { formatHz(it) },
                )
            }
        }
        is CapabilityEvidence.DisplayUnavailable -> withDetail(
            context.getString(R.string.capability_evidence_display_unavailable),
            evidence.detail,
        )
        is CapabilityEvidence.ProbeFailed -> withDetail(
            context.getString(R.string.capability_evidence_probe_failed),
            evidence.detail,
        )
    }

    override fun actionText(action: CapabilityAction): String = when (action) {
        CapabilityAction.NONE -> context.getString(R.string.capability_action_none)
        CapabilityAction.GRANT_MICROPHONE_PERMISSION ->
            context.getString(R.string.capability_action_grant_microphone)
        CapabilityAction.TRY_ANOTHER_SOURCE ->
            context.getString(R.string.capability_action_try_another_source)
        CapabilityAction.CHOOSE_SUPPORTED_RATE ->
            context.getString(R.string.capability_action_choose_supported_rate)
        CapabilityAction.RECHECK_STORAGE ->
            context.getString(R.string.capability_action_recheck_storage)
        CapabilityAction.GRANT_NOTIFICATIONS ->
            context.getString(R.string.capability_action_grant_notifications)
        CapabilityAction.ENABLE_SCREEN_WAKE ->
            context.getString(R.string.capability_action_enable_screen_wake)
        CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE ->
            context.getString(R.string.capability_action_verify_device)
        CapabilityAction.RE_RUN -> context.getString(R.string.capability_rerun)
    }

    override fun nextLine(action: String): String =
        context.getString(R.string.capability_row_next, action)

    private fun formatHz(hz: Float): String =
        String.format(Locale.getDefault(), "%.1f", hz)

    private fun withDetail(base: String, detail: String?): String {
        val value = detail?.trim()?.takeIf { it.isNotEmpty() } ?: return base
        return "$base ($value)"
    }
}
