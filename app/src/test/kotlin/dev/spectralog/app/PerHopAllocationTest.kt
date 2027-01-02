package dev.spectralog.app

import dev.spectralog.core.dsp.AnalysisMode
import dev.spectralog.core.dsp.FrameProvenance
import dev.spectralog.core.dsp.LoudnessSnapshot
import dev.spectralog.core.dsp.SpectrumFrame
import java.lang.management.ManagementFactory
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Measures the per-hop allocation savings of the helpers used by the capture
 * and replay workers, using the HotSpot per-thread allocation counter.
 *
 * The values are evidence that the steady-state paths allocate nothing rather
 * than a timing benchmark: no wall-clock thresholds are asserted.
 */
class PerHopAllocationTest {
    @Volatile
    private var sink: Any? = null

    @Test
    fun computeWindowCacheAvoidsPerHopPolicyAllocations() {
        val cfg = AnalysisConfig(
            sampleRate = 48000,
            fftSize = 4096,
            analysisMode = AnalysisMode.CQT,
        )
        val range = LiveDisplayRange(20f, 1000f)
        val cache = LiveComputeWindowCache()
        val iterations = 4_000

        // Warm up both paths so class loading and JIT compilation are outside
        // the measured window. The CQT policy allocates the band-centre table
        // on every call; the cached path must reuse the window.
        repeat(2_000) {
            sink = LiveSpectrumComputePolicy.windowFor(
                cfg,
                range.minHz,
                range.maxHz,
                recording = false,
                fullSpectrumRequired = false,
            )
        }
        repeat(2_000) { sink = cache.windowFor(cfg, range, recording = false, fullSpectrumRequired = false) }
        assumeTrue(
            "HotSpot per-thread allocation counter is unavailable",
            allocationsAvailable(),
        )

        val policyBefore = allocatedBytes()!!
        repeat(iterations) {
            sink = LiveSpectrumComputePolicy.windowFor(
                cfg,
                range.minHz,
                range.maxHz,
                recording = false,
                fullSpectrumRequired = false,
            )
        }
        val policyBytes = allocatedBytes()!! - policyBefore - readOverheadBytes

        val cacheBefore = allocatedBytes()!!
        repeat(iterations) { sink = cache.windowFor(cfg, range, recording = false, fullSpectrumRequired = false) }
        val cacheBytes = allocatedBytes()!! - cacheBefore - readOverheadBytes

        println(
            "computeWindow allocation over $iterations hops: " +
                "policy=${bytesPerHop(policyBytes, iterations)} B/hop (${policyBytes} B), " +
                "cache=${bytesPerHop(cacheBytes, iterations)} B/hop (${cacheBytes} B)",
        )
        assertTrue("policy path must allocate the window and band centres", policyBytes > 0L)
        assertTrue(
            "cached steady state must allocate effectively nothing, was " +
                "${bytesPerHop(cacheBytes, iterations)} B/hop (${cacheBytes} B over $iterations hops); " +
                "policy was ${bytesPerHop(policyBytes, iterations)} B/hop",
            cacheBytes <= iterations / 20L,
        )
    }

    @Test
    fun weightingDisabledSkipsTheSnapshotCopy() {
        val snapshot = LoudnessSnapshot(
            integratedLufs = -23f,
            momentaryLufs = -22f,
            shortTermLufs = -21f,
            rmsIntegratedDb = -19f,
            rmsMomentaryDb = -18f,
            rmsShortTermDb = -17f,
            truePeakDb = -1f,
            weighting = null,
        )
        val iterations = 4_000

        repeat(2_000) { sink = snapshot.copy(weighting = null) }
        repeat(2_000) { sink = snapshot.withWeighting(null) }
        assumeTrue(
            "HotSpot per-thread allocation counter is unavailable",
            allocationsAvailable(),
        )

        val copyBefore = allocatedBytes()!!
        repeat(iterations) { sink = snapshot.copy(weighting = null) }
        val copyBytes = allocatedBytes()!! - copyBefore - readOverheadBytes

        val helperBefore = allocatedBytes()!!
        repeat(iterations) { sink = snapshot.withWeighting(null) }
        val helperBytes = allocatedBytes()!! - helperBefore - readOverheadBytes

        println(
            "loudness weighting off allocation over $iterations hops: " +
                "copy=${bytesPerHop(copyBytes, iterations)} B/hop (${copyBytes} B), " +
                "helper=${bytesPerHop(helperBytes, iterations)} B/hop (${helperBytes} B)",
        )
        assertTrue("copy(weighting = null) allocates a snapshot per hop", copyBytes > 0L)
        assertTrue(
            "helper must reuse the snapshot, was ${bytesPerHop(helperBytes, iterations)} B/hop",
            helperBytes == 0L,
        )
    }

    @Test
    fun provenanceStampingKeepsTheSameSingleFrameAllocationAsCopy() {
        val cfg = AnalysisConfig(sampleRate = 48000, fftSize = 64)
        val provenance: FrameProvenance = AnalysisContext.provenance(
            cfg,
            48000,
            sessionToken = 7L,
            micCorrectionSha256 = null,
        )
        val raw = SpectrumFrame(
            sampleRate = 48000,
            fftSize = 64,
            binsDb = FloatArray(33) { -10f - it },
            timestampMs = 1234L,
            computedRange = 1..3,
        )
        val iterations = 4_000

        repeat(2_000) { sink = raw.copy(provenance = provenance) }
        repeat(2_000) { sink = raw.withProvenance(provenance) }
        assumeTrue(
            "HotSpot per-thread allocation counter is unavailable",
            allocationsAvailable(),
        )

        val copyBefore = allocatedBytes()!!
        repeat(iterations) { sink = raw.copy(provenance = provenance) }
        val copyBytes = allocatedBytes()!! - copyBefore - readOverheadBytes

        val stampBefore = allocatedBytes()!!
        repeat(iterations) { sink = raw.withProvenance(provenance) }
        val stampBytes = allocatedBytes()!! - stampBefore - readOverheadBytes

        println(
            "frame provenance allocation over $iterations hops: " +
                "copy=${bytesPerHop(copyBytes, iterations)} B/hop (${copyBytes} B), " +
                "helper=${bytesPerHop(stampBytes, iterations)} B/hop (${stampBytes} B)",
        )
        // Both attach provenance by reference and never copy binsDb; the
        // constructor path keeps the same single frame object as copy().
        assertTrue("copy path must allocate one frame per hop", copyBytes > 0L)
        assertTrue(
            "stamping must not allocate more than copy, was ${bytesPerHop(stampBytes, iterations)} B/hop",
            stampBytes in 1L..copyBytes,
        )
    }

    private fun bytesPerHop(bytes: Long, iterations: Int): String =
        "%.2f".format(java.util.Locale.US, bytes.toDouble() / iterations)

    /**
     * One counter read allocates a small amount of reflection garbage after
     * sampling the counter; that garbage is attributed to whatever runs next.
     * Subtract it from the measured deltas so a truly allocation-free path
     * reports zero instead of the read overhead.
     */
    private val readOverheadBytes: Long by lazy {
        val first = allocatedBytes()!!
        allocatedBytes()!! - first
    }

    private fun allocationsAvailable(): Boolean = allocatedBytes() != null

    private fun allocatedBytes(): Long? {
        val bean = ManagementFactory.getThreadMXBean()
        return runCatching {
            val iface = Class.forName("com.sun.management.ThreadMXBean")
            if (!iface.isInstance(bean)) return null
            val method = iface.getMethod("getCurrentThreadAllocatedBytes")
            method.invoke(bean) as Long
        }.getOrNull()
    }
}
