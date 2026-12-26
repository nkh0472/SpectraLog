package dev.spectralog.core.format

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Tests for [SessionArchive]: deterministic zip layout, verbatim entry contents, fixed DOS
 * timestamps, the Markdown report contents (verification counts, metadata, included files,
 * UTC/omitted generated time, table escaping, no absolute paths), strict SPLG validation
 * before any output is written, input validation, and screenshot sanitization/duplicate rules.
 */
class SessionArchiveTest {
    private val tempDir: File = Files.createTempDirectory("spectralog_session_archive_").toFile()

    @After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    private val fullMetadata = SplgMetadata(
        audioSource = "Built-in microphone",
        sampleRate = 48_000,
        channels = 1,
        bitsPerSample = 16,
        codec = SplgFormat.Codec.PCM16_RAW,
        blockFrames = 1024,
        startTimeMs = 1_700_000_000_000L,
        analysis = SplgAnalysisMetadata(
            mode = "Spectral",
            fftSize = 4096,
            window = "Hann",
            hop = 2048,
            dcRemoval = true,
            filterPreset = "A-weighting",
            averaging = "Exponential",
        ),
        calibrationOffsetDb = -3.5,
        appVersion = "2.0.1",
    )

    private fun samples(frames: Int): ShortArray = ShortArray(frames) { i ->
        (((i * 37) % 2001) - 1000).toShort()
    }

    private fun splgFile(name: String, samples: ShortArray, metadata: SplgMetadata? = null): File {
        val file = File(tempDir, name)
        SplgWriter(
            file,
            sampleRate = 48_000,
            codec = SplgFormat.Codec.PCM16_RAW,
            blockFrames = 1024,
            startTimeMillis = 1_700_000_000_000L,
            metadata = metadata,
        ).use { it.writePcm16(samples) }
        return file
    }

    private fun writeBytes(name: String, bytes: ByteArray): File =
        File(tempDir, name).also { it.writeBytes(bytes) }

    private fun writeText(name: String, text: String): File =
        writeBytes(name, text.toByteArray(Charsets.UTF_8))

    private class TrackingOutputStream : ByteArrayOutputStream() {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    private data class ZipContent(val name: String, val bytes: ByteArray, val method: Int)

    private fun readZip(bytes: ByteArray): List<ZipContent> {
        val result = ArrayList<ZipContent>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                result.add(ZipContent(entry.name, zip.readBytes(), entry.method))
                zip.closeEntry()
            }
        }
        return result
    }

    private data class CentralHeader(
        val name: String,
        val method: Int,
        val dosTime: Int,
        val dosDate: Int,
        val extraLength: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
    )

    /** Parses the central directory (unlike local headers it always carries sizes/timestamps). */
    private fun centralHeaders(bytes: ByteArray): List<CentralHeader> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = bytes.size - 22
        while (eocd >= 0 && buf.getInt(eocd) != 0x06054b50) eocd--
        assertTrue("End of central directory record not found", eocd >= 0)
        val count = buf.getShort(eocd + 10).toInt() and 0xffff
        var pos = buf.getInt(eocd + 16)
        val headers = ArrayList<CentralHeader>(count)
        repeat(count) {
            assertEquals("Central directory signature", 0x02014b50, buf.getInt(pos))
            val method = buf.getShort(pos + 10).toInt() and 0xffff
            val dosTime = buf.getShort(pos + 12).toInt() and 0xffff
            val dosDate = buf.getShort(pos + 14).toInt() and 0xffff
            val compressedSize = buf.getInt(pos + 20).toLong() and 0xffffffffL
            val uncompressedSize = buf.getInt(pos + 24).toLong() and 0xffffffffL
            val nameLength = buf.getShort(pos + 28).toInt() and 0xffff
            val extraLength = buf.getShort(pos + 30).toInt() and 0xffff
            val commentLength = buf.getShort(pos + 32).toInt() and 0xffff
            val name = String(bytes, pos + 46, nameLength, Charsets.UTF_8)
            headers.add(
                CentralHeader(
                    name = name,
                    method = method,
                    dosTime = dosTime,
                    dosDate = dosDate,
                    extraLength = extraLength,
                    compressedSize = compressedSize,
                    uncompressedSize = uncompressedSize,
                ),
            )
            pos += 46 + nameLength + extraLength + commentLength
        }
        return headers
    }

    private fun assertRejectedWithoutOutput(
        request: SessionArchiveRequest,
        messagePart: String? = null,
    ) {
        val out = ByteArrayOutputStream()
        val error = assertThrows(IllegalArgumentException::class.java) {
            SessionArchive.write(request, out)
        }
        assertEquals("No zip bytes may be written for a rejected request", 0, out.size())
        if (messagePart != null) {
            assertTrue(
                "Expected message containing '$messagePart' but was '${error.message}'",
                error.message.orEmpty().contains(messagePart),
            )
        }
    }

    @Test
    fun write_fullArchive_writesFixedEntryOrderAndVerbatimContents() {
        val splg = splgFile("session.splg", samples(2500), fullMetadata)
        val statsCsv = writeText(
            "stats.csv",
            "timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db\n" +
                "1000,-20.00,-10.00,-70.00,1000.00,-30.00\n",
        )
        val extendedCsv = writeText(
            "extended.csv",
            "schema_version,leq_dbfs\n1,-20.00\n",
        )
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) +
            ByteArray(300) { (it * 7 + 3).toByte() }
        val jpgBytes = ByteArray(513) { (it * 13 + 1).toByte() }
        val shotOne = writeBytes("shot one.png", pngBytes)
        val graph = writeBytes("graph.jpg", jpgBytes)

        val request = SessionArchiveRequest(
            splgFile = splg,
            statsCsv = statsCsv,
            extendedCsv = extendedCsv,
            screenshots = listOf(shotOne, graph),
            appVersion = "2.1.0",
            generatedAtMs = 1_700_000_000_000L,
        )
        val out = TrackingOutputStream()
        val result = SessionArchive.write(request, out)
        assertFalse("write must not close the caller's stream", out.closed)
        assertEquals("session.csv", result.entryNames[1])
        assertEquals(splg.length(), result.splgBytes)
        assertEquals("session-report.md", result.reportName)

        val expectedNames = listOf(
            "session.splg",
            "session.csv",
            "session-extended.csv",
            "session-report.md",
            "screenshots/shot_one.png",
            "screenshots/graph.jpg",
        )
        assertEquals(expectedNames, result.entryNames)

        val zipContent = readZip(out.toByteArray())
        assertEquals(expectedNames, zipContent.map { it.name })
        assertArrayEquals(splg.readBytes(), zipContent[0].bytes)
        assertArrayEquals(statsCsv.readBytes(), zipContent[1].bytes)
        assertArrayEquals(extendedCsv.readBytes(), zipContent[2].bytes)
        assertArrayEquals(result.reportMarkdown.toByteArray(Charsets.UTF_8), zipContent[3].bytes)
        assertArrayEquals(pngBytes, zipContent[4].bytes)
        assertArrayEquals(jpgBytes, zipContent[5].bytes)
        for (entry in zipContent) {
            assertEquals("Entry ${entry.name} must be DEFLATED", ZipEntry.DEFLATED, entry.method)
        }
        for (header in centralHeaders(out.toByteArray())) {
            assertEquals("Entry ${header.name} must be DEFLATED", ZipEntry.DEFLATED, header.method)
        }
        // Entry 0 came verbatim from the SPLG file, so its zip metadata sizes match its bytes.
        val headers = centralHeaders(out.toByteArray())
        assertEquals(splg.length(), headers[0].uncompressedSize)
        assertEquals(pngBytes.size.toLong(), headers[4].uncompressedSize)

        val report = result.reportMarkdown
        val verified = SplgFormat.verify(splg)
        assertTrue(verified.valid)
        val ratio = String.format(Locale.ROOT, "%.4f", verified.compressionRatio)
        assertTrue(report.contains("# SpectraLog Session Archive"))
        assertTrue(report.contains("- Source: session.splg"))
        assertTrue(report.contains("- Generated: 2023-11-14T22:13:20Z"))
        assertTrue(report.contains("- App version: 2.1.0"))
        assertTrue(report.contains("| Status | valid |"))
        assertTrue(report.contains("| Frames | 2500 |"))
        assertTrue(report.contains("| Blocks | 3 |"))
        assertTrue(report.contains("| Duration (ms) | 52 |"))
        assertTrue(report.contains("| Encoded payload bytes | ${verified.encodedPayloadBytes} |"))
        assertTrue(report.contains("| Raw PCM bytes | ${verified.rawPcmBytes} |"))
        assertTrue(report.contains("| Compression ratio | $ratio |"))
        assertTrue(report.contains("| audioSource | Built-in microphone |"))
        assertTrue(report.contains("| sampleRate | 48000 |"))
        assertTrue(report.contains("| channels | 1 |"))
        assertTrue(report.contains("| bitsPerSample | 16 |"))
        assertTrue(report.contains("| codec | PCM16_RAW |"))
        assertTrue(report.contains("| startTimeMs | 1700000000000 |"))
        assertTrue(report.contains("| appVersion | 2.0.1 |"))
        assertTrue(report.contains("| calibrationOffsetDb | -3.5 |"))
        assertTrue(report.contains("| analysis.mode | Spectral |"))
        assertTrue(report.contains("| analysis.fftSize | 4096 |"))
        assertTrue(report.contains("| analysis.window | Hann |"))
        assertTrue(report.contains("| analysis.hop | 2048 |"))
        assertTrue(report.contains("| analysis.dcRemoval | true |"))
        assertTrue(report.contains("| analysis.filterPreset | A-weighting |"))
        assertTrue(report.contains("| analysis.averaging | Exponential |"))
        assertTrue(report.contains("| session.csv | Legacy per-second statistics CSV |"))
        assertTrue(report.contains("| session-extended.csv | Extended statistics CSV |"))
        assertTrue(report.contains("| session-report.md | This report |"))
        assertTrue(report.contains("| screenshots/shot_one.png | Screenshot 1 |"))
        assertTrue(report.contains("| screenshots/graph.jpg | Screenshot 2 |"))
        assertTrue(report.contains("without network access"))
        assertFalse("Report must not contain the temp directory path", report.contains(tempDir.absolutePath))
        assertFalse("Report must not contain the canonical temp path", report.contains(tempDir.canonicalPath))
        assertFalse("Report must not list the unsanitized screenshot filename", report.contains("shot one.png"))
    }

    @Test
    fun write_repeatedWritesAreByteIdenticalAcrossTimeZonesWithFixedDosTimestamps() {
        val splg = splgFile("deterministic.splg", samples(2500), fullMetadata)
        val statsCsv = writeText("stats.csv", "timestamp_ms,rms_dbfs\n1,-20.00\n")
        val extendedCsv = writeText("ext.csv", "schema_version,leq_dbfs\n1,-20.00\n")
        val shot = writeBytes("pic.png", ByteArray(1000) { (it * 3).toByte() })
        val request = SessionArchiveRequest(
            splgFile = splg,
            statsCsv = statsCsv,
            extendedCsv = extendedCsv,
            screenshots = listOf(shot),
            generatedAtMs = 1_700_000_000_123L,
        )

        val originalZone = TimeZone.getDefault()
        val utcBytes: ByteArray
        val kiritimatiBytes: ByteArray
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            utcBytes = ByteArrayOutputStream().also { SessionArchive.write(request, it) }.toByteArray()
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            kiritimatiBytes = ByteArrayOutputStream().also { SessionArchive.write(request, it) }.toByteArray()
        } finally {
            TimeZone.setDefault(originalZone)
        }

        assertArrayEquals(
            "Same inputs must produce byte-identical zips regardless of the default timezone",
            utcBytes,
            kiritimatiBytes,
        )

        val expectedNames = listOf(
            "deterministic.splg",
            "deterministic.csv",
            "deterministic-extended.csv",
            "deterministic-report.md",
            "screenshots/pic.png",
        )
        val headers = centralHeaders(utcBytes)
        assertEquals(expectedNames, headers.map { it.name })
        val content = readZip(utcBytes)
        assertEquals(expectedNames, content.map { it.name })
        for (header in headers) {
            assertEquals("method for ${header.name}", ZipEntry.DEFLATED, header.method)
            assertEquals("DOS time for ${header.name}", 0, header.dosTime)
            // 1980-01-01: ((1980 - 1980) << 9) | (1 << 5) | 1
            assertEquals("DOS date for ${header.name}", 0x21, header.dosDate)
            assertEquals("no extra field for ${header.name}", 0, header.extraLength)
        }
        for (index in headers.indices) {
            assertEquals(headers[index].uncompressedSize, content[index].bytes.size.toLong())
            assertTrue(headers[index].compressedSize > 0L)
        }
        val report = String(content.first { it.name == "deterministic-report.md" }.bytes, Charsets.UTF_8)
        assertTrue(report.contains("- Generated: 2023-11-14T22:13:20.123Z"))
    }

    @Test
    fun write_omitsOptionalEntriesAndUnknownGeneratedTimeWhenNotProvided() {
        val splg = splgFile("plain.splg", samples(1500))
        val out = ByteArrayOutputStream()
        val result = SessionArchive.write(
            SessionArchiveRequest(splgFile = splg, generatedAtMs = null),
            out,
        )

        assertEquals(listOf("plain.splg", "plain-report.md"), result.entryNames)
        val content = readZip(out.toByteArray())
        assertEquals(listOf("plain.splg", "plain-report.md"), content.map { it.name })
        assertArrayEquals(splg.readBytes(), content[0].bytes)
        assertArrayEquals(result.reportMarkdown.toByteArray(Charsets.UTF_8), content[1].bytes)

        val report = result.reportMarkdown
        assertTrue(report.contains("- Generated: unknown"))
        assertTrue(report.contains("- App version: unknown"))
        assertFalse("No timestamp may appear when generatedAtMs is null", Regex("\\d{4}-\\d{2}-\\d{2}T").containsMatchIn(report))
        assertTrue(report.contains("No optional metadata section is present in the SPLG file."))
        assertTrue(report.contains("Analysis metadata: unknown"))
        assertTrue(report.contains("| plain.splg |"))
        assertTrue(report.contains("| plain-report.md | This report |"))
        assertTrue(report.contains("| Frames | 1500 |"))
        assertTrue(report.contains("| Blocks | 2 |"))
        assertFalse(report.contains("plain.csv"))
        assertFalse(report.contains("-extended.csv"))
        assertFalse(report.contains("screenshots/"))
        assertFalse(report.contains("Built-in microphone"))
    }

    @Test
    fun write_rejectsInvalidSplgBeforeWritingAnything() {
        val valid = splgFile("valid.splg", samples(2500), fullMetadata)
        val validBytes = valid.readBytes()

        // Corrupt one byte near the end (inside the last block payload or footer).
        val corruptBytes = validBytes.copyOf()
        val corruptIndex = corruptBytes.size - 20
        corruptBytes[corruptIndex] = (corruptBytes[corruptIndex].toInt() xor 0x5a).toByte()
        val corrupt = writeBytes("corrupt.splg", corruptBytes)
        val corruptVerify = SplgFormat.verify(corrupt)
        assertFalse(corruptVerify.valid)
        val corruptError = corruptVerify.error
        assertNotNull(corruptError)
        val statsCsv = writeText("stats.csv", "timestamp_ms,rms_dbfs\n")
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = corrupt, statsCsv = statsCsv),
            messagePart = "Invalid SPLG file: $corruptError",
        )

        // Truncated header.
        val truncated = writeBytes("truncated.splg", validBytes.copyOf(20))
        val truncatedVerify = SplgFormat.verify(truncated)
        assertFalse(truncatedVerify.valid)
        assertNotNull(truncatedVerify.error)
        assertRejectedWithoutOutput(
            SessionArchiveRequest(
                splgFile = truncated,
                statsCsv = statsCsv,
                screenshots = listOf(writeBytes("shot.png", byteArrayOf(1, 2, 3))),
            ),
            messagePart = "Invalid SPLG file: ${truncatedVerify.error}",
        )

        // A valid-looking END1 with a corrupted payload CRC is still rejected.
        val flippedBlockBytes = validBytes.copyOf()
        flippedBlockBytes[SplgFormat.HEADER_SIZE + SplgFormat.BLOCK_HEADER_SIZE + 10] =
            (flippedBlockBytes[SplgFormat.HEADER_SIZE + SplgFormat.BLOCK_HEADER_SIZE + 10].toInt() xor 0x01).toByte()
        val badBlock = writeBytes("badblock.splg", flippedBlockBytes)
        val badBlockVerify = SplgFormat.verify(badBlock)
        assertFalse(badBlockVerify.valid)
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = badBlock),
            messagePart = "Invalid SPLG file: ${badBlockVerify.error}",
        )
    }

    @Test
    fun write_rejectsInvalidInputsWithoutWritingAnything() {
        val splg = splgFile("reject.splg", samples(1000), fullMetadata)
        val statsCsv = writeText("stats.csv", "timestamp_ms,rms_dbfs\n")
        val shot = writeBytes("shot.png", byteArrayOf(1, 2, 3, 4))

        // Missing / non-regular SPLG.
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = File(tempDir, "missing.splg")),
            messagePart = "SPLG input is not a regular file",
        )
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = tempDir),
            messagePart = "SPLG input is not a regular file",
        )

        // Missing / non-regular CSVs.
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, statsCsv = File(tempDir, "missing.csv")),
            messagePart = "Stats CSV is not a regular file",
        )
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, extendedCsv = File(tempDir, "missing-ext.csv")),
            messagePart = "Extended statistics CSV is not a regular file",
        )
        val directory = File(tempDir, "a-directory").also { assertTrue(it.mkdirs()) }
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, statsCsv = directory),
            messagePart = "Stats CSV is not a regular file",
        )

        // Missing, extensionless, and unsafe-extension screenshots.
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = listOf(File(tempDir, "missing.png"))),
            messagePart = "Screenshot is not a regular file",
        )
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = listOf(writeBytes("noextension", byteArrayOf(1)))),
            messagePart = "Unsupported screenshot file name",
        )
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = listOf(writeBytes("shot.p!g", byteArrayOf(1)))),
            messagePart = "Unsupported screenshot file name",
        )
        assertRejectedWithoutOutput(
            SessionArchiveRequest(
                splgFile = splg,
                screenshots = listOf(writeBytes("shot.verylongextension", byteArrayOf(1))),
            ),
            messagePart = "Unsupported screenshot file name",
        )

        // Duplicate screenshot names after sanitization (also case-insensitive).
        val spaced = writeBytes("shot one.png", byteArrayOf(1))
        val underscored = writeBytes("shot_one.png", byteArrayOf(2))
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = listOf(spaced, underscored)),
            messagePart = "Duplicate screenshot entry name",
        )
        val upper = writeBytes("Shot.PNG", byteArrayOf(3))
        val lower = writeBytes("shot.png", byteArrayOf(4))
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = listOf(upper, lower)),
            messagePart = "Duplicate screenshot entry name",
        )

        // Screenshot count and size bounds.
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = List(SessionArchive.MAX_SCREENSHOTS + 1) { shot }),
            messagePart = "Too many screenshots",
        )
        val huge = File(tempDir, "huge.png")
        RandomAccessFile(huge, "rw").use { it.setLength(SessionArchive.MAX_SCREENSHOT_BYTES + 1L) }
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, screenshots = listOf(huge)),
            messagePart = "Screenshot is too large",
        )

        // Invalid generated time.
        assertRejectedWithoutOutput(
            SessionArchiveRequest(splgFile = splg, statsCsv = statsCsv, generatedAtMs = -1L),
            messagePart = "generatedAtMs must not be negative",
        )
    }

    @Test
    fun write_sanitizesNamesAndDoesNotLeakAbsolutePaths() {
        val metadata = fullMetadata.copy(
            audioSource = "C:\\Users\\secret\\mic.wav",
            appVersion = "1.0.0",
        )
        val splg = splgFile("Live Session #1.splg", samples(1000), metadata)
        val shotOne = writeBytes("shot #1.png", byteArrayOf(9, 8, 7))
        val shotTwo = writeBytes("Second Shot.JPG", byteArrayOf(6, 5, 4))
        val request = SessionArchiveRequest(
            splgFile = splg,
            screenshots = listOf(shotOne, shotTwo),
            generatedAtMs = 0L,
        )
        val out = ByteArrayOutputStream()
        val result = SessionArchive.write(request, out)

        val expectedNames = listOf(
            "Live_Session__1.splg",
            "Live_Session__1-report.md",
            "screenshots/shot__1.png",
            "screenshots/Second_Shot.JPG",
        )
        assertEquals(expectedNames, result.entryNames)
        assertEquals("Live_Session__1-report.md", result.reportName)
        assertEquals(expectedNames, readZip(out.toByteArray()).map { it.name })
        assertEquals(expectedNames, centralHeaders(out.toByteArray()).map { it.name })

        val report = result.reportMarkdown
        assertTrue(report.contains("- Source: Live Session #1.splg"))
        assertTrue(report.contains("- Generated: 1970-01-01T00:00:00Z"))
        assertTrue(report.contains("- App version: 1.0.0"))
        assertTrue(report.contains("| audioSource | mic.wav |"))
        assertTrue(report.contains("| screenshots/shot__1.png | Screenshot 1 |"))
        assertTrue(report.contains("| screenshots/Second_Shot.JPG | Screenshot 2 |"))
        assertFalse(report.contains(tempDir.absolutePath))
        assertFalse(report.contains("Users"))
        assertFalse(report.contains("secret"))
        assertFalse(report.contains("C:\\"))
        assertFalse(report.contains("shot #1.png"))
    }

    @Test
    fun write_escapesMarkdownTableValues() {
        val metadata = fullMetadata.copy(
            audioSource = "Mic | Left\r\nRight",
            analysis = SplgAnalysisMetadata(
                mode = "A|B\nC",
                fftSize = 2048,
                window = "Hann",
                hop = 1024,
                dcRemoval = false,
                filterPreset = "flat",
                averaging = "linear",
            ),
        )
        val splg = splgFile("escape.splg", samples(1000), metadata)
        val result = SessionArchive.write(SessionArchiveRequest(splgFile = splg), ByteArrayOutputStream())
        val report = result.reportMarkdown
        assertTrue(report.contains("| audioSource | Mic \\| Left Right |"))
        assertTrue(report.contains("| analysis.mode | A\\|B C |"))
        assertFalse("Raw newline inside a metadata value must be flattened", report.contains("Left\nRight"))
        // The table row count must stay stable: one table line per field.
        assertTrue(report.lines().any { it == "| audioSource | Mic \\| Left Right |" })
        assertTrue(report.lines().any { it == "| analysis.mode | A\\|B C |" })
    }

    @Test
    fun write_bandMetadataOmitsFftOnlyReportRows() {
        val metadata = fullMetadata.copy(
            analysis = SplgAnalysisMetadata(
                mode = SplgAnalysisMetadata.MODE_THIRD_OCTAVE,
                hop = 1200,
                filterPreset = "SPEECH_BAND",
                averaging = "POWER_AVERAGE",
            ),
        )
        val splg = splgFile("band.splg", samples(1000), metadata)
        val result = SessionArchive.write(SessionArchiveRequest(splgFile = splg), ByteArrayOutputStream())
        val report = result.reportMarkdown

        assertTrue(report.contains("| analysis.mode | THIRD_OCTAVE |"))
        assertTrue(report.contains("| analysis.hop | 1200 |"))
        assertTrue(report.contains("| analysis.filterPreset | SPEECH_BAND |"))
        assertTrue(report.contains("| analysis.averaging | POWER_AVERAGE |"))
        assertFalse(report.contains("analysis.fftSize"))
        assertFalse(report.contains("analysis.window"))
        assertFalse(report.contains("analysis.dcRemoval"))
    }

    @Test
    fun write_missingAnalysisReportsModeUnknown() {
        val metadata = fullMetadata.copy(analysis = null)
        val splg = splgFile("no-analysis.splg", samples(1000), metadata)
        val result = SessionArchive.write(SessionArchiveRequest(splgFile = splg), ByteArrayOutputStream())
        val report = result.reportMarkdown

        assertTrue(report.contains("| analysis.mode | unknown |"))
        assertFalse(report.contains("analysis.fftSize"))
        assertFalse(report.contains("analysis.window"))
    }

    @Test
    fun write_recordOnlyWithoutAnalysisOmitsProcessingRows() {
        val metadata = fullMetadata.copy(
            analysis = SplgAnalysisMetadata(
                mode = SplgAnalysisMetadata.MODE_RECORD_ONLY,
                hop = 1200,
            ),
        )
        val splg = splgFile("record-only.splg", samples(1000), metadata)
        val result = SessionArchive.write(SessionArchiveRequest(splgFile = splg), ByteArrayOutputStream())
        val report = result.reportMarkdown

        assertTrue(report.contains("| analysis.mode | RECORD_ONLY |"))
        assertFalse(report.contains("analysis.fftSize"))
        assertFalse(report.contains("analysis.hop"))
        assertFalse(report.contains("analysis.filterPreset"))
        assertFalse(report.contains("analysis.averaging"))
    }

    @Test
    fun write_missingAnalysisValuesShowUnknown() {
        val metadata = fullMetadata.copy(
            analysis = SplgAnalysisMetadata(
                mode = SplgAnalysisMetadata.MODE_FFT,
                hop = 1200,
            ),
        )
        val splg = splgFile("partial-analysis.splg", samples(1000), metadata)
        val result = SessionArchive.write(SessionArchiveRequest(splgFile = splg), ByteArrayOutputStream())
        val report = result.reportMarkdown

        assertTrue(report.contains("| analysis.fftSize | unknown |"))
        assertTrue(report.contains("| analysis.window | unknown |"))
        assertTrue(report.contains("| analysis.filterPreset | unknown |"))
        assertTrue(report.contains("| analysis.averaging | unknown |"))
        assertTrue(report.contains("| analysis.dcRemoval | false |"))
    }

    @Test
    fun write_reportUsesFileMetadataOnlyAndIsRepeatable() {
        val splg = splgFile("repeat.splg", samples(1500), fullMetadata)
        val first = SessionArchive.write(
            SessionArchiveRequest(splgFile = splg, appVersion = "2.1.0"),
            ByteArrayOutputStream(),
        )
        val second = SessionArchive.write(
            SessionArchiveRequest(splgFile = splg, appVersion = "2.1.0"),
            ByteArrayOutputStream(),
        )

        assertEquals(first.reportMarkdown, second.reportMarkdown)
        assertTrue(first.reportMarkdown.contains("| analysis.mode | Spectral |"))
    }
}
