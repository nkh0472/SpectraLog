package dev.spectralog.app

import dev.spectralog.core.dsp.AcousticWeighting
import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.BandSpectrumAnalyzer
import dev.spectralog.core.dsp.ConstantQ
import dev.spectralog.core.dsp.FftEngine
import dev.spectralog.core.dsp.FilterChain
import dev.spectralog.core.dsp.JTransformsFft
import dev.spectralog.core.dsp.LevelStats
import dev.spectralog.core.dsp.LoudnessMeter
import dev.spectralog.core.dsp.SpectrumAnalyzer
import dev.spectralog.core.dsp.SpectrumAverager
import dev.spectralog.core.dsp.SpectrumComputeWindow
import dev.spectralog.core.dsp.SpectrumFrame
import dev.spectralog.core.dsp.ThirdOctave
import dev.spectralog.core.dsp.WeightingMeter
import dev.spectralog.fft.NativeFft
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure, testable benchmark matrix and per-hop stage timing for vNext performance work.
 *
 * Everything here is on the benchmark/diagnostic path only: it never runs during
 * a normal analysis session and does not change any measurement definition.
 * The matrix reuses the production analyzers (FFT JTransforms/native, CQT,
 * 1/3 octave), averaging, level, loudness and weighting implementations so the
 * numbers reflect the real hot paths. UI drawing, waterfall history and storage
 * I/O are deliberately excluded and are measured separately with the device
 * protocol in docs/DEVELOPMENT.md.
 */
object BenchmarkMatrix {

    const val KIND_FFT_JVM = "FFT_JVM"
    const val KIND_FFT_NATIVE = "FFT_NATIVE"
    const val KIND_CQT = "CQT"
    const val KIND_THIRD_OCTAVE = "THIRD_OCTAVE"

    const val WINDOW_FULL = "full"
    const val WINDOW_LOCAL = "8-12kHz"
    const val WINDOW_NARROW = "1-2kHz"

    const val STAGE_INPUT_CONVERT = "input_convert"
    const val STAGE_INPUT_FILTER = "input_filter"
    const val STAGE_WINDOW_DC = "window_dc"
    const val STAGE_FFT = "fft"
    const val STAGE_DB = "db"
    const val STAGE_BAND_ANALYSIS = "band_analysis"
    const val STAGE_AVERAGE = "average"
    const val STAGE_LEVEL = "level"
    const val STAGE_LOUDNESS = "loudness"
    const val STAGE_WEIGHTING = "weighting"
    const val STAGE_PUBLISH = "publish"
    const val STAGE_CSV_STATS = "csv_stats"

    val FFT_SIZES = intArrayOf(256, 512, 1024, 2048, 4096, 8192, 16384, 32768)
    val SAMPLE_RATES = intArrayOf(48000, 96000)
    val CQT_BINS_PER_OCTAVE = intArrayOf(12, 24, 48)

    const val WARMUP_ITERATIONS = 40
    const val MEASURE_ITERATIONS = 200
    const val STAGE_ITERATIONS = 150

    data class WindowSpan(val label: String, val window: SpectrumComputeWindow?)

    val WINDOW_SPANS: List<WindowSpan> = listOf(
        WindowSpan(WINDOW_FULL, null),
        WindowSpan(WINDOW_LOCAL, SpectrumComputeWindow(8000f, 12000f)),
        WindowSpan(WINDOW_NARROW, SpectrumComputeWindow(1000f, 2000f)),
    )

    data class MatrixMeta(
        val device: String = "",
        val android: String = "",
        val sdkInt: Int = 0,
        val appVersion: String = "",
        val gitHash: String = "",
        val buildDate: String = "",
        val debugBuild: Boolean = true,
        val timestampMs: Long = 0L,
    )

    data class MatrixCase(
        val kind: String,
        val sampleRate: Int,
        val fftSize: Int,
        val intervalMs: Int,
        val hopSamples: Int,
        val cqtBinsPerOctave: Int,
        val windowLabel: String,
        val window: SpectrumComputeWindow?,
        val backend: Benchmark.FftBackend,
    )

    data class HopStats(
        val iterations: Int,
        val minUs: Double,
        val avgUs: Double,
        val maxUs: Double,
        val p50Us: Double,
        val p95Us: Double,
        val p99Us: Double,
    )

    data class MatrixEntry(
        val case: MatrixCase,
        val stats: HopStats?,
        val visibleUnits: Int,
        val totalUnits: Int,
        val error: String? = null,
    ) {
        val visiblePercent: Double
            get() = if (totalUnits > 0) visibleUnits * 100.0 / totalUnits else 0.0
    }

    data class StageEntry(
        val stage: String,
        val windowLabel: String,
        val stats: HopStats,
        val note: String,
    )

    data class Result(
        val entries: List<MatrixEntry>,
        val stageEntries: List<StageEntry>,
        val text: String,
    )

    fun plan(
        settings: Benchmark.Settings,
        nativeFftAvailable: Boolean = false,
        sampleRates: IntArray = SAMPLE_RATES,
        fftSizes: IntArray = FFT_SIZES,
        cqtBinsPerOctave: IntArray = CQT_BINS_PER_OCTAVE,
        windowSpans: List<WindowSpan> = WINDOW_SPANS,
    ): List<MatrixCase> {
        val cases = ArrayList<MatrixCase>()
        for (rate in sampleRates) {
            for (size in fftSizes) {
                val hop = Benchmark.effectiveHop(rate, size, settings.intervalMs)
                cases += MatrixCase(
                    kind = KIND_FFT_JVM,
                    sampleRate = rate,
                    fftSize = size,
                    intervalMs = settings.intervalMs,
                    hopSamples = hop,
                    cqtBinsPerOctave = 0,
                    windowLabel = WINDOW_FULL,
                    window = null,
                    backend = Benchmark.FftBackend.JVM,
                )
                if (nativeFftAvailable) {
                    cases += MatrixCase(
                        kind = KIND_FFT_NATIVE,
                        sampleRate = rate,
                        fftSize = size,
                        intervalMs = settings.intervalMs,
                        hopSamples = hop,
                        cqtBinsPerOctave = 0,
                        windowLabel = WINDOW_FULL,
                        window = null,
                        backend = Benchmark.FftBackend.NATIVE,
                    )
                }
            }
        }
        for (rate in sampleRates) {
            val hop = Benchmark.effectiveHop(rate, settings.fftSize, settings.intervalMs)
            for (bpo in cqtBinsPerOctave) {
                for (span in windowSpans) {
                    cases += MatrixCase(
                        kind = KIND_CQT,
                        sampleRate = rate,
                        fftSize = settings.fftSize,
                        intervalMs = settings.intervalMs,
                        hopSamples = hop,
                        cqtBinsPerOctave = bpo,
                        windowLabel = span.label,
                        window = span.window,
                        backend = Benchmark.FftBackend.NONE,
                    )
                }
            }
            for (span in windowSpans) {
                cases += MatrixCase(
                    kind = KIND_THIRD_OCTAVE,
                    sampleRate = rate,
                    fftSize = settings.fftSize,
                    intervalMs = settings.intervalMs,
                    hopSamples = hop,
                    cqtBinsPerOctave = 0,
                    windowLabel = span.label,
                    window = span.window,
                    backend = Benchmark.FftBackend.NONE,
                )
            }
        }
        return cases
    }

    /** Nearest-rank percentile in microseconds over already sorted nanosecond samples. */
    fun percentileUs(sortedNs: LongArray, percentile: Double): Double {
        require(sortedNs.isNotEmpty()) { "empty samples" }
        require(percentile > 0.0 && percentile <= 100.0) { "percentile out of range: $percentile" }
        val rank = ceil(percentile / 100.0 * sortedNs.size).toInt().coerceIn(1, sortedNs.size)
        return sortedNs[rank - 1] / 1_000.0
    }

    fun hopStats(samplesNs: LongArray, count: Int = samplesNs.size): HopStats {
        require(count in 1..samplesNs.size) { "count $count outside 1..${samplesNs.size}" }
        val sorted = samplesNs.copyOf(count)
        sorted.sort()
        var sum = 0L
        for (i in 0 until count) sum += samplesNs[i]
        return HopStats(
            iterations = count,
            minUs = sorted[0] / 1_000.0,
            avgUs = sum / 1_000.0 / count,
            maxUs = sorted[count - 1] / 1_000.0,
            p50Us = percentileUs(sorted, 50.0),
            p95Us = percentileUs(sorted, 95.0),
            p99Us = percentileUs(sorted, 99.0),
        )
    }

    fun run(
        settings: Benchmark.Settings,
        isCancelled: () -> Boolean = { false },
        createEngine: (Int) -> FftEngine? = { size -> runCatching { NativeFft.create(size) }.getOrNull() },
        nativeFftAvailable: Boolean? = null,
        includeStageTimings: Boolean = true,
        cases: List<MatrixCase>? = null,
        warmupIterations: Int = WARMUP_ITERATIONS,
        measureIterations: Int = MEASURE_ITERATIONS,
        stageIterations: Int = STAGE_ITERATIONS,
        meta: MatrixMeta = MatrixMeta(),
    ): Result {
        require(warmupIterations >= 0) { "warmupIterations must not be negative" }
        require(measureIterations >= 1) { "measureIterations must be positive" }
        require(stageIterations >= 1) { "stageIterations must be positive" }
        val nativeAvailable = nativeFftAvailable ?: runCatching { NativeFft.isAvailable() }.getOrDefault(false)
        val planned = cases ?: plan(settings, nativeAvailable)
        val entries = ArrayList<MatrixEntry>(planned.size)
        for (case in planned) {
            ensureNotCancelled(isCancelled)
            entries += measureCase(
                settings = settings,
                case = case,
                isCancelled = isCancelled,
                createEngine = createEngine,
                warmup = warmupIterations,
                iterations = measureIterations,
            )
        }
        val stages = if (includeStageTimings) {
            measureStages(settings, isCancelled, warmupIterations.coerceAtMost(20), stageIterations)
        } else {
            emptyList()
        }
        val text = formatText(meta, settings, entries, stages, warmupIterations, measureIterations, includeStageTimings)
        return Result(entries, stages, text)
    }

    private fun ensureNotCancelled(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw InterruptedException("benchmark cancelled")
        }
    }

    private fun measureCase(
        settings: Benchmark.Settings,
        case: MatrixCase,
        isCancelled: () -> Boolean,
        createEngine: (Int) -> FftEngine?,
        warmup: Int,
        iterations: Int,
    ): MatrixEntry {
        val hop = case.hopSamples.coerceAtLeast(1)
        val rate = case.sampleRate
        val feed = syntheticSignal(hop, rate, seed = 1)
        var analyzer: SpectrumAnalyzer? = null
        var bandAnalyzer: BandSpectrumAnalyzer? = null
        var ownedEngine: FftEngine? = null
        var totalUnits = case.fftSize / 2 + 1
        try {
            val analyze: (Int) -> SpectrumFrame = when (case.kind) {
                KIND_FFT_JVM, KIND_FFT_NATIVE -> {
                    if (case.kind == KIND_FFT_NATIVE) {
                        ownedEngine = runCatching { createEngine(case.fftSize) }.getOrNull()
                        if (ownedEngine == null) {
                            return MatrixEntry(
                                case = case,
                                stats = null,
                                visibleUnits = 0,
                                totalUnits = totalUnits,
                                error = "native FFT engine unavailable",
                            )
                        }
                    }
                    val ring = syntheticSignal(case.fftSize, rate, seed = 2)
                    val spectrum = SpectrumAnalyzer(
                        sampleRate = rate,
                        fftSize = case.fftSize,
                        window = settings.window,
                        subtractDc = settings.subtractDc,
                        fftEngine = ownedEngine,
                    )
                    analyzer = spectrum
                    totalUnits = case.fftSize / 2 + 1
                    { index -> spectrum.analyze(ring, index.toLong(), case.window) }
                }
                KIND_CQT -> {
                    val bands = ConstantQ.create(rate, binsPerOctave = case.cqtBinsPerOctave)
                    bandAnalyzer = bands
                    totalUnits = ConstantQ.centerFrequencies(rate, binsPerOctave = case.cqtBinsPerOctave).size
                    { index -> bands.analyze(feed, 0, hop, index.toLong(), case.window) }
                }
                KIND_THIRD_OCTAVE -> {
                    val bands = ThirdOctave.create(rate)
                    bandAnalyzer = bands
                    totalUnits = ThirdOctave.centerFrequencies(rate).size
                    { index -> bands.analyze(feed, 0, hop, index.toLong(), case.window) }
                }
                else -> throw IllegalArgumentException("unknown matrix kind: ${case.kind}")
            }
            var sink = 0.0
            var lastFrame: SpectrumFrame? = null
            repeat(warmup) { index ->
                ensureNotCancelled(isCancelled)
                val frame = analyze(index)
                sink += frame.binsDb[frame.binCount / 2]
                lastFrame = frame
            }
            val nanos = LongArray(iterations)
            for (i in 0 until iterations) {
                ensureNotCancelled(isCancelled)
                val t0 = System.nanoTime()
                val frame = analyze(warmup + i)
                nanos[i] = System.nanoTime() - t0
                sink += frame.binsDb[frame.binCount / 2]
                lastFrame = frame
            }
            require(!sink.isNaN()) { "benchmark sink became NaN" }
            val frame = lastFrame
            val visible = frame?.computedRange?.let { it.last - it.first + 1 } ?: totalUnits
            return MatrixEntry(
                case = case,
                stats = hopStats(nanos),
                visibleUnits = visible,
                totalUnits = totalUnits,
            )
        } catch (t: InterruptedException) {
            throw t
        } catch (t: Throwable) {
            return MatrixEntry(
                case = case,
                stats = null,
                visibleUnits = 0,
                totalUnits = totalUnits,
                error = sanitize(t.message ?: t.javaClass.simpleName),
            )
        } finally {
            runCatching { analyzer?.close() }
            if (analyzer == null) runCatching { ownedEngine?.close() }
            runCatching { bandAnalyzer?.close() }
        }
    }

    private fun measureStages(
        settings: Benchmark.Settings,
        isCancelled: () -> Boolean,
        warmup: Int,
        iterations: Int,
    ): List<StageEntry> {
        val entries = ArrayList<StageEntry>()
        val rate = settings.sampleRate
        val hop = Benchmark.effectiveHop(rate, settings.fftSize, settings.intervalMs)
        val feed = syntheticSignal(hop, rate, seed = 1)
        val shorts = ShortArray(hop) { i -> (feed[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort() }
        val convertOut = FloatArray(hop)

        fun measure(
            stage: String,
            note: String,
            prepare: () -> Unit = {},
            body: (Int) -> Unit,
        ): StageEntry {
            repeat(warmup) { index ->
                ensureNotCancelled(isCancelled)
                prepare()
                body(index)
            }
            val nanos = LongArray(iterations)
            for (i in 0 until iterations) {
                ensureNotCancelled(isCancelled)
                prepare()
                val t0 = System.nanoTime()
                body(i)
                nanos[i] = System.nanoTime() - t0
            }
            return StageEntry(stage, WINDOW_FULL, hopStats(nanos), note)
        }

        entries += measure(
            STAGE_INPUT_CONVERT,
            "PCM16 short -> float, worker convert loop",
        ) {
            for (i in 0 until hop) convertOut[i] = shorts[i] / 32768f
        }

        val filterChain: FilterChain = settings.filter.create(rate, settings.customFilter)
        val filterWork = FloatArray(hop)
        entries += measure(
            STAGE_INPUT_FILTER,
            "production FilterChain (preset=${settings.filter.name}, sections=${filterChain.count})",
            prepare = { System.arraycopy(feed, 0, filterWork, 0, hop) },
        ) {
            filterChain.process(filterWork, 0, hop)
        }

        entries += measureFftStages(settings, rate, hop, feed, isCancelled, warmup, iterations)
        entries += measureBandStage(settings, rate, hop, feed, isCancelled, warmup, iterations)

        val frame = referenceFrame(settings, rate, hop, feed)
        run {
            val averaging = SpectrumAverager(
                mode = settings.spectrumAveraging,
            )
            entries += measure(
                STAGE_AVERAGE,
                "production SpectrumAverager.process (mode=${settings.spectrumAveraging.name})",
            ) {
                averaging.process(frame)
            }

            val level = LevelStats()
            entries += measure(
                STAGE_LEVEL,
                "production LevelStats.addNormalized + takeSnapshot",
            ) {
                level.addNormalized(feed, 0, hop)
                level.takeSnapshot()
            }

            val loudness = LoudnessMeter(rate)
            entries += measure(
                STAGE_LOUDNESS,
                "production LoudnessMeter.add + snapshot",
            ) {
                loudness.add(feed, hop)
                loudness.snapshot()
            }

            val weighting = WeightingMeter(rate, AcousticWeighting.A)
            entries += measure(
                STAGE_WEIGHTING,
                "production WeightingMeter(A).add",
            ) {
                weighting.add(feed, hop)
            }

            val pending = AtomicReference<PublishProbe?>(null)
            var sequence = 0L
            entries += measure(
                STAGE_PUBLISH,
                "AtomicReference.set of a per-hop probe (UI drain excluded)",
            ) {
                pending.set(PublishProbe(frame, frame.binsDb, sequence++))
            }
            pending.set(null)

            val csvStats = LevelStats()
            entries += measure(
                STAGE_CSV_STATS,
                "worker-side second LevelStats.addNormalized + takeSnapshot every 40 hops (row write excluded)",
            ) { index ->
                csvStats.addNormalized(feed, 0, hop)
                if (index % 40 == 39) csvStats.takeSnapshot()
            }
        }
        return entries
    }

    private class PublishProbe(
        val frame: SpectrumFrame,
        val binsDb: FloatArray,
        val sequence: Long,
    )

    private fun measureFftStages(
        settings: Benchmark.Settings,
        rate: Int,
        hop: Int,
        feed: FloatArray,
        isCancelled: () -> Boolean,
        warmup: Int,
        iterations: Int,
    ): List<StageEntry> {
        val entries = ArrayList<StageEntry>()
        val fftSize = settings.fftSize
        val ring = samplerRing(feed, fftSize, rate)
        val windowValues = settings.window.create(fftSize)
        val windowSum = settings.window.coherentSum(fftSize)
        val work = FloatArray(fftSize)
        val packed = FloatArray(fftSize)
        val binCount = fftSize / 2 + 1
        val db = FloatArray(binCount)
        val engine = JTransformsFft(fftSize)
        val floor = 10.0.pow(-140.0 / 20.0)
        val invSum = 1.0 / windowSum
        fun measure(
            stage: String,
            note: String,
            prepare: () -> Unit = {},
            body: () -> Unit,
        ): StageEntry {
            repeat(warmup) {
                ensureNotCancelled(isCancelled)
                prepare()
                body()
            }
            val nanos = LongArray(iterations)
            for (i in 0 until iterations) {
                ensureNotCancelled(isCancelled)
                prepare()
                val t0 = System.nanoTime()
                body()
                nanos[i] = System.nanoTime() - t0
            }
            return StageEntry(stage, WINDOW_FULL, hopStats(nanos), note)
        }
        try {
            entries += measure(
                STAGE_WINDOW_DC,
                "window multiply + mean DC removal, FFT ${settings.fftSize} ${settings.window.name} dc=${settings.subtractDc}",
                prepare = { System.arraycopy(ring, 0, work, 0, fftSize) },
            ) {
                for (i in 0 until fftSize) work[i] = work[i] * windowValues[i]
                if (settings.subtractDc) {
                    var sum = 0.0
                    for (i in 0 until fftSize) sum += work[i]
                    val mean = (sum / fftSize).toFloat()
                    for (i in 0 until fftSize) work[i] -= mean
                }
            }
            entries += measure(
                STAGE_FFT,
                "production FftEngine.forwardInto (JTransforms), size=$fftSize",
                prepare = { System.arraycopy(ring, 0, work, 0, fftSize) },
            ) {
                engine.forwardInto(work, packed)
            }
            entries += measure(
                STAGE_DB,
                "same dB/amp conversion as SpectrumAnalyzer (floor -140 dB)",
                prepare = { engine.forwardInto(work, packed) },
            ) {
                db[0] = ampToDb(abs(packed[0]) * invSum, floor)
                val nyquist = fftSize / 2
                db[nyquist] = ampToDb(abs(packed[1]) * invSum, floor)
                for (k in 1 until nyquist) {
                    val re = packed[2 * k]
                    val im = packed[2 * k + 1]
                    db[k] = ampToDb(2.0 * kotlin.math.hypot(re, im) * invSum, floor)
                }
            }
        } finally {
            runCatching { engine.close() }
        }
        return entries
    }

    private fun measureBandStage(
        settings: Benchmark.Settings,
        rate: Int,
        hop: Int,
        feed: FloatArray,
        isCancelled: () -> Boolean,
        warmup: Int,
        iterations: Int,
    ): List<StageEntry> {
        val analyzer = when (settings.analysisMode) {
            AnalysisMode.THIRD_OCTAVE -> ThirdOctave.create(rate)
            else -> ConstantQ.create(rate, binsPerOctave = settings.cqtBinsPerOctave)
        }
        try {
            repeat(warmup) { index ->
                ensureNotCancelled(isCancelled)
                analyzer.analyze(feed, 0, hop, index.toLong())
            }
            val nanos = LongArray(iterations)
            for (i in 0 until iterations) {
                ensureNotCancelled(isCancelled)
                val t0 = System.nanoTime()
                analyzer.analyze(feed, 0, hop, (warmup + i).toLong())
                nanos[i] = System.nanoTime() - t0
            }
            val kind = if (settings.analysisMode == AnalysisMode.THIRD_OCTAVE) "THIRD_OCTAVE" else "CQT bpo=${settings.cqtBinsPerOctave}"
            return listOf(
                StageEntry(
                    STAGE_BAND_ANALYSIS,
                    WINDOW_FULL,
                    hopStats(nanos),
                    "production BandSpectrumAnalyzer.analyze full spectrum ($kind): biquad filter + smoothing + dB",
                ),
            )
        } finally {
            runCatching { analyzer.close() }
        }
    }

    private fun referenceFrame(
        settings: Benchmark.Settings,
        rate: Int,
        hop: Int,
        feed: FloatArray,
    ): SpectrumFrame {
        return when (settings.analysisMode) {
            AnalysisMode.FFT -> {
                val analyzer = SpectrumAnalyzer(rate, settings.fftSize, settings.window, settings.subtractDc)
                try {
                    val ring = syntheticSignal(settings.fftSize, rate, seed = 2)
                    analyzer.analyze(ring, 0L)
                } finally {
                    runCatching { analyzer.close() }
                }
            }
            AnalysisMode.THIRD_OCTAVE -> {
                val analyzer = ThirdOctave.create(rate)
                try {
                    analyzer.analyze(feed, 0, hop, 0L)
                } finally {
                    runCatching { analyzer.close() }
                }
            }
            else -> {
                val analyzer = ConstantQ.create(rate, binsPerOctave = settings.cqtBinsPerOctave)
                try {
                    analyzer.analyze(feed, 0, hop, 0L)
                } finally {
                    runCatching { analyzer.close() }
                }
            }
        }
    }

    private fun samplerRing(feed: FloatArray, fftSize: Int, rate: Int): FloatArray {
        return if (feed.size >= fftSize) {
            feed.copyOf(fftSize)
        } else {
            syntheticSignal(fftSize, rate, seed = 2)
        }
    }

    private fun ampToDb(amplitude: Double, floor: Double): Float {
        val a = max(amplitude, floor)
        return (20.0 * log10(a)).toFloat()
    }

    private fun sanitize(text: String): String {
        val bounded = text.take(160)
        return bounded.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    }

    fun formatText(
        meta: MatrixMeta,
        settings: Benchmark.Settings,
        entries: List<MatrixEntry>,
        stages: List<StageEntry>,
        warmupIterations: Int,
        measureIterations: Int,
        includeStageTimings: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.append("# SpectraLog vNext benchmark matrix v1\n")
        sb.append("# generated_ms=").append(meta.timestampMs).append('\n')
        sb.append("# device=").append(sanitize(meta.device)).append('\n')
        sb.append("# android=").append(sanitize(meta.android)).append(" sdk=").append(meta.sdkInt).append('\n')
        sb.append("# app_version=").append(sanitize(meta.appVersion))
            .append(" git=").append(sanitize(meta.gitHash))
            .append(" build=").append(sanitize(meta.buildDate))
            .append(" debug=").append(meta.debugBuild).append('\n')
        sb.append("# settings analysis_mode=").append(settings.analysisMode.name)
            .append(" fft_size=").append(settings.fftSize)
            .append(" interval_ms=").append(settings.intervalMs)
            .append(" window=").append(settings.window.name)
            .append(" bpo=").append(settings.cqtBinsPerOctave)
            .append(" averaging=").append(settings.spectrumAveraging.name)
            .append(" filter=").append(settings.filter.name).append('\n')
        sb.append("# timing warmup=").append(warmupIterations)
            .append(" iterations=").append(measureIterations)
            .append(" stage_timings=").append(includeStageTimings)
            .append(" unit=us_per_hop percentiles=nearest_rank\n")
        sb.append("# matrix\n")
        sb.append("kind\tsampleRate\tfftSize\tintervalMs\thopSamples\tbpo\twindow\tbackend")
            .append("\tvisibleUnits\ttotalUnits\tvisiblePercent\titerations\twarmup")
            .append("\tavgUs\tminUs\tmaxUs\tp50Us\tp95Us\tp99Us\tstatus\n")
        for (entry in entries) {
            val c = entry.case
            sb.append(c.kind).append('\t')
                .append(c.sampleRate).append('\t')
                .append(c.fftSize).append('\t')
                .append(c.intervalMs).append('\t')
                .append(c.hopSamples).append('\t')
                .append(c.cqtBinsPerOctave).append('\t')
                .append(c.windowLabel).append('\t')
                .append(c.backend.name).append('\t')
                .append(entry.visibleUnits).append('\t')
                .append(entry.totalUnits).append('\t')
                .append(fmt(entry.visiblePercent)).append('\t')
            val stats = entry.stats
            if (stats == null) {
                sb.append(0).append('\t').append(warmupIterations)
                    .append("\t\t\t\t\t\t\t")
                    .append("error: ").append(entry.error ?: "unknown").append('\n')
            } else {
                sb.append(stats.iterations).append('\t').append(warmupIterations).append('\t')
                    .append(fmt(stats.avgUs)).append('\t')
                    .append(fmt(stats.minUs)).append('\t')
                    .append(fmt(stats.maxUs)).append('\t')
                    .append(fmt(stats.p50Us)).append('\t')
                    .append(fmt(stats.p95Us)).append('\t')
                    .append(fmt(stats.p99Us)).append('\t')
                    .append("ok\n")
            }
        }
        sb.append("# stages\n")
        sb.append("stage\twindow\titerations\tavgUs\tminUs\tmaxUs\tp50Us\tp95Us\tp99Us\tnote\n")
        for (entry in stages) {
            val s = entry.stats
            sb.append(entry.stage).append('\t')
                .append(entry.windowLabel).append('\t')
                .append(s.iterations).append('\t')
                .append(fmt(s.avgUs)).append('\t')
                .append(fmt(s.minUs)).append('\t')
                .append(fmt(s.maxUs)).append('\t')
                .append(fmt(s.p50Us)).append('\t')
                .append(fmt(s.p95Us)).append('\t')
                .append(fmt(s.p99Us)).append('\t')
                .append(sanitize(entry.note)).append('\n')
        }
        return sb.toString()
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)

    /** Same synthetic reference signal as Benchmark.signal(). */
    private fun syntheticSignal(size: Int, sampleRate: Int, seed: Long): FloatArray {
        val samples = FloatArray(size)
        var state = seed
        for (i in 0 until size) {
            state = (state * 6364136223846793005L + 1442695040888963407L)
            val noise = ((state ushr 40).toInt() / 8388608.0).toFloat() - 1f
            val t = i.toDouble() / sampleRate
            samples[i] = (0.20 * sin(2.0 * PI * 1000.0 * t)
                + 0.05 * sin(2.0 * PI * 2000.0 * t)
                + 0.02 * cos(2.0 * PI * 500.0 * t)
                + 0.01 * noise).toFloat()
        }
        return samples
    }
}
