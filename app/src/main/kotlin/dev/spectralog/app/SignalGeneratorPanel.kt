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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private lateinit var harmonicInput: EditText
    private lateinit var waveformField: TextView
    private lateinit var decayField: TextView
    private lateinit var distributionField: TextView
    private lateinit var playButton: Button
    private lateinit var statusView: TextView
    private var listeningButton: Button? = null

    private val player = PcmStreamPlayer(SIGNAL_SAMPLE_RATE, "SignalGenerator")

    private var waveform = SignalWaveform.SINE
    private var decay = HarmonicDecay.LINEAR
    private var distribution = HarmonicDistribution.ALL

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
    private val distributionLabelRes = intArrayOf(
        R.string.tools_signal_dist_all,
        R.string.tools_signal_dist_odd,
        R.string.tools_signal_dist_even,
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
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        scroll.addView(column)
        addView(scroll)

        column.addView(fieldLabel(R.string.tools_signal_frequency_label))
        frequencyInput = buildInput(
            initial = DEFAULT_FREQUENCY_TEXT,
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
            maxLength = 7,
        )
        column.addView(frequencyInput)
        column.addView(hintText(R.string.tools_signal_frequency_hint))

        column.addView(fieldLabel(R.string.tools_signal_harmonics_label))
        harmonicInput = buildInput(
            initial = SignalToneGenerator.DEFAULT_HARMONIC_COUNT.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER,
            maxLength = 2,
        )
        column.addView(harmonicInput)
        column.addView(hintText(R.string.tools_signal_harmonics_hint))

        waveformField = optionField { pickWaveform() }
        column.addView(fieldLabel(R.string.tools_signal_waveform_label))
        column.addView(waveformField)

        column.addView(fieldLabel(R.string.tools_signal_decay_label))
        decayField = optionField { pickDecay() }
        column.addView(decayField)

        column.addView(fieldLabel(R.string.tools_signal_distribution_label))
        distributionField = optionField { pickDistribution() }
        column.addView(distributionField)

        playButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = dp(48)
            stateListAnimator = null
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { togglePlayback() }
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
        }
        column.addView(playButton)

        if (showListeningToggle) {
            val listening = Button(context).apply {
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = dp(44)
                stateListAnimator = null
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener {
                    listeningPaused = !listeningPaused
                    onListeningToggle?.invoke(listeningPaused)
                }
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
            }
            listeningButton = listening
            column.addView(listening)
        }

        statusView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(10), 0, 0)
        }
        column.addView(statusView)

        column.addView(TextView(context).apply {
            text = getString(R.string.tools_signal_help)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(color(R.color.text_secondary))
            setPadding(0, dp(14), 0, 0)
        })

        onInputChanged(frequencyInput) { restartIfPlaying() }
        onInputChanged(harmonicInput) { restartIfPlaying() }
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
        setPadding(0, dp(14), 0, 0)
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
            setPadding(dp(4), dp(10), dp(4), dp(10))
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
        minHeight = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(10), dp(12), dp(10))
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

    private fun updateOptionFields() {
        waveformField.text = optionText(waveformLabelRes[waveform.ordinal])
        decayField.text = optionText(decayLabelRes[decay.ordinal])
        distributionField.text = optionText(distributionLabelRes[distribution.ordinal])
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

    private fun pickDistribution() {
        showChoice(
            titleRes = R.string.tools_signal_distribution_label,
            labelRes = distributionLabelRes,
            selected = distribution.ordinal,
        ) { which ->
            distribution = HarmonicDistribution.values()[which]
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
        if (validFrequency() != null && validHarmonicCount() != null) {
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

    private fun validHarmonicCount(): Int? {
        val count = harmonicInput.text?.toString()?.trim()?.toIntOrNull() ?: return null
        return count.takeIf {
            it in SignalToneGenerator.MIN_HARMONIC_COUNT..SignalToneGenerator.MAX_HARMONIC_COUNT
        }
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
        val count = validHarmonicCount()
        if (count == null) {
            showError(getString(
                R.string.tools_signal_error_harmonics,
                SignalToneGenerator.MIN_HARMONIC_COUNT,
                SignalToneGenerator.MAX_HARMONIC_COUNT,
            ))
            return
        }
        hideKeyboard()
        val started = player.play {
            SignalToneGenerator(
                frequencyHz = frequency,
                waveform = waveform,
                harmonicCount = count,
                decay = decay,
                distribution = distribution,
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
        outState.putString(KEY_HARMONICS, harmonicInput.text?.toString())
        outState.putInt(KEY_WAVEFORM, waveform.ordinal)
        outState.putInt(KEY_DECAY, decay.ordinal)
        outState.putInt(KEY_DISTRIBUTION, distribution.ordinal)
    }

    fun restoreState(state: Bundle) {
        frequencyInput.setText(state.getString(KEY_FREQUENCY) ?: DEFAULT_FREQUENCY_TEXT)
        harmonicInput.setText(
            state.getString(KEY_HARMONICS) ?: SignalToneGenerator.DEFAULT_HARMONIC_COUNT.toString(),
        )
        waveform = SignalWaveform.values().getOrElse(state.getInt(KEY_WAVEFORM, 0)) { SignalWaveform.SINE }
        decay = HarmonicDecay.values().getOrElse(state.getInt(KEY_DECAY, 0)) { HarmonicDecay.LINEAR }
        distribution = HarmonicDistribution.values().getOrElse(state.getInt(KEY_DISTRIBUTION, 0)) {
            HarmonicDistribution.ALL
        }
        updateOptionFields()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun color(res: Int): Int = UiTheme.color(context, res)

    companion object {
        const val SIGNAL_SAMPLE_RATE = 48000
        const val DEFAULT_FREQUENCY_TEXT = "440"
        const val KEY_FREQUENCY = "signal_frequency"
        const val KEY_HARMONICS = "signal_harmonics"
        const val KEY_WAVEFORM = "signal_waveform"
        const val KEY_DECAY = "signal_decay"
        const val KEY_DISTRIBUTION = "signal_distribution"
    }
}
