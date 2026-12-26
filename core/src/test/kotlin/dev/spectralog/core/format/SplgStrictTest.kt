package dev.spectralog.core.format

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Tests for strict SPLG verification, repair, flags round-trip and strict frame counting.
 *
 * Raw files are written with blockFrames = 1024 and 10000 frames: nine full blocks, then a
 * 784-frame tail block. Only raw files are byte-patched, so block i starts at
 * 32 + i * (24 + 2048).
 */
class SplgStrictTest {
    private val sampleRate = 48_000
    private val blockFrames = 1024
    private val startTime = 1_700_000_000_000L
    private val blockStride = SplgFormat.BLOCK_HEADER_SIZE + blockFrames * 2
    private val fileFrames = 10_000
    private val fullBlocks = fileFrames / blockFrames // 9
    private val tailFrames = fileFrames - fullBlocks * blockFrames // 784
    private val blockCount = fullBlocks + 1 // 10
    private val tempFiles = ArrayList<File>()

    @After
    fun cleanupTempFiles() {
        for (file in tempFiles) file.delete()
    }

    private fun tempFile(name: String): File =
        File.createTempFile("spectralog_strict_${name}_", ".splg").also {
            tempFiles.add(it)
            it.deleteOnExit()
        }

    private fun sine(count: Int = fileFrames): ShortArray =
        ShortArray(count) { (12000 * sin(2.0 * PI * 1000.0 * it / sampleRate)).roundToInt().toShort() }

    private fun writeFile(name: String, codec: SplgFormat.Codec = SplgFormat.Codec.PCM16_RAW): File {
        val file = tempFile(name)
        SplgWriter(file, sampleRate, codec, blockFrames = blockFrames, startTimeMillis = startTime).use {
            it.writePcm16(sine())
        }
        return file
    }

    private fun blockOffset(index: Int): Long = SplgFormat.HEADER_SIZE + index.toLong() * blockStride
    private fun blockTimestampOffset(index: Int): Long = blockOffset(index) + 12
    private fun payloadOffset(index: Int): Long = blockOffset(index) + SplgFormat.BLOCK_HEADER_SIZE
    private fun bytesOfRawPrefix(blocks: Int): Long = SplgFormat.HEADER_SIZE + blocks.toLong() * blockStride
    private fun expectedTimestamp(blockStartFrame: Long): Long =
        startTime + blockStartFrame * 1000L / sampleRate

    private fun patchLong(file: File, offset: Long, value: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            raf.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())
        }
    }

    private fun flipByte(file: File, offset: Long) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(offset)
            val old = raf.read()
            raf.seek(offset)
            raf.write(old xor 0xff)
        }
    }

    private fun readAllPcm(file: File): ShortArray {
        val samples = ArrayList<Short>()
        SplgReader(file).use { reader ->
            while (true) {
                val block = reader.readNext() ?: break
                for (sample in block.pcm16) samples.add(sample)
            }
        }
        return samples.toShortArray()
    }

    /** Builds a raw SPLG file by hand so tests can choose arbitrary per-block flags. */
    private fun writeCustomFlagsFile(name: String, flagsForBlock: (Int) -> Int): File {
        val file = tempFile(name)
        val header = SplgFormat.Header(
            version = SplgFormat.VERSION,
            codec = SplgFormat.Codec.PCM16_RAW,
            sampleRate = sampleRate,
            channels = 1,
            bitsPerSample = 16,
            blockFrames = blockFrames,
            startTimeMillis = startTime,
        )
        val out = ByteArrayOutputStream()
        out.write(SplgFormat.encodeHeader(header))
        val pcm = sine()
        var frameStart = 0
        var index = 0
        while (frameStart < pcm.size) {
            val n = minOf(blockFrames, pcm.size - frameStart)
            val raw = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) raw.putShort(pcm[frameStart + i])
            val payload = raw.array()
            val crc = CRC32()
            crc.update(payload)
            val bh = ByteBuffer.allocate(SplgFormat.BLOCK_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            bh.put(SplgFormat.BLOCK_MAGIC)
            bh.putInt(payload.size)
            bh.putShort(n.toShort())
            bh.putShort(flagsForBlock(index).toShort())
            bh.putLong(expectedTimestamp(frameStart.toLong()))
            bh.putInt(crc.value.toInt())
            out.write(bh.array())
            out.write(payload)
            frameStart += n
            index++
        }
        val end = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        end.put(SplgFormat.END_MAGIC)
        end.putLong(pcm.size.toLong())
        out.write(end.array())
        file.writeBytes(out.toByteArray())
        return file
    }

    @Test
    fun flagsRoundTripPreservesSemanticAndUnknownBits() {
        // Flags constants match the documented bit positions.
        assertEquals(1, SplgFormat.FLAG_PAYLOAD_RAW)
        assertEquals(2, SplgFormat.FLAG_DISCONTINUITY)
        assertEquals(4, SplgFormat.FLAG_TIMESTAMP_ESTIMATED)

        // The writer's raw blocks report the raw flag.
        val written = writeFile("flags_writer")
        SplgReader(written).use { reader ->
            var seen = 0
            while (true) {
                val block = reader.readNext() ?: break
                assertEquals(SplgFormat.FLAG_PAYLOAD_RAW, block.flags)
                seen++
            }
            assertEquals(blockCount, seen)
        }

        // Semantic flags and an unknown high bit survive a reader round-trip, and strict
        // verification tolerates unknown flag bits.
        val customFlags = SplgFormat.FLAG_PAYLOAD_RAW or SplgFormat.FLAG_DISCONTINUITY or
            SplgFormat.FLAG_TIMESTAMP_ESTIMATED or 0x8000
        val custom = writeCustomFlagsFile("flags_custom") { index ->
            if (index == 1) customFlags else SplgFormat.FLAG_PAYLOAD_RAW
        }
        SplgReader(custom).use { reader ->
            val blocks = generateSequence { reader.readNext() }.toList()
            assertEquals(blockCount, blocks.size)
            for ((index, block) in blocks.withIndex()) {
                if (index == 1) {
                    assertEquals(customFlags, block.flags)
                    assertEquals(0x8000, block.flags and 0x8000)
                    assertEquals(SplgFormat.FLAG_DISCONTINUITY, block.flags and SplgFormat.FLAG_DISCONTINUITY)
                    assertEquals(SplgFormat.FLAG_TIMESTAMP_ESTIMATED, block.flags and SplgFormat.FLAG_TIMESTAMP_ESTIMATED)
                } else {
                    assertEquals(SplgFormat.FLAG_PAYLOAD_RAW, block.flags)
                }
                assertEquals(if (index < fullBlocks) blockFrames else tailFrames, block.pcm16.size)
            }
        }
        val verified = SplgFormat.verify(custom)
        assertTrue(verified.error, verified.valid)
        assertEquals(fileFrames.toLong(), verified.frameCount)
        assertEquals(blockCount.toLong(), verified.blockCount)

        // Legacy two-argument construction still compiles and defaults flags to 0.
        assertEquals(0, SplgBlock(timestampMs = 1L, pcm16 = shortArrayOf(1, 2)).flags)
    }

    @Test
    fun verifyAcceptsValidRawAndDeflatedFiles() {
        for (codec in SplgFormat.Codec.entries) {
            val file = writeFile("valid_${codec.name}", codec)
            val result = SplgFormat.verify(file)
            assertTrue("codec $codec: ${result.error}", result.valid)
            assertNull(result.error)
            assertNotNull(result.header)
            assertEquals(codec, result.header!!.codec)
            assertEquals(blockCount.toLong(), result.blockCount)
            assertEquals(fileFrames.toLong(), result.frameCount)
            assertEquals("codec $codec duration", fileFrames * 1000L / sampleRate, result.durationMs)
            assertEquals("codec $codec raw bytes", fileFrames * 2L, result.rawPcmBytes)
            assertTrue("codec $codec encoded bytes", result.encodedPayloadBytes > 0)
            if (codec == SplgFormat.Codec.PCM16_RAW) {
                assertEquals(fileFrames * 2L, result.encodedPayloadBytes)
                assertEquals(1.0, result.compressionRatio, 1e-12)
            } else {
                assertTrue("deflate must shrink payloads", result.encodedPayloadBytes < fileFrames * 2L)
                assertTrue("ratio", result.compressionRatio in 0.0..1.0)
                assertEquals(
                    result.encodedPayloadBytes.toDouble() / result.rawPcmBytes.toDouble(),
                    result.compressionRatio,
                    1e-12,
                )
            }
            assertNull(result.firstInvalidBlockOffset)
            assertNull(result.truncationOffset)
            assertTrue(result.endMarkerPresent)
            assertEquals(fileFrames.toLong(), result.endMarkerTotalFrames)
        }
    }

    @Test
    fun verifyDetectsCorruptPayloadCrc() {
        val file = writeFile("bad_crc")
        val badBlock = 2
        flipByte(file, payloadOffset(badBlock) + 7)

        val result = SplgFormat.verify(file)
        assertFalse(result.valid)
        assertNotNull(result.error)
        assertTrue(result.error ?: "no error", result.error?.contains("CRC") == true)
        assertEquals(blockOffset(badBlock), result.firstInvalidBlockOffset)
        assertEquals(badBlock.toLong(), result.blockCount)
        assertEquals((badBlock * blockFrames).toLong(), result.frameCount)
        assertEquals((badBlock * blockFrames * 2).toLong(), result.rawPcmBytes)
        assertNull(result.truncationOffset)
        // The footer is still physically present and is reported for diagnostics.
        assertTrue(result.endMarkerPresent)
        assertEquals(fileFrames.toLong(), result.endMarkerTotalFrames)
        assertNotNull(result.header)
    }

    @Test
    fun verifyDetectsTruncatedPayloadAndMissingEnd1() {
        // Crash tail: cut into the last block's payload (also removes END1).
        val file = writeFile("truncated_payload")
        val full = file.readBytes()
        val truncatedLength = full.size - 12 - 500
        file.writeBytes(full.copyOfRange(0, truncatedLength))

        val result = SplgFormat.verify(file)
        assertFalse(result.valid)
        assertTrue(result.error ?: "no error", result.error?.contains("Truncated block payload") == true)
        assertEquals(blockOffset(fullBlocks), result.firstInvalidBlockOffset)
        assertEquals(truncatedLength.toLong(), result.truncationOffset)
        assertEquals(fullBlocks.toLong(), result.blockCount)
        assertEquals((fullBlocks * blockFrames).toLong(), result.frameCount)
        assertFalse(result.endMarkerPresent)
        assertNull(result.endMarkerTotalFrames)
        // Quick paths that do not trust a footer still see the valid prefix.
        assertEquals((fullBlocks * blockFrames).toLong(), SplgReader.scanFrames(file))
        assertEquals((fullBlocks * blockFrames).toLong(), SplgReader.countFrames(file))
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(file) }

        // Only the END1 footer is missing: every block is complete and valid.
        val noEnd = writeFile("missing_end1")
        val noEndBytes = noEnd.readBytes()
        noEnd.writeBytes(noEndBytes.copyOfRange(0, noEndBytes.size - 12))
        val noEndResult = SplgFormat.verify(noEnd)
        assertFalse(noEndResult.valid)
        assertTrue(noEndResult.error ?: "no error", noEndResult.error?.contains("Missing END1") == true)
        assertEquals(blockCount.toLong(), noEndResult.blockCount)
        assertEquals(fileFrames.toLong(), noEndResult.frameCount)
        assertNull(noEndResult.firstInvalidBlockOffset)
        assertEquals((noEndBytes.size - 12).toLong(), noEndResult.truncationOffset)
        assertFalse(noEndResult.endMarkerPresent)
        assertNull(noEndResult.endMarkerTotalFrames)
        // Fast count falls back to scanning and still reports all complete blocks.
        assertEquals(fileFrames.toLong(), SplgReader.scanFrames(noEnd))
        assertEquals(fileFrames.toLong(), SplgReader.countFrames(noEnd))
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(noEnd) }
    }

    @Test
    fun verifyDetectsTruncatedBlockHeaderAndFooter() {
        // Half block header: 4 bytes of magic plus 6 of the 20 remaining header bytes.
        val halfHeader = writeFile("truncated_block_header")
        val bytes = halfHeader.readBytes()
        val cut = blockOffset(3).toInt() + 10
        halfHeader.writeBytes(bytes.copyOfRange(0, cut))

        val result = SplgFormat.verify(halfHeader)
        assertFalse(result.valid)
        assertTrue(result.error ?: "no error", result.error?.contains("Truncated block header") == true)
        assertEquals(blockOffset(3), result.firstInvalidBlockOffset)
        assertEquals(cut.toLong(), result.truncationOffset)
        assertEquals(3L, result.blockCount)
        assertEquals(3L * blockFrames, result.frameCount)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(halfHeader) }

        // Corrupt block magic (not truncation).
        val badMagic = writeFile("bad_magic")
        RandomAccessFile(badMagic, "rw").use { raf ->
            raf.seek(blockOffset(1))
            raf.write(0)
        }
        val magicResult = SplgFormat.verify(badMagic)
        assertFalse(magicResult.valid)
        assertTrue(magicResult.error ?: "no error", magicResult.error?.contains("Bad block magic") == true)
        assertEquals(blockOffset(1), magicResult.firstInvalidBlockOffset)
        assertEquals(1L, magicResult.blockCount)
        assertNull(magicResult.truncationOffset)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(badMagic) }

        // Truncated END1 footer (magic present, totalFrames partially missing).
        val halfFooter = writeFile("truncated_footer")
        val footerBytes = halfFooter.readBytes()
        val footerStart = footerBytes.size - 12
        halfFooter.writeBytes(footerBytes.copyOfRange(0, footerStart + 4 + 5))
        val footerResult = SplgFormat.verify(halfFooter)
        assertFalse(footerResult.valid)
        assertTrue(footerResult.error ?: "no error", footerResult.error?.contains("Truncated END1 footer") == true)
        assertEquals(blockCount.toLong(), footerResult.blockCount)
        assertEquals(fileFrames.toLong(), footerResult.frameCount)
        assertNull(footerResult.firstInvalidBlockOffset)
        assertFalse(footerResult.endMarkerPresent)
        assertEquals((footerStart + 9).toLong(), footerResult.truncationOffset)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(halfFooter) }
    }

    @Test
    fun verifyDetectsForgedEnd1TotalFramesAndTrailingData() {
        val forged = writeFile("forged_end1")
        patchLong(forged, forged.length() - 8, 999_999L)

        val result = SplgFormat.verify(forged)
        assertFalse(result.valid)
        assertTrue(result.error ?: "no error", result.error?.contains("END1 totalFrames 999999") == true)
        assertEquals(blockCount.toLong(), result.blockCount)
        assertEquals(fileFrames.toLong(), result.frameCount)
        assertTrue(result.endMarkerPresent)
        assertEquals(999_999L, result.endMarkerTotalFrames)
        assertNull(result.firstInvalidBlockOffset)
        assertNull(result.truncationOffset)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(forged) }

        // Data after a valid END1 means the footer is not at the end of the file.
        val trailing = writeFile("trailing_data")
        trailing.appendBytes(byteArrayOf(1, 2, 3, 4))
        val trailingResult = SplgFormat.verify(trailing)
        assertFalse(trailingResult.valid)
        assertTrue(trailingResult.error ?: "no error", trailingResult.error?.contains("after END1") == true)
        assertEquals(fileFrames.toLong(), trailingResult.frameCount)
        assertTrue(trailingResult.endMarkerPresent)
        assertEquals(fileFrames.toLong(), trailingResult.endMarkerTotalFrames)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(trailing) }
    }

    @Test
    fun verifyEnforcesTimestampFormulaMonotonicityAndTolerance() {
        val file = writeFile("timestamps")
        val expectedBlock1 = expectedTimestamp(blockFrames.toLong())

        // +2 ms is inside the default 2 ms tolerance and stays non-decreasing.
        patchLong(file, blockTimestampOffset(1), expectedBlock1 + 2)
        val tolerated = SplgFormat.verify(file)
        assertTrue(tolerated.error, tolerated.valid)
        assertEquals(fileFrames.toLong(), tolerated.frameCount)

        // +3 ms exceeds the default tolerance and is attributed to block 1.
        patchLong(file, blockTimestampOffset(1), expectedBlock1 + 3)
        val bad = SplgFormat.verify(file)
        assertFalse(bad.valid)
        assertTrue(bad.error ?: "no error", bad.error?.contains("deviates by 3 ms") == true)
        assertEquals(blockOffset(1), bad.firstInvalidBlockOffset)
        assertEquals(1L, bad.blockCount)
        assertEquals(blockFrames.toLong(), bad.frameCount)
        assertNull(bad.truncationOffset)

        // The tolerance is an exposed parameter: 3 ms passes with 5 ms allowed.
        val wider = SplgFormat.verify(file, timestampToleranceMs = 5)
        assertTrue(wider.error, wider.valid)

        // A timestamp before the previous block violates monotonic non-decreasing order.
        patchLong(file, blockTimestampOffset(1), startTime - 1)
        val backwards = SplgFormat.verify(file)
        assertFalse(backwards.valid)
        assertTrue(backwards.error ?: "no error", backwards.error?.contains("earlier than previous") == true)
        assertEquals(blockOffset(1), backwards.firstInvalidBlockOffset)
        assertEquals(1L, backwards.blockCount)

        // Negative tolerance is an API misuse, not corrupt content, and is rejected.
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.verify(file, timestampToleranceMs = -1) }
    }

    @Test
    fun verifyReportsBadHeadersAndUnreadableFilesWithoutThrowing() {
        // Garbage body: header magic mismatch.
        val garbage = tempFile("garbage")
        garbage.writeBytes(ByteArray(100) { (it * 31).toByte() })
        val garbageResult = SplgFormat.verify(garbage)
        assertFalse(garbageResult.valid)
        assertNotNull(garbageResult.error)
        assertNull(garbageResult.header)
        assertNull(garbageResult.firstInvalidBlockOffset)
        assertEquals(0L, garbageResult.blockCount)

        // Header CRC mismatch.
        val badHeaderCrc = writeFile("bad_header_crc")
        flipByte(badHeaderCrc, 28)
        val crcResult = SplgFormat.verify(badHeaderCrc)
        assertFalse(crcResult.valid)
        assertTrue(crcResult.error ?: "no error", crcResult.error?.contains("header CRC") == true)
        assertNull(crcResult.header)
        assertEquals(0L, crcResult.frameCount)

        // Empty and truncated headers.
        for (size in listOf(0, 4, 31)) {
            val short = tempFile("short_$size")
            short.writeBytes(ByteArray(size))
            val shortResult = SplgFormat.verify(short)
            assertFalse(shortResult.valid)
            assertNotNull(shortResult.error)
            assertNull(shortResult.header)
            assertEquals(size.toLong(), shortResult.truncationOffset)
        }

        // A missing/unreadable file is reported as invalid instead of thrown.
        val missing = File(garbage.parentFile, "spectralog_strict_missing_${System.nanoTime()}.splg")
        val missingResult = SplgFormat.verify(missing)
        assertFalse(missingResult.valid)
        assertNotNull(missingResult.error)
        assertNull(missingResult.header)
    }

    @Test
    fun repairSalvagesValidPrefixRewritesEnd1AndLeavesInputUntouched() {
        val file = writeFile("repair_src")
        // Corrupt block 2's payload: blocks 0 and 1 form the valid prefix.
        flipByte(file, payloadOffset(2) + 9)
        val originalBytes = file.readBytes()

        val out = tempFile("repair_out")
        val result = SplgFormat.repair(file, out)

        assertFalse(result.sourceWasValid)
        assertEquals(2L, result.blockCount)
        assertEquals(2L * blockFrames, result.frameCount)
        val copied = bytesOfRawPrefix(2)
        assertEquals(copied, result.copiedBytes)
        assertEquals(originalBytes.size - copied, result.droppedTailBytes)
        assertEquals(copied + 12, result.outputBytes)
        assertEquals(result.outputBytes, out.length())
        assertEquals(out.canonicalFile, result.output)

        // Input is untouched; the output validates and carries the original PCM prefix.
        assertTrue(originalBytes.contentEquals(file.readBytes()))
        assertFalse(SplgFormat.verify(file).valid)

        val verifiedOut = SplgFormat.verify(out)
        assertTrue(verifiedOut.error, verifiedOut.valid)
        assertEquals(2L, verifiedOut.blockCount)
        assertEquals(2L * blockFrames, verifiedOut.frameCount)
        assertEquals(2L * blockFrames, verifiedOut.endMarkerTotalFrames)
        assertEquals(2L * blockFrames, SplgReader.strictCountFrames(out))
        assertTrue(readAllPcm(out).contentEquals(sine().copyOfRange(0, 2 * blockFrames)))

        // Repairing an already-valid file keeps all blocks and only replaces the old END1.
        val out2 = tempFile("repair_out_valid")
        val second = SplgFormat.repair(out, out2)
        assertTrue(second.sourceWasValid)
        assertEquals(2L, second.blockCount)
        assertEquals(2L * blockFrames, second.frameCount)
        assertEquals(12L, second.droppedTailBytes)
        val verifiedSecond = SplgFormat.verify(out2)
        assertTrue(verifiedSecond.error, verifiedSecond.valid)
        assertTrue(readAllPcm(out2).contentEquals(readAllPcm(out)))
    }

    @Test
    fun repairSalvagesTruncatedCaptureWithoutEnd1() {
        val file = writeFile("repair_truncated")
        val full = file.readBytes()
        val truncatedLength = full.size - 12 - 500
        file.writeBytes(full.copyOfRange(0, truncatedLength))

        val out = tempFile("repair_truncated_out")
        val result = SplgFormat.repair(file, out)

        assertFalse(result.sourceWasValid)
        assertEquals(fullBlocks.toLong(), result.blockCount)
        assertEquals((fullBlocks * blockFrames).toLong(), result.frameCount)
        assertEquals(bytesOfRawPrefix(fullBlocks), result.copiedBytes)
        assertEquals(truncatedLength - bytesOfRawPrefix(fullBlocks), result.droppedTailBytes)

        // The repaired file is complete and valid; the truncated input is left as it was.
        val verified = SplgFormat.verify(out)
        assertTrue(verified.error, verified.valid)
        assertEquals((fullBlocks * blockFrames).toLong(), verified.frameCount)
        assertEquals((fullBlocks * blockFrames).toLong(), verified.endMarkerTotalFrames)
        assertEquals(truncatedLength.toLong(), file.length())
        assertFalse(SplgFormat.verify(file).valid)

        // A file with a valid header but no valid block still yields a valid empty container.
        val onlyHeader = tempFile("repair_only_header")
        val headerBytes = full.copyOfRange(0, SplgFormat.HEADER_SIZE)
        onlyHeader.writeBytes(headerBytes)
        val emptyOut = tempFile("repair_only_header_out")
        val emptyResult = SplgFormat.repair(onlyHeader, emptyOut)
        assertEquals(0L, emptyResult.blockCount)
        assertEquals(0L, emptyResult.frameCount)
        assertEquals(SplgFormat.HEADER_SIZE.toLong(), emptyResult.copiedBytes)
        assertEquals(SplgFormat.HEADER_SIZE + 12L, emptyResult.outputBytes)
        val emptyVerified = SplgFormat.verify(emptyOut)
        assertTrue(emptyVerified.error, emptyVerified.valid)
        assertEquals(0L, emptyVerified.frameCount)
        assertEquals(0.0, emptyVerified.compressionRatio, 0.0)
        assertEquals(0L, emptyVerified.durationMs)
    }

    @Test
    fun repairRejectsInvalidHeaderAndSamePathWithoutTouchingOutput() {
        // Invalid header: throws, and no output file is created.
        val bad = tempFile("repair_bad_header")
        bad.writeBytes(ByteArray(64) { 7 })
        val out = tempFile("repair_no_output").also { it.delete() }
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.repair(bad, out) }
        assertFalse(out.exists())

        // Header CRC mismatch is also rejected before creating output.
        val badCrc = writeFile("repair_bad_header_crc")
        flipByte(badCrc, 28)
        val out2 = tempFile("repair_no_output2").also { it.delete() }
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.repair(badCrc, out2) }
        assertFalse(out2.exists())

        // Truncated header is rejected before creating output.
        val shortHeader = tempFile("repair_short_header")
        shortHeader.writeBytes(ByteArray(10))
        val out3 = tempFile("repair_no_output3").also { it.delete() }
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.repair(shortHeader, out3) }
        assertFalse(out3.exists())

        // The output path must never be the input path.
        val file = writeFile("repair_same_path")
        val originalBytes = file.readBytes()
        assertThrows(IllegalArgumentException::class.java) { SplgFormat.repair(file, file) }
        assertTrue(originalBytes.contentEquals(file.readBytes()))
    }

    @Test
    fun repairOverwritesExistingOutput() {
        val source = writeFile("repair_overwrite_src")
        val output = writeFile("repair_overwrite_dst")
        // Make the existing output a different size so an overwrite is observable.
        output.writeBytes(ByteArray(17))

        val result = SplgFormat.repair(source, output)
        assertTrue(result.sourceWasValid)
        assertEquals(blockCount.toLong(), result.blockCount)
        assertEquals(fileFrames.toLong(), result.frameCount)
        assertEquals(result.outputBytes, output.length())
        val verified = SplgFormat.verify(output)
        assertTrue(verified.error, verified.valid)
        assertEquals(fileFrames.toLong(), verified.frameCount)
        assertEquals(fileFrames.toLong(), verified.endMarkerTotalFrames)
    }

    @Test
    fun strictCountMatchesScannedFramesForValidFiles() {
        for (codec in SplgFormat.Codec.entries) {
            val file = writeFile("strict_valid_${codec.name}", codec)
            val verified = SplgFormat.verify(file)
            assertTrue("codec $codec: ${verified.error}", verified.valid)
            assertEquals(fileFrames.toLong(), verified.frameCount)
            assertEquals("codec $codec strict", verified.frameCount, SplgReader.strictCountFrames(file))
            assertEquals("codec $codec scan", fileFrames.toLong(), SplgReader.scanFrames(file))
            assertEquals("codec $codec fast", fileFrames.toLong(), SplgReader.countFrames(file))
        }
    }

    @Test
    fun strictCountRejectsCorruptTruncatedAndForgedFiles() {
        // Bad payload CRC.
        val badCrc = writeFile("strict_bad_crc")
        flipByte(badCrc, payloadOffset(1) + 3)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(badCrc) }

        // Crash tail: truncated payload and missing END1.
        val truncated = writeFile("strict_truncated")
        val full = truncated.readBytes()
        truncated.writeBytes(full.copyOfRange(0, full.size - 12 - 500))
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(truncated) }

        // Half block header.
        val halfBlock = writeFile("strict_half_block")
        val halfBytes = halfBlock.readBytes()
        halfBlock.writeBytes(halfBytes.copyOfRange(0, blockOffset(5).toInt() + 10))
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(halfBlock) }

        // Forged END1 totalFrames.
        val forged = writeFile("strict_forged_end1")
        patchLong(forged, forged.length() - 8, 123_456L)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(forged) }

        // Timestamp formula violation.
        val badTimestamp = writeFile("strict_bad_timestamp")
        patchLong(badTimestamp, blockTimestampOffset(1), expectedTimestamp(blockFrames.toLong()) + 1000)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(badTimestamp) }

        // Invalid header.
        val badHeader = tempFile("strict_bad_header")
        badHeader.writeBytes(ByteArray(64) { 9 })
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(badHeader) }
    }

    @Test
    fun fastCountStillTrustsEnd1WhileStrictCountValidates() {
        // Forged trailer: the fast path returns the lie, strict mode rejects it.
        val forged = writeFile("fast_forged_end1")
        patchLong(forged, forged.length() - 8, 777_777L)
        assertEquals(777_777L, SplgReader.countFrames(forged))
        assertEquals(fileFrames.toLong(), SplgReader.scanFrames(forged))
        val verified = SplgFormat.verify(forged)
        assertFalse(verified.valid)
        assertTrue(verified.error ?: "no error", verified.error?.contains("777777") == true)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(forged) }

        // Corrupt block in the middle with an intact footer: the fast path still trusts END1.
        val corrupt = writeFile("fast_corrupt_block")
        flipByte(corrupt, payloadOffset(1) + 1)
        assertEquals(fileFrames.toLong(), SplgReader.countFrames(corrupt))
        val corruptVerified = SplgFormat.verify(corrupt)
        assertFalse(corruptVerified.valid)
        assertEquals(blockOffset(1), corruptVerified.firstInvalidBlockOffset)
        assertThrows(IllegalStateException::class.java) { SplgReader.strictCountFrames(corrupt) }
    }

    @Test
    fun verifyAcceptsValidEmptyContainer() {
        val empty = tempFile("valid_empty")
        SplgWriter(empty, sampleRate, blockFrames = blockFrames, startTimeMillis = startTime).use { }
        assertEquals((SplgFormat.HEADER_SIZE + 12).toLong(), empty.length())

        val result = SplgFormat.verify(empty)
        assertTrue(result.error ?: "no error", result.valid)
        assertNull(result.error)
        assertFalse(result.readFailure)
        assertNotNull(result.header)
        assertEquals(0L, result.blockCount)
        assertEquals(0L, result.frameCount)
        assertEquals(0L, result.durationMs)
        assertTrue(result.endMarkerPresent)
        assertEquals(0L, result.endMarkerTotalFrames)
        assertNull(result.firstInvalidBlockOffset)
        assertNull(result.truncationOffset)
        assertEquals(0L, SplgReader.strictCountFrames(empty))
        assertEquals(0L, SplgReader.scanFrames(empty))
        assertEquals(0L, SplgReader.countFrames(empty))
    }

    @Test
    fun verifyReportsReadFailureSeparatelyFromContentDamage() {
        // Lost access: a missing path and a directory cannot be opened for reading.
        val missing = File(
            File(System.getProperty("java.io.tmpdir")),
            "spectralog_strict_lost_access_${System.nanoTime()}.splg",
        )
        val missingResult = SplgFormat.verify(missing)
        assertFalse(missingResult.valid)
        assertTrue(missingResult.readFailure)
        assertNotNull(missingResult.error)
        assertNull(missingResult.header)

        val directory = File.createTempFile("spectralog_strict_dir_", "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }
        try {
            val directoryResult = SplgFormat.verify(directory)
            assertFalse(directoryResult.valid)
            assertTrue(directoryResult.readFailure)
            assertNotNull(directoryResult.error)
        } finally {
            directory.delete()
        }

        // Damaged content is reported as damage, never as a read failure.
        val badHeader = writeFile("read_failure_bad_header")
        flipByte(badHeader, 28)
        val badHeaderResult = SplgFormat.verify(badHeader)
        assertFalse(badHeaderResult.valid)
        assertFalse(badHeaderResult.readFailure)
        assertNotNull(badHeaderResult.error)

        val badCrc = writeFile("read_failure_bad_crc")
        flipByte(badCrc, payloadOffset(1) + 5)
        val badCrcResult = SplgFormat.verify(badCrc)
        assertFalse(badCrcResult.valid)
        assertFalse(badCrcResult.readFailure)

        val truncated = writeFile("read_failure_truncated")
        val bytes = truncated.readBytes()
        truncated.writeBytes(bytes.copyOfRange(0, bytes.size - 500))
        val truncatedResult = SplgFormat.verify(truncated)
        assertFalse(truncatedResult.valid)
        assertFalse(truncatedResult.readFailure)

        val valid = writeFile("read_failure_valid")
        val validResult = SplgFormat.verify(valid)
        assertTrue(validResult.error ?: "no error", validResult.valid)
        assertFalse(validResult.readFailure)
    }

    @Test
    fun verifyStreamsManyBlocksAndLeavesOriginalBytesUnchanged() {
        // 256 blocks stay bounded in memory per payload and exercise growth beyond
        // the single-block fixtures: the scan must accumulate counts, not hold the file.
        val manyBlocks = 256
        val frames = manyBlocks * blockFrames
        val file = tempFile("many_blocks")
        SplgWriter(
            file,
            sampleRate,
            SplgFormat.Codec.PCM16_RAW,
            blockFrames = blockFrames,
            startTimeMillis = startTime,
        ).use { writer ->
            writer.writePcm16(sine(frames))
        }
        val original = file.readBytes()
        val result = SplgFormat.verify(file)
        assertTrue(result.error ?: "no error", result.valid)
        assertFalse(result.readFailure)
        assertEquals(manyBlocks.toLong(), result.blockCount)
        assertEquals(frames.toLong(), result.frameCount)
        assertEquals(frames * 2L, result.encodedPayloadBytes)
        assertEquals(frames * 2L, result.rawPcmBytes)
        assertEquals(frames * 1000L / sampleRate, result.durationMs)
        assertTrue(result.endMarkerPresent)
        assertEquals(frames.toLong(), result.endMarkerTotalFrames)
        assertTrue("verification must not modify the recording", original.contentEquals(file.readBytes()))

        // Damaged content is also left exactly as found, apart from the injected fault.
        val damaged = writeFile("many_blocks_damaged")
        flipByte(damaged, payloadOffset(3) + 4)
        val damagedBefore = damaged.readBytes()
        val damagedResult = SplgFormat.verify(damaged)
        assertFalse(damagedResult.valid)
        assertFalse(damagedResult.readFailure)
        assertEquals(blockOffset(3), damagedResult.firstInvalidBlockOffset)
        assertTrue(damagedBefore.contentEquals(damaged.readBytes()))
    }
}
