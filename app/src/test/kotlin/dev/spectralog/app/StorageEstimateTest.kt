package dev.spectralog.app

import dev.spectralog.core.format.SplgFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class StorageEstimateTest {
    private val recording = AnalysisConfig(
        saveCapture = true,
        saveStats = true,
        triggeredRecording = false,
    )

    private val externalFree = StorageSnapshot(StorageVolume.EXTERNAL, 123_456_789L)

    @Test
    fun referenceUsesMonoPcm16AtDecimalMegabytes() {
        assertEquals(57_600_000L, StorageEstimate.referenceBytes(48_000, 600))
        assertEquals(345_600_000L, StorageEstimate.referenceBytes(48_000, 3600))
        assertEquals(
            "57.6",
            StorageEstimate.formatDecimalMegabytes(57_600_000L, Locale.US),
        )
        assertEquals(
            "345.6",
            StorageEstimate.formatDecimalMegabytes(345_600_000L, Locale.US),
        )
        assertEquals(
            "345,6",
            StorageEstimate.formatDecimalMegabytes(345_600_000L, Locale.GERMANY),
        )
        val refs = StorageEstimate.references(48_000)
        assertEquals(57_600_000L, refs.tenMinutesBytes)
        assertEquals(345_600_000L, refs.hourBytes)
    }

    @Test
    fun referenceScalesWithSampleRate() {
        assertEquals(
            StorageEstimate.referenceBytes(48_000, 3600) * 2,
            StorageEstimate.referenceBytes(96_000, 3600),
        )
        assertEquals(0L, StorageEstimate.referenceBytes(48_000, 0))
    }

    @Test
    fun segmentSizeLimitUsesMebibytesWhileReferenceUsesDecimalMegabytes() {
        assertEquals(1_048_576L, StorageEstimate.segmentLimitBytes(1))
        assertEquals(104_857_600L, StorageEstimate.segmentLimitBytes(100))
        // 100 MiB is about 104.9 decimal MB, not 100 decimal MB.
        assertEquals(
            "104.9",
            StorageEstimate.formatDecimalMegabytes(StorageEstimate.segmentLimitBytes(100), Locale.US),
        )
        assertEquals(
            "1.0",
            StorageEstimate.formatDecimalMegabytes(StorageEstimate.DECIMAL_MEGABYTE, Locale.US),
        )
    }

    @Test
    fun sizeLimitOvershootMatchesOneBlockPlusFooter() {
        assertEquals(8228L, StorageEstimate.SIZE_LIMIT_OVERSHOOT_BYTES)
        assertEquals(
            SplgFormat.BLOCK_HEADER_SIZE +
                StorageEstimate.WRITER_BLOCK_FRAMES.toLong() * 2 +
                StorageEstimate.END_MARKER_BYTES,
            StorageEstimate.SIZE_LIMIT_OVERSHOOT_BYTES,
        )
        assertEquals(8228L, StorageEstimate.sizeLimitOvershootBytes(1))
        assertEquals(0L, StorageEstimate.sizeLimitOvershootBytes(0))
    }

    @Test
    fun deflateStillShowsUncompressedReferenceAndDoesNotPredictOutput() {
        val cfg = recording.copy(codec = SplgFormat.Codec.PCM16_DEFLATE)
        val lines = StorageEstimate.lines(cfg, CaptureOutputPlan.of(cfg, true), externalFree)
        val reference = lines.filterIsInstance<StorageEstimateLine.Reference>().single()
        assertEquals(57_600_000L, reference.tenMinutesBytes)
        assertEquals(345_600_000L, reference.hourBytes)
        assertTrue(lines.contains(StorageEstimateLine.DeflateNote))
    }

    @Test
    fun pcmRawHasNoDeflateNote() {
        val cfg = recording.copy(codec = SplgFormat.Codec.PCM16_RAW)
        val lines = StorageEstimate.lines(cfg, CaptureOutputPlan.of(cfg, true), externalFree)
        assertTrue(lines.any { it is StorageEstimateLine.Reference })
        assertFalse(lines.contains(StorageEstimateLine.DeflateNote))
    }

    @Test
    fun triggeredDutyCycleIsUnknownAndSegmentationIsIgnored() {
        val cfg = recording.copy(
            triggeredRecording = true,
            segmentDurationSeconds = 60,
            segmentMaxMegabytes = 100,
            segmentRetentionCount = 3,
            codec = SplgFormat.Codec.PCM16_DEFLATE,
        )
        val lines = StorageEstimate.lines(cfg, CaptureOutputPlan.of(cfg, true), externalFree)
        assertTrue(lines.any { it is StorageEstimateLine.Reference })
        assertTrue(lines.contains(StorageEstimateLine.TriggeredNote))
        assertTrue(lines.contains(StorageEstimateLine.DeflateNote))
        assertFalse(lines.any { it is StorageEstimateLine.RetentionKeep })
        assertFalse(lines.contains(StorageEstimateLine.RetentionAll))
        assertFalse(lines.contains(StorageEstimateLine.RetentionInactive))
        assertFalse(lines.any { it is StorageEstimateLine.SizeLimit })
    }

    @Test
    fun csvOnlyHasNoPcmAudioReference() {
        val cfg = recording.copy(saveCapture = false, saveStats = true)
        val plan = CaptureOutputPlan.of(cfg, true)
        val lines = StorageEstimate.lines(cfg, plan, externalFree)
        assertFalse(lines.any { it is StorageEstimateLine.Reference })
        assertTrue(lines.contains(StorageEstimateLine.CsvOnly))
        assertFalse(lines.contains(StorageEstimateLine.DeflateNote))
        assertFalse(lines.contains(StorageEstimateLine.RetentionInactive))
        assertTrue(lines.any { it is StorageEstimateLine.FreeSpace })
    }

    @Test
    fun noOutputsHasNoReference() {
        val cfg = recording.copy(saveCapture = false, saveStats = false)
        val lines = StorageEstimate.lines(cfg, CaptureOutputPlan.of(cfg, true), externalFree)
        assertTrue(lines.contains(StorageEstimateLine.NoOutputs))
        assertFalse(lines.any { it is StorageEstimateLine.Reference })
    }

    @Test
    fun retentionCountIncludesActiveSegmentAndZeroKeepsAll() {
        val keep = recording.copy(
            segmentDurationSeconds = 60,
            segmentRetentionCount = 3,
        )
        val keepLines = StorageEstimate.lines(keep, CaptureOutputPlan.of(keep, true), externalFree)
        assertTrue(keepLines.contains(StorageEstimateLine.RetentionKeep(3)))
        assertFalse(keepLines.contains(StorageEstimateLine.RetentionAll))

        val keepAll = keep.copy(segmentRetentionCount = 0)
        val allLines = StorageEstimate.lines(keepAll, CaptureOutputPlan.of(keepAll, true), externalFree)
        assertTrue(allLines.contains(StorageEstimateLine.RetentionAll))
        assertFalse(allLines.any { it is StorageEstimateLine.RetentionKeep })
    }

    @Test
    fun retentionIsInactiveWithoutSegmentLimits() {
        val cfg = recording.copy(segmentRetentionCount = 5)
        val lines = StorageEstimate.lines(cfg, CaptureOutputPlan.of(cfg, true), externalFree)
        assertTrue(lines.contains(StorageEstimateLine.RetentionInactive))
        assertFalse(lines.any { it is StorageEstimateLine.RetentionKeep })
        assertFalse(lines.contains(StorageEstimateLine.RetentionAll))
    }

    @Test
    fun sizeLimitedRotationMentionsMiBLimitAndBlockOvershoot() {
        val cfg = recording.copy(
            segmentMaxMegabytes = 100,
            segmentRetentionCount = 2,
        )
        val lines = StorageEstimate.lines(cfg, CaptureOutputPlan.of(cfg, true), externalFree)
        assertTrue(lines.contains(StorageEstimateLine.SizeLimit(100, 8228L)))
        assertTrue(lines.contains(StorageEstimateLine.RetentionKeep(2)))
    }

    @Test
    fun failedSpaceQueryShowsUnavailableInsteadOfZero() {
        val cfg = recording
        val plan = CaptureOutputPlan.of(cfg, true)
        val failed = StorageEstimate.lines(
            cfg,
            plan,
            StorageSnapshot(StorageVolume.EXTERNAL, null),
        )
        assertTrue(failed.contains(StorageEstimateLine.FreeSpaceUnavailable))
        assertFalse(failed.any { it is StorageEstimateLine.FreeSpace })
        assertFalse(failed.any { it is StorageEstimateLine.FreeSpaceFallback })

        val nullSnapshot = StorageEstimate.lines(cfg, plan, null)
        assertTrue(nullSnapshot.contains(StorageEstimateLine.FreeSpaceUnavailable))

        val negative = StorageEstimate.lines(
            cfg,
            plan,
            StorageSnapshot(StorageVolume.EXTERNAL, -1L),
        )
        assertTrue(negative.contains(StorageEstimateLine.FreeSpaceUnavailable))
    }

    @Test
    fun missingExternalVolumeIsReportedAsInternalFallback() {
        val cfg = recording
        val plan = CaptureOutputPlan.of(cfg, true)
        val fallback = StorageEstimate.lines(
            cfg,
            plan,
            StorageSnapshot(StorageVolume.INTERNAL_FALLBACK, 456_700_000L),
        )
        assertTrue(fallback.contains(StorageEstimateLine.FreeSpaceFallback(456_700_000L)))
        assertFalse(fallback.any { it is StorageEstimateLine.FreeSpace })
        assertFalse(fallback.contains(StorageEstimateLine.FreeSpaceUnavailable))
    }

    @Test
    fun zeroFreeSpaceIsANumberNotUnknown() {
        val cfg = recording
        val lines = StorageEstimate.lines(
            cfg,
            CaptureOutputPlan.of(cfg, true),
            StorageSnapshot(StorageVolume.EXTERNAL, 0L),
        )
        assertTrue(lines.contains(StorageEstimateLine.FreeSpace(0L)))
        assertFalse(lines.contains(StorageEstimateLine.FreeSpaceUnavailable))
    }
}
