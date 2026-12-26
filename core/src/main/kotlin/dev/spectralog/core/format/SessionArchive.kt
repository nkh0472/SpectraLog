package dev.spectralog.core.format

import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Inputs for one local zip export of a recorded session.
 *
 * @property splgFile capture to export; must be a regular, readable file accepted by
 *   [SplgFormat.verify] with the strict defaults.
 * @property statsCsv optional legacy per-second statistics CSV (for example written by
 *   [StatsCsvWriter]).
 * @property extendedCsv optional extended statistics CSV (for example written by
 *   [ExtendedStatsCsv]).
 * @property screenshots optional screenshot files copied byte-for-byte under `screenshots/`.
 * @property appVersion optional application version reported in the archive report.
 * @property generatedAtMs optional generation time in Unix milliseconds. When null the report
 *   records `unknown` instead of reading the clock, so the archive stays reproducible.
 */
data class SessionArchiveRequest(
    val splgFile: File,
    val statsCsv: File? = null,
    val extendedCsv: File? = null,
    val screenshots: List<File> = emptyList(),
    val appVersion: String? = null,
    val generatedAtMs: Long? = null,
)

/**
 * Result of [SessionArchive.write].
 *
 * @property entryNames zip entry names in the order they were written.
 * @property splgBytes size of the source SPLG file in bytes.
 * @property reportName entry name of the generated Markdown report.
 * @property reportMarkdown the complete report text, identical to the bytes of [reportName].
 */
data class SessionArchiveResult(
    val entryNames: List<String>,
    val splgBytes: Long,
    val reportName: String,
    val reportMarkdown: String,
)

/**
 * Builds a self-contained, fully local session archive (zip) from an SPLG capture and optional
 * companion files. No network access and no companion files outside the request are used.
 *
 * Zip layout, written in exactly this order:
 * 1. `<stem>.splg` - the SPLG source copied byte-for-byte.
 * 2. `<stem>.csv` - legacy statistics CSV, when [SessionArchiveRequest.statsCsv] is given.
 * 3. `<stem>-extended.csv` - extended statistics CSV, when
 *    [SessionArchiveRequest.extendedCsv] is given.
 * 4. `<stem>-report.md` - deterministic Markdown report generated locally.
 * 5. `screenshots/<sanitized name>` - one entry per screenshot, original extension kept.
 *
 * `<stem>` is the SPLG filename stem sanitized to safe ASCII (`[A-Za-z0-9._-]`); characters
 * outside that set become `_`. Screenshot names are sanitized the same way; their extension must
 * be 1-8 ASCII letters/digits. Duplicate screenshot entry names (case-insensitive, after
 * sanitization) are rejected rather than renamed.
 *
 * Determinism and safety:
 * - The SPLG file is verified first with [SplgFormat.verify]; an invalid capture throws
 *   [IllegalArgumentException] whose message contains the verification error.
 * - All request inputs (regular files, readability, screenshot count/size bounds, duplicate
 *   names) are validated before any byte is written to the caller's stream.
 * - Every entry uses [ZipEntry.DEFLATED] at the default deflate level and a fixed DOS timestamp
 *   of 1980-01-01 00:00:00 with no extended timestamp extra field (see [beginEntry]). No
 *   clock/random/timezone-dependent fields are written (CRC/size data descriptors are derived
 *   only from content), so writing the same inputs twice produces byte-identical zips (for a
 *   fixed [SessionArchiveRequest.generatedAtMs] or null), even if the JVM default timezone
 *   changes between writes.
 * - Entry contents are streamed with a fixed buffer; the SPLG file is never loaded whole into
 *   memory.
 * - No wall-clock time is read; the report only shows a generated time when the request gives
 *   [SessionArchiveRequest.generatedAtMs] (formatted as UTC ISO-8601).
 *
 * Stream ownership matches [ExtendedStatsCsv.write]: [write] flushes and finishes the zip but
 * never closes [out]; the caller owns and should close it. If an I/O error occurs while
 * streaming an entry after validation, the exception propagates and [out] may contain a partial
 * zip; validation failures never write anything.
 */
object SessionArchive {
    /** Maximum number of screenshots accepted in one archive. */
    const val MAX_SCREENSHOTS = 64

    /** Maximum size of a single screenshot file. */
    const val MAX_SCREENSHOT_BYTES = 64L * 1024L * 1024L

    /** Maximum combined size of all screenshot files. */
    const val MAX_TOTAL_SCREENSHOT_BYTES = 256L * 1024L * 1024L

    /** Fallback stem when the SPLG filename has no usable ASCII characters. */
    const val DEFAULT_BASE_NAME = "session"

    private const val MAX_BASE_NAME_LENGTH = 80
    private const val SCREENSHOT_DIRECTORY = "screenshots"
    private const val COPY_BUFFER_BYTES = 64 * 1024
    private const val REPORT_EXTENSION = "-report.md"
    private val DOS_EPOCH_LOCAL: LocalDateTime = LocalDateTime.of(1980, 1, 1, 0, 0)
    private val SCREENSHOT_EXTENSION = Regex("[A-Za-z0-9]{1,8}")
    private val WINDOWS_ABSOLUTE_PATH = Regex("^[A-Za-z]:[\\\\/]")

    /**
     * Writes a deterministic session zip for [request] to [out] and returns a description of
     * what was written. [out] is flushed but not closed.
     *
     * @throws IllegalArgumentException when the SPLG capture fails strict verification, an
     *   input is missing/not a regular file/unreadable, a screenshot name or duplicate entry
     *   name is rejected, or a screenshot violates the size/count bounds. Nothing is written to
     *   [out] in that case.
     */
    fun write(request: SessionArchiveRequest, out: OutputStream): SessionArchiveResult {
        // Verify the source SPLG first, before touching the output stream or any other input.
        val splgFile = request.splgFile
        require(splgFile.isFile) { "SPLG input is not a regular file: ${splgFile.name}" }
        require(splgFile.canRead()) { "SPLG input is not readable: ${splgFile.name}" }
        val verified = SplgFormat.verify(splgFile)
        require(verified.valid) {
            "Invalid SPLG file: ${verified.error ?: "unknown verification error"}"
        }

        val generatedAtMs = request.generatedAtMs
        require(generatedAtMs == null || generatedAtMs >= 0L) {
            "generatedAtMs must not be negative: $generatedAtMs"
        }
        val generatedAt = generatedAtMs?.let {
            DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(it))
        }

        val baseName = sanitizeBaseName(splgFile.name)
        val statsCsv = request.statsCsv?.also { requireReadableFile(it, "Stats CSV") }
        val extendedCsv = request.extendedCsv?.also { requireReadableFile(it, "Extended statistics CSV") }
        val screenshots = validateScreenshots(request.screenshots)

        val splgName = "$baseName.splg"
        val statsName = statsCsv?.let { "$baseName.csv" }
        val extendedName = extendedCsv?.let { "$baseName-extended.csv" }
        val reportName = "$baseName$REPORT_EXTENSION"
        val splgBytes = splgFile.length()

        val report = buildReport(
            splgFileName = splgFile.name,
            splgEntryName = splgName,
            splgBytes = splgBytes,
            request = request,
            verified = verified,
            generatedAt = generatedAt,
            statsCsvName = statsName,
            extendedCsvName = extendedName,
            reportName = reportName,
            screenshots = screenshots,
        )
        val reportBytes = report.toByteArray(Charsets.UTF_8)

        // Everything is validated and rendered; only now start writing zip entries.
        val entryNames = ArrayList<String>()
        val zip = ZipOutputStream(out, Charsets.UTF_8)
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)

        writeFileEntry(zip, splgName, splgFile)
        entryNames.add(splgName)
        if (statsCsv != null && statsName != null) {
            writeFileEntry(zip, statsName, statsCsv)
            entryNames.add(statsName)
        }
        if (extendedCsv != null && extendedName != null) {
            writeFileEntry(zip, extendedName, extendedCsv)
            entryNames.add(extendedName)
        }
        writeBytesEntry(zip, reportName, reportBytes)
        entryNames.add(reportName)
        for (screenshot in screenshots) {
            writeFileEntry(zip, screenshot.entryName, screenshot.file)
            entryNames.add(screenshot.entryName)
        }
        zip.finish()
        zip.flush()

        return SessionArchiveResult(
            entryNames = entryNames.toList(),
            splgBytes = splgBytes,
            reportName = reportName,
            reportMarkdown = report,
        )
    }

    private data class ScreenshotInput(val entryName: String, val file: File)

    private fun requireReadableFile(file: File, label: String) {
        require(file.isFile) { "$label is not a regular file: ${file.name}" }
        require(file.canRead()) { "$label is not readable: ${file.name}" }
    }

    private fun validateScreenshots(screenshots: List<File>): List<ScreenshotInput> {
        require(screenshots.size <= MAX_SCREENSHOTS) {
            "Too many screenshots: ${screenshots.size} (maximum $MAX_SCREENSHOTS)"
        }
        val seenNames = HashSet<String>()
        var totalBytes = 0L
        val result = ArrayList<ScreenshotInput>(screenshots.size)
        for (file in screenshots) {
            require(file.isFile) { "Screenshot is not a regular file: ${file.name}" }
            require(file.canRead()) { "Screenshot is not readable: ${file.name}" }
            val size = file.length()
            require(size <= MAX_SCREENSHOT_BYTES) {
                "Screenshot is too large: ${file.name} ($size bytes, maximum $MAX_SCREENSHOT_BYTES)"
            }
            totalBytes += size
            require(totalBytes <= MAX_TOTAL_SCREENSHOT_BYTES) {
                "Screenshots are too large in total ($totalBytes bytes, maximum $MAX_TOTAL_SCREENSHOT_BYTES)"
            }
            val entryName = screenshotEntryName(file.name)
                ?: throw IllegalArgumentException(
                    "Unsupported screenshot file name (requires a 1-8 character ASCII extension): ${file.name}",
                )
            // Zip names are case-sensitive, but extraction on common filesystems is not; reject
            // names that would collide after sanitization regardless of case.
            require(seenNames.add(entryName.lowercase(Locale.ROOT))) {
                "Duplicate screenshot entry name after sanitization: $entryName"
            }
            result.add(ScreenshotInput(entryName, file))
        }
        return result
    }

    private fun sanitizeBaseName(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        return sanitizeNameComponent(stem, DEFAULT_BASE_NAME)
    }

    /** Maps [raw] to safe ASCII (`[A-Za-z0-9._-]`), trimming leading/trailing dots. */
    private fun sanitizeNameComponent(raw: String, fallback: String): String {
        val mapped = StringBuilder(raw.length)
        for (ch in raw) {
            mapped.append(if (isSafeNameChar(ch)) ch else '_')
        }
        var result = mapped.toString().trim('.')
        if (result.length > MAX_BASE_NAME_LENGTH) {
            result = result.substring(0, MAX_BASE_NAME_LENGTH).trimEnd('.')
        }
        return if (result.isEmpty() || result == "." || result == "..") fallback else result
    }

    private fun isSafeNameChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-'

    /** Returns the sanitized `screenshots/...` entry name, or null for an unsafe extension. */
    private fun screenshotEntryName(fileName: String): String? {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return null
        val extension = fileName.substring(dot + 1)
        if (!SCREENSHOT_EXTENSION.matches(extension)) return null
        val stem = sanitizeNameComponent(fileName.substring(0, dot), "screenshot")
        return "$SCREENSHOT_DIRECTORY/$stem.$extension"
    }

    private fun buildReport(
        splgFileName: String,
        splgEntryName: String,
        splgBytes: Long,
        request: SessionArchiveRequest,
        verified: SplgFormat.VerifyResult,
        generatedAt: String?,
        statsCsvName: String?,
        extendedCsvName: String?,
        reportName: String,
        screenshots: List<ScreenshotInput>,
    ): String {
        val metadata = verified.metadata
        val header = verified.header
        val appVersion = request.appVersion ?: metadata?.appVersion
        return buildString {
            fun line(text: String = "") {
                append(text)
                append('\n')
            }
            fun row(field: String, value: String) {
                line("| ${escapeMarkdown(field)} | ${escapeMarkdown(value)} |")
            }

            line("# SpectraLog Session Archive")
            line()
            line("- Source: ${escapeMarkdown(splgFileName)}")
            line("- Generated: ${generatedAt ?: "unknown"}")
            line("- App version: ${escapeMarkdown(appVersion?.let(::stripAbsolutePath) ?: "unknown")}")
            line()

            line("## SPLG verification")
            line()
            line("| Field | Value |")
            line("| --- | --- |")
            row("Status", "valid")
            if (header != null) {
                row("Format version", header.version.toString())
                row("Codec", header.codec.name)
                row("Sample rate (Hz)", header.sampleRate.toString())
                row("Channels", header.channels.toString())
                row("Bits per sample", header.bitsPerSample.toString())
                row("Block frames", header.blockFrames.toString())
                row("Start time (ms)", header.startTimeMillis.toString())
            }
            row("Frames", verified.frameCount.toString())
            row("Duration (ms)", verified.durationMs.toString())
            row("Blocks", verified.blockCount.toString())
            row("Encoded payload bytes", verified.encodedPayloadBytes.toString())
            row("Raw PCM bytes", verified.rawPcmBytes.toString())
            row("Compression ratio", String.format(Locale.ROOT, "%.4f", verified.compressionRatio))
            line()

            line("## Recording metadata")
            line()
            if (metadata == null) {
                line("No optional metadata section is present in the SPLG file.")
                line()
                line("Analysis metadata: unknown")
            } else {
                line("| Field | Value |")
                line("| --- | --- |")
                row("schemaVersion", metadata.schemaVersion.toString())
                metadata.audioSource?.let { row("audioSource", stripAbsolutePath(it)) }
                metadata.sampleRate?.let { row("sampleRate", it.toString()) }
                metadata.channels?.let { row("channels", it.toString()) }
                metadata.bitsPerSample?.let { row("bitsPerSample", it.toString()) }
                metadata.codec?.let { row("codec", it.name) }
                metadata.blockFrames?.let { row("blockFrames", it.toString()) }
                metadata.startTimeMs?.let { row("startTimeMs", it.toString()) }
                metadata.appVersion?.let { row("appVersion", stripAbsolutePath(it)) }
                metadata.calibrationOffsetDb?.let { row("calibrationOffsetDb", it.toString()) }
                metadata.micCorrectionSha256?.let { row("micCorrectionSha256", it) }
                val analysis = metadata.analysis
                if (analysis == null) {
                    row("analysis.mode", "unknown")
                } else {
                    val mode = stripAbsolutePath(analysis.mode)
                    row("analysis.mode", mode.ifEmpty { "unknown" })
                    if (mode != SplgAnalysisMetadata.MODE_RECORD_ONLY) {
                        if (!SplgAnalysisMetadata.omitsFftFields(mode)) {
                            row(
                                "analysis.fftSize",
                                analysis.fftSize.takeIf { it > 0 }?.toString() ?: "unknown",
                            )
                            row("analysis.window", stripAbsolutePath(analysis.window).ifEmpty { "unknown" })
                            row("analysis.dcRemoval", analysis.dcRemoval.toString())
                        }
                        row(
                            "analysis.hop",
                            analysis.hop.takeIf { it > 0 }?.toString() ?: "unknown",
                        )
                        row(
                            "analysis.filterPreset",
                            stripAbsolutePath(analysis.filterPreset).ifEmpty { "unknown" },
                        )
                        row(
                            "analysis.averaging",
                            stripAbsolutePath(analysis.averaging).ifEmpty { "unknown" },
                        )
                    }
                }
                metadata.source?.let { source ->
                    source.channels?.let { row("source.channels", it.toString()) }
                    source.bitsPerSample?.let { row("source.bitsPerSample", it.toString()) }
                    source.sampleRate?.let { row("source.sampleRate", it.toString()) }
                    source.rf64?.let { row("source.rf64", it.toString()) }
                    source.downmix?.let { row("source.downmix", stripAbsolutePath(it)) }
                }
            }
            line()

            line("## Included files")
            line()
            line("| Entry | Description |")
            line("| --- | --- |")
            row(splgEntryName, "SPLG capture, verified ($splgBytes bytes)")
            if (statsCsvName != null) row(statsCsvName, "Legacy per-second statistics CSV")
            if (extendedCsvName != null) row(extendedCsvName, "Extended statistics CSV")
            row(reportName, "This report")
            for ((index, screenshot) in screenshots.withIndex()) {
                row(screenshot.entryName, "Screenshot ${index + 1}")
            }
            line()

            line("## Notes")
            line()
            line(
                "This archive was produced locally by SpectraLog without network access. " +
                    "Entry bytes are copied verbatim from the local source files and only " +
                    "basenames/entry names are recorded here.",
            )
            line(
                "The archive is reproducible: fixed entry order, fixed 1980-01-01 00:00:00 DOS " +
                    "timestamps and fixed deflate settings. A generated time is only recorded " +
                    "when the caller supplies generatedAtMs.",
            )
            line()
        }
    }

    /** Flattens newlines and escapes table separators so a value cannot break the report table. */
    private fun escapeMarkdown(value: String): String = value
        .replace("\r\n", " ")
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace("|", "\\|")

    /** Replaces an absolute path with its final component so no absolute path leaks into a report. */
    private fun stripAbsolutePath(value: String): String {
        val trimmed = value.trim()
        val absolute = trimmed.startsWith("/") ||
            trimmed.startsWith("\\") ||
            WINDOWS_ABSOLUTE_PATH.containsMatchIn(trimmed)
        if (!absolute) return value
        return trimmed.split('/', '\\').lastOrNull { it.isNotEmpty() } ?: ""
    }

    private fun writeFileEntry(zip: ZipOutputStream, entryName: String, file: File) {
        beginEntry(zip, entryName)
        FileInputStream(file).use { input ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) zip.write(buffer, 0, read)
            }
        }
        zip.closeEntry()
    }

    private fun writeBytesEntry(zip: ZipOutputStream, entryName: String, bytes: ByteArray) {
        beginEntry(zip, entryName)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun beginEntry(zip: ZipOutputStream, entryName: String) {
        val entry = ZipEntry(entryName)
        entry.method = ZipEntry.DEFLATED
        // ZipEntry keeps a DOS date-time plus, for times it cannot represent in DOS, an
        // extended timestamp extra field. Passing the instant of 1980-01-01 00:00 *local* time
        // makes the JDK's local-time DOS conversion always land on 1980-01-01 00:00:00 while the
        // local year (1980) is inside the DOS range, so no extended timestamp is emitted. Only
        // the DOS fields are serialized, hence the bytes do not depend on the timezone. (0L would
        // emit a 1970 extended timestamp on JDKs that keep out-of-range mtimes, and
        // setTimeLocal() emits a timezone-dependent one at the DOS epoch sentinel.)
        entry.time = DOS_EPOCH_LOCAL.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        zip.putNextEntry(entry)
    }
}
