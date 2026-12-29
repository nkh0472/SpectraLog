package dev.spectralog.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import dev.spectralog.R
import dev.spectralog.core.signal.HarmonicDecay
import dev.spectralog.core.signal.HarmonicDistribution
import dev.spectralog.core.signal.SignalToneGenerator
import dev.spectralog.core.signal.SignalWaveform
import java.util.Locale

/**
 * Reusable signal generator UI: custom frequency, six waveforms, harmonic count,
 * amplitude decay and harmonic distribution, plus an optional "pause listening"
 * toggle used by the floating overlay on the main screen. All synthesis lives in
 * [SignalToneGenerator]; this view validates input and drives [PcmStreamPlayer].
 */
class SignalGeneratorPanel @JvmOverloads constructor(
    context: Context,
    private val showListeningToggle: Boolean = false,
) : LinearLayout(context) {

    private fun getString(resId: Int): String = context.getString(resId)

    private fun getString(resId: Int, vararg args: Any): String = context.getString(resId, *args)

    private lateinit var frequencyInput: EditText
    private lateinit var harmonicSeek: SeekBar
    private lateinit var harmonicValue: TextView
    private lateinit var waveformField: TextView
    private lateinit var decayField: TextView
    private lateinit var oddCheck: CheckBox
    private lateinit var evenCheck: CheckBox
    private lateinit var playButton: Button
    private lateinit var statusView: TextView
    private var listeningButton: Button? = null
    private var updating = false
    private lateinit var panelScroll: SignalPanelScrollView

    private val player = PcmStreamPlayer(SIGNAL_SAMPLE_RATE, "SignalGenerator")

    private var waveform = SignalWaveform.SINE
    private var decay = HarmonicDecay.LINEAR
    private var oddWanted = true
    private var evenWanted = true

    /** True while monitoring is paused from the overlay toggle. */
    var listeningPaused: Boolean = false
        set(value) {
            field = value
            updateListeningButton()
        }

    /** Invoked after the generated-tone screen's pause-listening toggle flips. */
    var onListeningToggle: ((Boolean) -> Unit)? = null

    val isPlaying: Boolean get() = player.isPlaying

    private val waveformLabelRes = intArrayOf(
        R.string.tools_signal_wave_sine,
        R.string.tools_signal_wave_triangle,
        R.string.tools_signal_wave_sawtooth,
        R.string.tools_signal_wave_half_sine,
        R.string.tools_signal_wave_square,
        R.string.tools_signal_wave_half_square,
    )
    private val decayLabelRes = intArrayOf(
        R.string.tools_signal_decay_none,
        R.string.tools_signal_decay_linear,
        R.string.tools_signal_decay_quadratic,
        R.string.tools_signal_decay_exponential,
    )

    init {
        orientation = VERTICAL
        buildUi()
        updateOptionFields()
        updatePlayButton()
        updateListeningButton()
        showStopped()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        panelScroll = SignalPanelScrollView(context).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            // Compact vertical rhythm: the floating panel must not need most of
            // the screen, and a smaller height turns into scrolling, not clipping.
            setPadding(dp(12), dp(6), dp(12), dp(36))
        }
        // WRAP_CONTENT matters: a MATCH_PARENT child (FrameLayout's default)
        // would be re-measured to the viewport height when the panel wraps, so
        // the content could not scroll once the panel is shrunk.
        panelScroll.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(panelScroll)

        column.addView(fieldLabel(R.string.tools_signal_frequency_label))
        frequencyInput = buildInput(
            initial = DEFAULT_FREQUENCY_TEXT,
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
            maxLength = 7,
        )
        column.addView(frequencyInput)
        column.addView(hintText(R.string.tools_signal_frequency_hint))

        // The waveform picks the harmonic recipe, so it sits right under the
        // frequency it applies to instead of between the harmonic options.
        waveformField = optionField { pickWaveform() }
        column.addView(fieldLabel(R.string.tools_signal_waveform_label))
        column.addView(waveformField)

        column.addView(harmonicCountLabel())
        harmonicSeek = SeekBar(context).apply {
            max = SignalToneGenerator.MAX_HARMONIC_COUNT - SignalToneGenerator.MIN_HARMONIC_COUNT
            progress = SignalToneGenerator.DEFAULT_HARMONIC_COUNT - SignalToneGenerator.MIN_HARMONIC_COUNT
            contentDescription = getString(R.string.tools_signal_harmonics_label)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (updating) return
                    updateOptionFields()
                    restartIfPlaying()
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        column.addView(harmonicSeek, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(2) })
        column.addView(hintText(R.string.tools_signal_harmonics_hint))

        column.addView(fieldLabel(R.string.tools_signal_decay_label))
        decayField = optionField { pickDecay() }
        column.addView(decayField)

        column.addView(fieldLabel(R.string.tools_signal_distribution_label))
        val distributionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        oddCheck = harmonicCheck(
            labelRes = R.string.tools_signal_odd_harmonics,
            checked = true,
        ) { oddWanted = it }
        evenCheck = harmonicCheck(
            labelRes = R.string.tools_signal_even_harmonics,
            checked = true,
        ) { evenWanted = it }
        distributionRow.addView(oddCheck, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        distributionRow.addView(evenCheck, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(distributionRow)

        playButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = dp(40)
            stateListAnimator = null
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { togglePlayback() }
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        column.addView(playButton)

        if (showListeningToggle) {
            val listening = Button(context).apply {
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = dp(40)
                stateListAnimator = null
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener {
                    listeningPaused = !listeningPaused
                    onListeningToggle?.invoke(listeningPaused)
                }
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }
            listeningButton = listening
            column.addView(listening)
        }

        statusView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(6), 0, 0)
        }
        column.addView(statusView)

        column.addView(TextView(context).apply {
            text = getString(R.string.tools_signal_speaker_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        })

        column.addView(TextView(context).apply {
            text = getString(R.string.tools_signal_help)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(6), 0, 0)
        })

        onInputChanged(frequencyInput) { restartIfPlaying() }
    }

    private fun harmonicCountLabel(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, 0)
        addView(TextView(context).apply {
            text = getString(R.string.tools_signal_harmonics_label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.text_primary))
        }, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        harmonicValue = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(color(R.color.text_secondary))
            typeface = Typeface.MONOSPACE
            text = SignalToneGenerator.DEFAULT_HARMONIC_COUNT.toString()
        }
        addView(harmonicValue)
    }

    private fun harmonicCheck(
        labelRes: Int,
        checked: Boolean,
        onUserChange: (Boolean) -> Unit,
    ): CheckBox = CheckBox(context).apply {
        text = getString(labelRes)
        isChecked = checked
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(color(R.color.text_primary))
        minHeight = dp(40)
        minimumHeight = dp(40)
        isFocusable = true
        setOnCheckedChangeListener { _, isChecked ->
            if (updating) return@setOnCheckedChangeListener
            onUserChange(isChecked)
            restartIfPlaying()
        }
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(2) }
    }

    private fun updateListeningButton() {
        val button = listeningButton ?: return
        val paused = listeningPaused
        button.text = getString(
            if (paused) R.string.tools_signal_listening_resume
            else R.string.tools_signal_listening_pause,
        )
        button.setTextColor(color(if (paused) R.color.bg else R.color.text_primary))
        button.background = controlBackground(filled = paused)
        button.isSelected = paused
        button.setAccessibleLabelAndState(button.text, null)
    }

    private fun fieldLabel(labelRes: Int): TextView = TextView(context).apply {
        text = getString(labelRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(color(R.color.text_primary))
        setPadding(0, dp(8), 0, 0)
    }

    private fun hintText(labelRes: Int): TextView = TextView(context).apply {
        text = getString(labelRes)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(color(R.color.text_secondary))
        setPadding(0, dp(2), 0, 0)
    }

    private fun buildInput(initial: String, inputType: Int, maxLength: Int): EditText =
        EditText(context).apply {
            setText(initial)
            this.inputType = inputType
            filters = arrayOf(InputFilter.LengthFilter(maxLength))
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(color(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard()
                    true
                } else {
                    false
                }
            }
        }

    private fun optionField(onClick: () -> Unit): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(color(R.color.text_primary))
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minHeight = dp(40)
        minimumHeight = dp(40)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = controlBackground(filled = false)
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun controlBackground(filled: Boolean): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(6).toFloat()
        if (filled) {
            setColor(color(R.color.accent))
        } else {
            setColor(color(R.color.button_bg))
            setStroke(dp(1), color(R.color.button_stroke))
        }
    }

    private fun onInputChanged(input: EditText, action: () -> Unit) {
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = action()
        })
    }

    private fun harmonicCount(): Int =
        if (::harmonicSeek.isInitialized) {
            SignalToneGenerator.MIN_HARMONIC_COUNT + harmonicSeek.progress
        } else {
            SignalToneGenerator.DEFAULT_HARMONIC_COUNT
        }

    private fun currentDistribution(): HarmonicDistribution =
        HarmonicSelectionRules.distribution(oddCheck.isChecked, evenCheck.isChecked)

    private fun updateOptionFields() {
        if (!::waveformField.isInitialized) return
        updating = true
        try {
            waveformField.text = optionText(waveformLabelRes[waveform.ordinal])
            decayField.text = optionText(decayLabelRes[decay.ordinal])

            val count = harmonicCount()
            harmonicValue.text = count.toString()
            val harmonicsActive = count > 1
            val selection = HarmonicSelectionRules.state(
                oddWanted = oddWanted,
                evenWanted = evenWanted,
                evenSupported = SignalToneGenerator.supportsEvenHarmonics(waveform),
                harmonicsActive = harmonicsActive,
            )

            decayField.isEnabled = harmonicsActive
            decayField.alpha = if (harmonicsActive) 1f else DISABLED_ALPHA
            decayField.isClickable = harmonicsActive
            oddCheck.isChecked = selection.oddChecked
            oddCheck.isEnabled = selection.oddEnabled
            oddCheck.alpha = if (selection.oddEnabled) 1f else DISABLED_ALPHA
            evenCheck.isChecked = selection.evenChecked
            evenCheck.isEnabled = selection.evenEnabled
            evenCheck.alpha = if (selection.evenEnabled) 1f else DISABLED_ALPHA
        } finally {
            updating = false
        }
    }

    private fun optionText(labelRes: Int): String = getString(labelRes) + " ▾"

    private fun pickWaveform() {
        showChoice(
            titleRes = R.string.tools_signal_waveform_label,
            labelRes = waveformLabelRes,
            selected = waveform.ordinal,
        ) { which ->
            waveform = SignalWaveform.values()[which]
            updateOptionFields()
            restartIfPlaying()
        }
    }

    private fun pickDecay() {
        if (harmonicCount() <= 1) return
        showChoice(
            titleRes = R.string.tools_signal_decay_label,
            labelRes = decayLabelRes,
            selected = decay.ordinal,
        ) { which ->
            decay = HarmonicDecay.values()[which]
            updateOptionFields()
            restartIfPlaying()
        }
    }

    private fun showChoice(
        titleRes: Int,
        labelRes: IntArray,
        selected: Int,
        onSelected: (Int) -> Unit,
    ) {
        val labels = labelRes.map { getString(it) }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle(titleRes)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                dialog.dismiss()
                onSelected(which)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------ playback

    fun togglePlayback() {
        if (player.isPlaying) {
            player.stop()
            showStopped()
        } else {
            startPlayback()
        }
    }

    /** Stops playback and shows the stopped state; safe to call from onPause. */
    fun stopPlayback() {
        if (player.isPlaying) {
            player.stop()
            showStopped()
        }
    }

    /** Releases the audio player; the panel cannot be reused afterwards. */
    fun close() {
        player.close()
    }

    private fun restartIfPlaying() {
        if (!player.isPlaying) return
        if (validFrequency() != null) {
            startPlayback()
        } else {
            player.stop()
            showStopped()
        }
    }

    private fun validFrequency(): Float? {
        val value = parseNumber(frequencyInput.text?.toString()) ?: return null
        return value.takeIf { SignalToneGenerator.isFrequencyValid(it, SIGNAL_SAMPLE_RATE) }
    }

    private fun startPlayback() {
        val frequency = validFrequency()
        if (frequency == null) {
            showError(getString(
                R.string.tools_signal_error_frequency,
                SignalToneGenerator.MIN_FREQUENCY_HZ.toInt(),
                SignalToneGenerator.bandLimitHz(SIGNAL_SAMPLE_RATE).toInt(),
            ))
            return
        }
        hideKeyboard()
        val started = player.play {
            SignalToneGenerator(
                frequencyHz = frequency,
                waveform = waveform,
                harmonicCount = harmonicCount(),
                decay = decay,
                distribution = currentDistribution(),
                sampleRate = SIGNAL_SAMPLE_RATE,
                gain = SignalToneGenerator.DEFAULT_GAIN,
            )
        }
        if (!started) {
            showError(getString(R.string.tools_signal_error_playback))
            return
        }
        statusView.setTextColor(color(R.color.accent))
        statusView.text = getString(
            R.string.tools_signal_status_playing,
            formatFrequency(frequency),
            getString(waveformLabelRes[waveform.ordinal]),
        )
        updatePlayButton()
    }

    private fun showStopped() {
        if (!::statusView.isInitialized) return
        statusView.setTextColor(color(R.color.text_secondary))
        statusView.text = getString(R.string.tools_status_stopped)
        updatePlayButton()
    }

    private fun showError(message: String) {
        statusView.setTextColor(color(R.color.record_red))
        statusView.text = message
        updatePlayButton()
    }

    private fun updatePlayButton() {
        if (!::playButton.isInitialized) return
        val playing = player.isPlaying
        playButton.text = getString(if (playing) R.string.tools_stop else R.string.action_play)
        playButton.setTextColor(color(if (playing) R.color.bg else R.color.accent))
        playButton.background = controlBackground(filled = playing)
        playButton.isSelected = playing
        playButton.setAccessibleLabelAndState(playButton.text, null)
    }

    private fun parseNumber(value: String?): Float? =
        value?.trim()?.replace(',', '.')?.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun formatFrequency(value: Float): String =
        if (value == value.toInt().toFloat()) {
            value.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", value)
        }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
        requestFocus()
    }

    // ---------------------------------------------------------- state

    fun saveState(outState: Bundle) {
        outState.putString(KEY_FREQUENCY, frequencyInput.text?.toString())
        outState.putInt(KEY_HARMONIC_COUNT, harmonicCount())
        outState.putInt(KEY_WAVEFORM, waveform.ordinal)
        outState.putInt(KEY_DECAY, decay.ordinal)
        outState.putBoolean(KEY_ODD, oddCheck.isChecked)
        outState.putBoolean(KEY_EVEN, evenCheck.isChecked)
        outState.putBoolean(KEY_ODD_WANTED, oddWanted)
        outState.putBoolean(KEY_EVEN_WANTED, evenWanted)
    }

    fun restoreState(state: Bundle) {
        updating = true
        try {
            frequencyInput.setText(state.getString(KEY_FREQUENCY) ?: DEFAULT_FREQUENCY_TEXT)
            val count = if (state.containsKey(KEY_HARMONIC_COUNT)) {
                state.getInt(KEY_HARMONIC_COUNT, SignalToneGenerator.DEFAULT_HARMONIC_COUNT)
            } else {
                state.getString(KEY_HARMONICS)?.trim()?.toIntOrNull()
                    ?: SignalToneGenerator.DEFAULT_HARMONIC_COUNT
            }
            harmonicSeek.progress = (
                count.coerceIn(
                    SignalToneGenerator.MIN_HARMONIC_COUNT,
                    SignalToneGenerator.MAX_HARMONIC_COUNT,
                ) - SignalToneGenerator.MIN_HARMONIC_COUNT
                )
            waveform = SignalWaveform.values().getOrElse(state.getInt(KEY_WAVEFORM, 0)) { SignalWaveform.SINE }
            decay = HarmonicDecay.values().getOrElse(state.getInt(KEY_DECAY, 0)) { HarmonicDecay.LINEAR }
            val restoredOdd: Boolean
            val restoredEven: Boolean
            if (state.containsKey(KEY_ODD) || state.containsKey(KEY_EVEN)) {
                restoredOdd = state.getBoolean(KEY_ODD, true)
                restoredEven = state.getBoolean(KEY_EVEN, true)
            } else {
                // Older state: 0 = all, 1 = odd only, 2 = even only.
                when (state.getInt(KEY_DISTRIBUTION, 0)) {
                    1 -> {
                        restoredOdd = true
                        restoredEven = false
                    }
                    2 -> {
                        restoredOdd = false
                        restoredEven = true
                    }
                    else -> {
                        restoredOdd = true
                        restoredEven = true
                    }
                }
            }
            oddCheck.isChecked = restoredOdd
            evenCheck.isChecked = restoredEven
            // A saved wish survives a rotation while an unsupported waveform is
            // selected; older state only knew the effective checkbox values, so
            // an unchecked unsupported-even checkbox falls back to the default
            // wish instead of becoming a permanent "off".
            val legacyEvenWanted = if (SignalToneGenerator.supportsEvenHarmonics(waveform)) {
                restoredEven
            } else {
                true
            }
            oddWanted = state.getBoolean(KEY_ODD_WANTED, restoredOdd)
            evenWanted = state.getBoolean(KEY_EVEN_WANTED, legacyEvenWanted)
        } finally {
            updating = false
        }
        updateOptionFields()
    }

    /**
     * Caps the visible scroll area so a wrapped panel never exceeds the host
     * height. A positive value also lets the floating overlay shrink the panel
     * with its resize handle; 0 removes the cap.
     */
    fun setMaxVisibleHeightPx(heightPx: Int) {
        if (!::panelScroll.isInitialized) return
        panelScroll.maxHeightPx = heightPx.coerceAtLeast(0)
        panelScroll.requestLayout()
    }

    /** Current visible-height cap in pixels; 0 means uncapped. */
    val maxVisibleHeightPx: Int
        get() = if (::panelScroll.isInitialized) panelScroll.maxHeightPx else 0

    /** Visible scroll height in pixels, used as the drag start height. */
    val visibleContentHeightPx: Int
        get() = if (::panelScroll.isInitialized) panelScroll.height else 0

    /** Full scrollable content height in pixels, used to cap the drag target. */
    val contentHeightPx: Int
        get() = if (::panelScroll.isInitialized) {
            panelScroll.getChildAt(0)?.height ?: 0
        } else {
            0
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(context, res)

    companion object {
        const val SIGNAL_SAMPLE_RATE = 48000
        const val DEFAULT_FREQUENCY_TEXT = "440"
        const val KEY_FREQUENCY = "signal_frequency"
        const val KEY_HARMONICS = "signal_harmonics"
        const val KEY_HARMONIC_COUNT = "signal_harmonic_count"
        const val KEY_WAVEFORM = "signal_waveform"
        const val KEY_DECAY = "signal_decay"
        const val KEY_DISTRIBUTION = "signal_distribution"
        const val KEY_ODD = "signal_odd_harmonics"
        const val KEY_EVEN = "signal_even_harmonics"
        private const val KEY_ODD_WANTED = "signal_odd_harmonics_wanted"
        private const val KEY_EVEN_WANTED = "signal_even_harmonics_wanted"
        private const val DISABLED_ALPHA = 0.38f
    }
}

/**
 * Scroll view that wraps its content but never grows taller than
 * [maxHeightPx]; the floating signal-generator overlay uses it to shrink to
 * the controls instead of reserving a fixed share of the screen.
 */
private class SignalPanelScrollView(context: Context) : ScrollView(context) {
    /** 0 keeps the wrapped content height. */
    var maxHeightPx = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxHeightPx <= 0) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val limit = SignalWindowSizing.scrollHeightLimitPx(
            capPx = maxHeightPx,
            availablePx = MeasureSpec.getSize(heightMeasureSpec),
            bounded = mode != MeasureSpec.UNSPECIFIED,
        )
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }
}
