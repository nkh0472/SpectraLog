# SpectraLog File Formats

English | [简体中文](zh-CN/FORMAT.md)

This document gives the file format details as implemented in the `:core` module (`core/src/main/kotlin/dev/spectralog/core/format/`):

- [SPLG v1](#1-splg-v1) — append-only, prefix-recoverable capture container (`SplgFormat.kt`)
- [Statistics CSV](#2-statistics-csv) — per-second level statistics (`StatsCsvWriter.kt`)
- [WAV / RF64](#3-wav--rf64) — import and export (`WavCodec.kt`)
- [Session archive (ZIP)](#4-session-archive-zip) — deterministic local summary bundle (`SessionArchive.kt`)

Unless otherwise noted, all multi-byte integers are **little-endian**. All CRCs are standard IEEE 802.3 CRC-32 (`java.util.zip.CRC32`, reflected polynomial `0xEDB88320`, initial value and final XOR `0xFFFFFFFF`), stored as an `Int`.

## 1. SPLG v1

SPLG is SpectraLog's capture container, designed to be **append-only** and **crash-recoverable**: writes only append during recording and append an end marker on normal close; even if the process is killed or the device loses power, the reader keeps the last complete block that passes validation.

### 1.1 Overall file layout

```
+---------------------------+  offset 0
| File header (32 bytes)     |
+---------------------------+  offset 32
| Optional metadata (`META`) |  only when supplied by the caller
+---------------------------+
| Block 0 (24-byte block header + payload)
+---------------------------+
| Block 1 ...
+---------------------------+
| ...                        |
+---------------------------+
| End marker (12 bytes, written on normal close)
+---------------------------+
```

### 1.2 File header (32 bytes)

| Offset | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | Fixed `"SPLG"` (`53 50 4C 47`) |
| 4 | 2 | u16 | `version` | Format version, currently `1`; the reader rejects other values |
| 6 | 2 | u16 | `codec` | Codec ID: `0 = PCM16_RAW`, `1 = PCM16_DEFLATE` |
| 8 | 4 | u32 | `sampleRate` | Sample rate (Hz), must be > 0 |
| 12 | 2 | u16 | `channels` | Channel count. The writer currently always writes `1`; the reader accepts 1–8 |
| 14 | 2 | u16 | `bitsPerSample` | Bits per sample; the reader only accepts `16` |
| 16 | 2 | u16 | `blockFrames` | Nominal frames per block for the writer (1–65535, default 4096); the last block may contain fewer |
| 18 | 2 | u16 | `reserved` | Reserved; written as `0`, ignored by the reader |
| 20 | 8 | u64 | `startTimeMillis` | Capture start Unix time (milliseconds) |
| 28 | 4 | u32 | `crc32` | CRC-32 over offsets `0..27` (first 28 bytes) |

### 1.3 Optional header metadata (`META`)

The metadata section is optional in the format: a writer can omit it and the bytes without
metadata are exactly the legacy v1 layout (header followed directly by the first `BLK1`).
SpectraLog's capture writers now always supply it; old files without metadata remain fully
readable, verifiable and repairable, and the old-file regression is part of the test suite.

When present, the section appears exactly once, immediately after the 32-byte header and
before the first `BLK1`. It is a 16-byte chunk header followed by a TLV payload:

| Offset | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | Fixed `"META"` (`4D 45 54 41`) |
| 4 | 2 | u16 | `version` | Metadata chunk version, currently `1`; other versions are rejected |
| 6 | 2 | u16 | `reserved` | Must be `0`; a non-zero value is rejected |
| 8 | 4 | u32 | `payloadLen` | TLV payload byte count; must be `1 <= payloadLen <= 65536` (64 KiB) |
| 12 | 4 | u32 | `crc32` | CRC-32 over the TLV payload bytes only (not the chunk header) |
| 16 | `payloadLen` | bytes | `payload` | Sequence of TLV field entries |

Each TLV field entry is:

| Offset (relative to field) | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 2 | u16 | `tag` | Field ID (see the field table below) |
| 2 | 2 | u16 | `fieldVersion` | Version of this field's payload; currently `1` |
| 4 | 4 | u32 | `length` | Payload byte count |
| 8 | `length` | bytes | `payload` | Field payload; encoding depends on `tag` |

Writers emit fields in ascending `tag` order, each tag at most once; absent (`null`) fields
and an empty `bookmarks` list are omitted. Readers accept any field order but reject a
duplicate tag, a truncated entry, or a `length` that exceeds the remaining payload. Unknown
tags and fields whose `fieldVersion` is not `1` are skipped (their declared lengths are still
bounds-checked); `repair` copies the raw metadata section byte-for-byte, so unknown fields
survive repair, while a rewrite through `SplgMetadata` re-emits only known fields. All
integers are little-endian, strings are strict UTF-8, and only the documented fields are
emitted (never timezone, device model, Android version, location or network identifiers).

| Tag | Field | Type / payload | Description |
| --- | --- | --- | --- |
| 1 | `schema_version` | u32 (4 bytes) | Metadata schema version; required, currently `1`; other values are rejected |
| 2 | `audio_source` | UTF-8 string, at most 256 encoded bytes | Free-form audio source description |
| 3 | `sample_rate` | u32 (4 bytes) | Sample rate in Hz, `> 0` |
| 4 | `channels` | u16 (2 bytes) | Channel count, `1..8` |
| 5 | `bits_per_sample` | u16 (2 bytes) | Bits per sample, `1..65535` |
| 6 | `codec` | u16 (2 bytes) | SPLG codec ID (`0` or `1`), must be a known codec |
| 7 | `block_frames` | u16 (2 bytes) | Nominal frames per block, `1..65535` |
| 8 | `start_time_ms` | u64 (8 bytes) | Capture start Unix time (milliseconds), matching the header field |
| 9 | `analysis` | nested TLV (see below) | Analysis settings |
| 10 | `calibration_offset_db` | f64 (8 bytes, IEEE 754) | Calibration offset in dB; must be finite |
| 11 | `app_version` | UTF-8 string, at most 64 encoded bytes | SpectraLog version that wrote the file |
| 12 | `bookmarks` | see below | Bookmarks; the whole field is omitted when the list is empty |
| 13 | `source` | nested TLV (see below) | Optional source-file context for converted recordings; omitted when absent |
| 14 | `micCorrectionSha256` | UTF-8 string, exactly 64 lowercase hex characters | SHA-256 of the microphone-correction CSV used for display/analysis; omitted when absent |

The `analysis` payload is itself a sequence of TLV entries using the same 8-byte field header:

| Tag | Field | Type / payload | Description |
| --- | --- | --- | --- |
| 1 | `mode` | UTF-8 string, at most 128 encoded bytes | Analysis mode name |
| 2 | `fft_size` | u32 (4 bytes) | FFT size, `>= 0` |
| 3 | `window` | UTF-8 string, at most 128 encoded bytes | Window function name |
| 4 | `hop` | u32 (4 bytes) | Hop size, `>= 0` |
| 5 | `dc_removal` | u8 (1 byte) | `0` = off, `1` = on |
| 6 | `filter_preset` | UTF-8 string, at most 128 encoded bytes | Filter preset name |
| 7 | `averaging` | UTF-8 string, at most 128 encoded bytes | Spectrum averaging setting |
| other | — | — | Skipped by v1 readers |

`mode` is the recorded analysis mode: `FFT`, `THIRD_OCTAVE`, `CQT`, `FFT_RECORD_ONLY_SPARSE` or
`RECORD_ONLY`. Capture writers record `fft_size`, `window` and `dc_removal` only for FFT modes,
`filter_preset` and `averaging` only when applicable, `hop` as the actual effective hop, and
omit absent or inapplicable fields. `FFT_RECORD_ONLY_SPARSE` identifies the FFT used for
record-only CSV; plain `RECORD_ONLY` stores only the mode and hop. Legacy files without metadata
remain readable.

The `bookmarks` payload:

| Offset (relative to bookmarks payload) | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 2 | u16 | `count` | Number of bookmarks, `0..256` |
| 2+ | varies | entries | `bookmarks` | `count` entries: `timestampMs` u64 (8 bytes, non-negative), `labelLen` u16 (2 bytes, `0..128`), `label` UTF-8 bytes |

Bookmarks are opt-in: they are exported/imported only when the caller supplies a
`SplgMetadata` with a non-empty `bookmarks` list, and by default no bookmarks field is
written. The maximum count is **256** and the maximum label is **128 encoded UTF-8 bytes**
(empty labels are allowed). More than 256 bookmarks, an over-long label, or a negative
timestamp is rejected with an `IllegalArgumentException` when encoding (before any output
file is created) — there is no silent truncation. Readers reject a declared count above 256,
an over-long label, or trailing bytes inside the bookmarks payload.

The `source` payload records where a converted recording came from (for WAV/RF64
imports, the original file's channels, bit depth, sample rate, container and
downmix method). The SPLG stream itself is still mono 16-bit with the header's
sample rate. All fields are optional:

| Tag | Field | Type / payload | Description |
| --- | --- | --- | --- |
| 1 | `channels` | u16 (2 bytes) | Original channel count, `1..65535` |
| 2 | `bits_per_sample` | u16 (2 bytes) | Original bits per sample, `1..65535` |
| 3 | `sample_rate` | u32 (4 bytes) | Original sample rate in Hz, `> 0` |
| 4 | `rf64` | u8 (1 byte) | Original container was RF64: `0` = no, `1` = yes |
| 5 | `downmix` | UTF-8 string, at most 64 encoded bytes | Downmix method used, e.g. `none` or `arithmetic_mean` |
| other | — | — | Skipped by v1 readers |

Validation and compatibility rules:

- `SplgReader` validates the metadata section immediately after the header and exposes it as
  `metadata` (`null` when absent). A bad magic/version, non-zero reserved field, length outside
  `1..65536`, truncated chunk header/payload, CRC mismatch, malformed TLV (duplicate tag,
  out-of-bounds length, invalid UTF-8, missing/unsupported `schema_version`, out-of-range value)
  throws `IllegalArgumentException` from the reader constructor.
- `SplgFormat.verify` validates the same rules and reports `valid = false` with `error` set
  instead of throwing; a truncated metadata section is reported via `truncationOffset`.
  `VerifyResult.metadata` carries the decoded metadata when valid. A `META` chunk anywhere
  except once directly after the header (a duplicate chunk or one after a data block) is
  reported as out of place, and `readNext()` stops with
  `Metadata chunk out of place (ignored tail)`.
- `SplgReader.scanFrames` and `countFrames` skip a valid metadata section transparently (they
  use the reader or the unchanged `END1` fast path); `strictCountFrames` accepts valid
  metadata. Unknown block magic still errors as `Bad block magic` / `Corrupt block magic
  (ignored tail)`, and unknown codec IDs still fail with `Unknown SPLG codec`.
- `SplgFormat.repair` validates the header and metadata, copies both byte-for-byte, then copies
  the valid block prefix and rewrites `END1`; an invalid metadata section makes repair fail
  before any output is created. `copiedBytes` includes the metadata section.

### 1.4 Blocks

Each block consists of a 24-byte block header followed immediately by the payload.

| Offset (relative to block header) | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | Fixed `"BLK1"` (`42 4C 4B 31`) |
| 4 | 4 | u32 | `payloadLen` | Payload byte count; the reader requires `1 <= payloadLen <= 16777216` (16 MiB) |
| 8 | 2 | u16 | `frames` | PCM frames in this block (u16, so at most 65535 frames per block) |
| 10 | 2 | u16 | `flags` | Bit flags, see below |
| 12 | 8 | u64 | `timestampMillis` | Timestamp of the block's first frame (Unix milliseconds) |
| 20 | 4 | u32 | `crc32` | CRC-32 over the **payload bytes** only (not the block header) |
| 24 | `payloadLen` | bytes | `payload` | Encoded sample data |

`flags` definitions:

| Bit | Name | Meaning |
| --- | --- | --- |
| bit 0 (`0x0001`) | `FLAG_PAYLOAD_RAW` | Set: payload is raw PCM bytes; clear: payload is a zlib (RFC 1950) compressed stream |
| bit 1 (`0x0002`) | `FLAG_DISCONTINUITY` | Set: this block starts at a frame discontinuous with the previous block (dropped frames, pause/resume, capture restart) |
| bit 2 (`0x0004`) | `FLAG_TIMESTAMP_ESTIMATED` | Set: timestamp is derived from the frame count rather than the system clock, or the system clock jumped |
| other bits | reserved | Writer writes 0; reader preserves and ignores unknown bits |

#### 1.4.1 Sample data

- Whether compressed or not, the decoded data size must be exactly `frames * 2` bytes, i.e. `frames` signed 16-bit little-endian integers (PCM16); the channel layout is given by the header's `channels` (the writer currently writes mono only).
- `PCM16_RAW` (codec = 0): all blocks are written with `flags = 1`, and the payload is raw PCM16 bytes.
- `PCM16_DEFLATE` (codec = 1): the writer compresses raw PCM blocks with `java.util.zip.Deflater(Deflater.BEST_SPEED)` as zlib-wrapped data (RFC 1950, default `nowrap = false`); **only when the compressed byte count is strictly smaller than the raw byte count** is a compressed payload written with `flags = 0`, otherwise it falls back to the raw payload with `flags = 1`. A single file can therefore mix raw and compressed blocks.
- The reader looks only at each block's own `flags`: if `flags & 1 != 0`, the payload is used directly; otherwise the header `codec` must be `PCM16_DEFLATE` and the payload is inflated with `Inflater` (zlib format); an inflated size above 16 MiB is treated as failure.
- Older writers or future versions may use unknown codec IDs; the reader reports `Unknown SPLG codec` for an unknown codec.

#### 1.4.2 Block timestamp

The block header's `timestampMillis` is computed by the writer with the following formula (integer arithmetic):

```
timestampMillis = startTimeMillis + blockStartFrame * 1000 / sampleRate
```

where `blockStartFrame` is the frame index of the block's first frame in the whole capture (starting from 0, equal to the number of frames accumulated before this block). The reader does not validate this field and returns it as-is.

#### 1.4.3 Write and sync policy (`SplgWriter`)

- The 32-byte file header is written immediately on construction (`FileOutputStream(file, false)`, overwrite mode).
- `writePcm16(samples, offset, length)` appends samples to an internal buffer of length `blockFrames`; when full, it writes one complete block. Writing a block increments `blocksWritten` and starts the periodic sync thread once.
- `writeNormalized(FloatArray, ...)` first converts to PCM16 (sample times 32767, rounded with `roundToInt`, clamped to `[-32768, 32767]`, then converted to Short) and passes through `writePcm16`.
- `flush(sync = true)` writes out the current partial block; when `sync` is true it also does `FileOutputStream.fd.sync()` (`fsync`) synchronously on the calling thread.
- Periodic sync: after the first block is written, a daemon thread (`splg-sync-<file name>`) wakes every `syncIntervalMs` (default 1000 ms; must be positive) and calls `fsync` only when `blocksWritten > blocksSynced`. If the sync throws, `blocksSynced` is left unchanged and the next tick retries. Block writes triggered when the `blockFrames` buffer fills therefore never fsync on the writer's (capture) thread.
- `close()`: first writes any remaining partial block, stops and joins the sync thread, then appends the 12-byte end marker under the sync mutex, calls `flush()`, performs a final `fsync()` and closes the file. Safe to call repeatedly.

### 1.5 End marker (12 bytes)

| Offset (relative to marker) | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | Fixed `"END1"` (`45 4E 44 31`) |
| 4 | 8 | u64 | `totalFrames` | Total PCM frames in the whole file (across all blocks) |

The end marker only states that writing was closed normally. The reader stops iterating when it sees it and does **not** verify that the value matches the sum of frames actually read; when exact frame counts are needed, iterate the blocks (`SplgReader.readNext` accumulation) rather than trusting only the trailer.

### 1.6 Reading and crash recovery (`SplgReader`)

1. Read and validate the 32-byte header: magic must be `SPLG`, the CRC at offset 28 must match the CRC-32 of offsets `0..27`, `version` must be 1, `codec` must be known, `sampleRate > 0`, `channels ∈ 1..8`, `bitsPerSample == 16`, `blockFrames > 0`; otherwise an `IllegalArgumentException` is thrown (a corrupt header is unrecoverable). Immediately after the header, if the next 4 bytes are `META`, read and validate the optional metadata section (see above) and expose it as `metadata`; invalid metadata also throws `IllegalArgumentException`. Otherwise the 4 bytes are left for `readNext()`.
2. `readNext()` loops over blocks and stops returning `null` on any of the following, recording the reason in `error`:

   | Situation | `error` content |
   | --- | --- |
   | Exactly at a block boundary at end of file (no bytes at all) | no error set; normal end |
   | fewer than 4 bytes for magic | `Truncated block header (ignored tail)` |
   | magic is `META` (a duplicate or a metadata chunk after the header position) | `Metadata chunk out of place (ignored tail)` |
   | magic is neither `BLK1`, `END1` nor `META` | `Corrupt block magic (ignored tail)` |
   | fewer than 8 bytes after `END1` | `Truncated end marker` |
   | fewer than 20 remaining header bytes | `Truncated block header (ignored tail)` |
   | `payloadLen == 0`, `payloadLen > 16 MiB`, or RAW flag not set and header codec is not `PCM16_DEFLATE` | `Invalid block header (ignored tail)` |
   | fewer than `payloadLen` payload bytes | `Truncated block payload (ignored tail)` |
   | payload CRC mismatch | `Block CRC mismatch (ignored tail)` |
   | compressed block fails to inflate (incl. zlib data error, inflated result above 16 MiB) | `Block decompression failed (ignored tail)` |
   | inflated/raw data length not equal to `frames * 2` | `Block frame count mismatch (ignored tail)` |

3. Therefore half-written payloads, half block headers, half end markers, or a last block with a bad CRC left by a crash (e.g. power loss before some sectors reached disk) are simply ignored, and all earlier complete blocks with valid CRCs remain readable.

#### 1.6.1 Frame count fast path (`SplgFormat`/`SplgReader.countFrames`)

- If the file length is ≥ 44 bytes and the last 12 bytes start with `END1` with `totalFrames` (interpreted as signed 64-bit) ≥ 0, that value is returned directly without scanning blocks.
- Otherwise it falls back to `scanFrames`: sequentially decode all valid blocks and accumulate `frames` (likewise stopping at the first invalid block).
- Note: the fast path trusts the trailer; for a truncated file that happens to end with `END1` in the middle, `scanFrames` is the result that strictly validates by block.

#### 1.6.2 Strict verification, repair and frame count

- `SplgReader.verify(file, timestampToleranceMs = 2L)` is read-only and scans the whole file. It validates the header, the optional metadata chunk (magic, version, bounded length, CRC, TLV field bounds and placement directly after the header), block CRCs, `frames * 2`, the 16 MiB inflate cap, timestamp monotonicity and deviation from `startTimeMillis + cumulativeFrames * 1000 / sampleRate`, and that a single `END1` at the physical end matches the scanned frame count. It returns a `VerifyResult` with `valid`, `header`, `blockCount`, `frameCount`, `durationMs`, `encodedPayloadBytes`, `rawPcmBytes`, `compressionRatio`, `firstInvalidBlockOffset`, `truncationOffset`, `endMarkerPresent`, `endMarkerTotalFrames`, `error` and `metadata`; corrupt or unreadable content is reported as `valid = false` rather than thrown. Flags do not relax timestamp checks.
- `SplgReader.repair(file, output)` validates the header and optional metadata section, streams the metadata (byte-for-byte) and the valid block prefix into a temporary file in the output directory, appends a fresh `END1`, and replaces `output`. The source is never modified; the canonical paths must differ. `RepairResult` reports `output`, `sourceWasValid`, `blockCount`, `frameCount`, `copiedBytes` (including the metadata section), `droppedTailBytes` and `outputBytes`.
- `SplgReader.strictCountFrames(file)` delegates to `verify` and throws when the file is truncated, has a bad CRC or metadata, or has a forged `END1`; valid metadata is accepted. `countFrames` remains the fast display path; WAV export, repair and statistics can use the strict scan when exact counts are required.

### 1.7 Compatibility rules

- The `magic` in the header and block headers determines the version; v1 offsets must not change. New optional header information goes in the `META` section (versioned TLV fields); new fields inside the fixed header/block structures must go after existing fields and be distinguished by `version` or reserved bits.
- The v1 reader preserves unknown bits of `flags` and ignores them (bit 0 still selects raw vs compressed); writers should write 0 for unused bits, including bits 1 and 2 when their conditions do not apply. The `reserved` field is ignored.
- Per-block limits: `blockFrames` and block `frames` are both u16 (≤ 65535), and `payloadLen` is capped at 16 MiB. Thus the maximum 16-bit mono block is 65535 frames (about 128 KiB raw data including the block header); larger `blockFrames` or channel counts are rejected on read.

### 1.8 Extension points and compatibility

| Extension point | Reader behaviour | Writer / versioning rule |
| --- | --- | --- |
| Optional header metadata (`META` chunk + versioned TLV fields) | v1 readers parse the chunk, validate magic/version/length/CRC/field bounds and placement, and skip fields with an unknown tag or unknown field version | New fields use the TLV `tag` + `fieldVersion` + `length` framing; `schema_version` or the chunk `version` must be bumped when existing meanings change; metadata is written only when supplied, so legacy files stay byte-identical |
| Unknown `flags` bits in a block header | Ignored; bit 0 still selects raw vs compressed and known semantic bits keep their meaning | Writers write 0 for unused bits; new meanings may be assigned to previously undefined bits without a version bump |
| Unknown `codec` value | Fails with an error (`Unknown SPLG codec`); the file is not decoded with a guessed codec | Supporting a new codec requires a format version bump and a reader update |
| Unknown data-block `magic` | Stops with an error (`Bad block magic` / `Corrupt block magic (ignored tail)`); the file is not misparsed | Writers never emit unknown block magics or insert new block types into existing files |
| Changing existing field offsets or meanings | Forbidden: the 32-byte header, 24-byte block header, 12-byte end marker and their field offsets/types are fixed for v1 | Any incompatible change requires a new format version; old files must remain readable |

Old-file regression: files written before metadata existed have no `META` chunk, start their
first `BLK1` at offset 32 and validate exactly as before; `SplgWriter` with no `metadata`
argument still produces that byte-identical legacy layout.

## 2. Statistics CSV

`StatsCsvWriter` writes a separate UTF-8 text file (separate from SPLG, not embedded in the SPLG container):

- The header line is fixed:

  ```
  timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db
  ```

- Each data row is formatted with `Locale.US`:

  ```
  %d,%.2f,%.2f,%.2f,%.2f,%.2f
  ```

  i.e. `timestampMs` (integer milliseconds), `rmsDb`, `peakDb`, `noiseFloorDb`, `peakFrequencyHz`, `peakDbAtFrequency` (all with two decimals, no thousands separators).
- Each row is flushed immediately after writing; as designed, one row is written per second, so crash data loss is manageable.
- The line terminator is determined by `BufferedWriter.newLine()` (`\n` on Android/Linux).

On the Android writer, per-second row evaluation (peak search, noise-floor scan and the `StatsCsvWriter` write + flush) runs on a dedicated daemon thread `segment-csv-writer`. The capture thread only snapshots the levels and enqueues the row; a full 64-row queue drops new rows (counted in `droppedCsvRows`) instead of delaying capture, and write or close failures are counted in `failedCsvRows` while later rows continue. Segment rotation and `close()` wait for queued rows and the CSV close, so missing rows can mean the worker fell behind; timestamps still come from the capture-time sample.

### 2.1 Interpreting a row from the Android writer

| Fields | Sampling and limits |
| --- | --- |
| `timestamp_ms` | Wall clock at emission minus segment start, in ms. Scheduling uses monotonic elapsed time. The first eligible frame may yield a row before 1000 ms. A clock change can produce irregular or decreasing offsets. |
| `rms_dbfs`, `peak_dbfs` | Filtered time samples accumulated since the preceding level snapshot or reset. The last partial interval need not produce a row. |
| `noise_floor_dbfs`, `peak_hz`, `peak_db` | One eligible analysis frame, with configured spectrum averaging and correction. Nominal search range 40 Hz to Nyquist. No detected peak gives `0.00,-160.00` for the last pair. This sentinel does not indicate a DC measurement. |

[AnalysisSession](../app/src/main/kotlin/dev/spectralog/app/AnalysisSession.kt) uses the selected analyzer in normal recording. In record-only it runs an FFT only when a row is due and enough samples exist. An eight-frame sliding average therefore covers eight updates roughly a second apart instead of eight closely spaced hops. Triggered capture writes no such CSV. Extended export reanalyses the file separately.

For example, rows at 86 and 1094 ms are plausible. A 100 ms burst between those frames can raise the second sample peak without affecting its spectral peak. Do not synthesize missing rows or use row count as duration. At rotation the current implementation writes the crossing hop to the closing SPLG but adds its levels after resetting the accumulator. Avoid sample-exact joins at boundaries pending [C2](https://github.com/nkh0472/SpectraLog/blob/main/docs/TODO.md). Use verified PCM frames divided by sample rate for duration.

### 2.2 Interoperability checks

- Each compressed block uses its own [zlib wrapper, RFC 1950](https://www.rfc-editor.org/rfc/rfc1950) around [DEFLATE, RFC 1951](https://www.rfc-editor.org/rfc/rfc1951). Check the stored payload CRC separately from the stream Adler-32. Bound output by declared PCM size and reject extra compressed input in strict validation.
- For [WAVE](https://www.loc.gov/preservation/digital/formats/fdd/fdd000001.shtml), traverse chunks with padding instead of assuming a 44-byte header. Verify sample count and rate across export. At 48 kHz, 60 s of mono PCM16 yields 2,880,000 frames and 5,760,000 audio bytes before container overhead.
- Keep a damaged original unchanged. Report verified prefix length, first failing offset if known and footer status. A playable prefix does not establish completeness. Core verification and repair APIs do not imply a repair button in Files.

### 2.3 Extended statistics CSV

`ExtendedStatsCsv.write(file, out, options)` and `analyze(file, options)` produce a single-row, versioned summary for an existing SPLG recording. The app writes this file only when the user explicitly exports it from Files and the extended-statistics setting is enabled; live capture still writes the unchanged six-column per-second CSV above.

- The header line is fixed (UTF-8, `Locale.US`, `\n`):

  ```
  schema_version,leq_dbfs,l10_dbfs,l50_dbfs,l90_dbfs,crest_db,psd_noise_floor_dbfs_hz,noise_floor_p10_dbfs,noise_floor_p20_dbfs,noise_floor_median_dbfs,noise_floor_p90_dbfs,noise_floor_mad_db,peak_confidence,harmonicity_score
  ```

- Exactly one header row and one data row are written. `schema_version` is `1`; numeric fields use two decimals, or are empty when the measurement is not applicable.
- The input is verified with `SplgFormat.verify` before analysis; corrupt or unsupported files throw instead of producing a partial summary.
- `Options(fftSize = 4096, window = VON_HANN, subtractDc = true, minHz = 40f, maxHz = null, hopFrames = fftSize / 2, micCorrection = null)` controls the FFT analysis; the sample rate comes from the file header. The app passes its current FFT size, window and DC-removal preference. When a microphone-correction curve is supplied and enabled, it is applied to each analysis frame only for the FFT-derived PSD, robust-noise and peak columns; overall/percentile levels, crest and harmonicity are unchanged.
- `leq_dbfs` is the RMS level over all samples; `l10_dbfs` / `l50_dbfs` / `l90_dbfs` are percentiles over non-overlapping 1000 ms RMS windows, including a final partial window; `crest_db` is peak minus RMS. Lp uses the ascending sorted index `floor((n - 1) * (1 - p / 100))`.
- `psd_noise_floor_dbfs_hz` is the median of applicable per-frame PSD estimates. The robust noise-floor columns are medians across analysed FFT frames of the per-frame 10th/20th/50th/90th percentile and MAD statistics.
- `peak_confidence` is the confidence of the strongest detected peak (highest dB) across analysed frames. `harmonicity_score` is the median `PitchDetector` confidence over a bounded sample of analysed frames (the first frame and every 10th frame after it) whose pitch status is `OK`; either field is empty when no frame qualifies.
- FFT-based fields are empty when no complete FFT frame can be analysed. This file is a one-row summary, not a second per-second log.

## 3. WAV / RF64

`WavCodec` handles RIFF WAVE and RF64 (`RF64` + `ds64` chunk) containers; all fields are little-endian per the RIFF convention.

### 3.1 Parsing (`info` / `parse`)

- The file must start with `"RIFF"` or `"RF64"` with `"WAVE"` at offset 8; `RF64` sets `rf64 = true`.
- Walk chunks in order (`id[4] + size u32`, with one pad byte after odd-length chunks):
  - `fmt `: at least 16 bytes, read `formatTag`, `channels`, `sampleRate`, `byteRate` (ignored), `blockAlign` (ignored), `bitsPerSample`; `WAVE_FORMAT_EXTENSIBLE` (`formatTag == 0xFFFE`) requires a fmt chunk of at least 40 bytes and validates the full 16-byte SubFormat GUID at offset 24. Only the PCM and IEEE-float GUIDs are accepted; other GUIDs throw rather than being treated as a tag-only format.
  - `ds64`: when at least 24 bytes, read `riffSize` (ignored) and `dataSize` (used as the RF64 data size); if `tableLength` is present, skip only the entries following it (not bytes that were already read as part of the chunk).
  - `data`: record data start offset and size. For `RF64` with chunk size `0xFFFFFFFF`, use the `ds64` `dataSize`; otherwise, if size is `0xFFFFFFFF`, use the remaining file length. In non-strict parsing the final size is clamped to the actual remaining file bytes and `WavInfo.truncated` is set when clamping occurs; `parse(..., strict = true)` / `info(..., strict = true)` throws `WAV data chunk declares X bytes but only Y bytes are available` instead. Chunk walking stops at `data` (later chunks are ignored).
  - other chunks: skipped (including odd padding).
- Accepted range:
  - `formatTag` is `1` (PCM) or `3` (IEEE float);
  - `channels` ∈ 1–8; `sampleRate > 0`; `bitsPerSample` ∈ 8..32 and a multiple of 8;
  - IEEE float is supported only at 32-bit (`bitsPerSample == 32`).
- Other encodings (A-law, μ-law, ADPCM, etc.), missing `fmt `/`data`, or non-32-bit float throw `IllegalArgumentException` / fail `require`.
- `WavInfo` provides `blockAlign = channels * ceil(bits/8)`, `frames = dataSize / blockAlign`, `dataOffset`, `dataSize`, `rf64` and `truncated`.

### 3.2 Import (`WavCodec.import(wavFile, outSplg, codec = PCM16_RAW, onProgress, metadata = null)`)

- Creates a new SPLG v1 file reusing the WAV's `sampleRate`, with the writer's default `blockFrames = 4096`, mono, 16-bit.
- Passing `metadata` writes the optional SPLG metadata section (see above); the app records `audio_source = "wav"` and the original container details in `source` (channel count, bit depth, sample rate, RF64 status and downmix method).
- Reads 8192 frames at a time:
  - **Fast path**: when the input is PCM16 and mono, read little-endian `ShortArray` and write directly;
  - otherwise: decode each sample to normalized double, downmix multi-channel by **arithmetic mean** to mono, then convert with `writeNormalized` to PCM16 (times 32767, rounded and clamped to `[-32768, 32767]`).
- PCM sample decoding rules:

  | Bit depth | Decode |
  | --- | --- |
  | 8-bit unsigned | `(byte - 128) / 128.0` |
  | 16-bit signed | `s16 / 32768.0` |
  | 24-bit signed | sign-extended to 32 bits, then `/ 8388608.0` |
  | 32-bit signed | `s32 / 2147483648.0` |
  | 32-bit IEEE float | little-endian bit pattern to `Float`, then as double |

- No resampling and no volume normalization; `onProgress(processedFrames)` is called per chunk.

### 3.3 Export (`WavCodec.export(splgFile, out, onProgress, listInfo)`)

- Supports **mono** SPLG only (header `channels == 1`); otherwise `require` fails.
- Total frames come from `SplgReader.countFrames` (using the `END1` fast path or falling back to scanning); `dataBytes = frames * 2`.
- When either `dataBytes` or `36 + listChunk.size + dataBytes` exceeds `0xFFFFFFFF`, RF64 is written; otherwise a regular RIFF WAV. Samples are always **little-endian PCM16**, streamed out in SPLG block order.
- Normal RIFF header (44 bytes): `"RIFF"`, `riffSize = 36 + dataBytes` (u32), `"WAVE"`, `"fmt "` (size 16, PCM=1, channels 1, sample rate, `byteRate = sampleRate * 2`, `blockAlign = 2`, bits = 16), `"data"`, `dataBytes` (u32).
- RF64 header (80 bytes): `"RF64"`, `0xFFFFFFFF`, `"WAVE"`, `"ds64"` (size 28, `riffSize = 72 + dataBytes`, `dataSize = dataBytes`, `sampleCount = frames`, `tableLength = 0`), the same 16-byte `fmt ` chunk as above, `"data"`, `0xFFFFFFFF`.
- Passing `WavCodec.ListInfo(software, comment, date)` inserts a `LIST/INFO` chunk between `fmt ` and `data` with non-null `ISFT`, `ICMT` and `ICRD` values (UTF-8, zero-padded to an even length). The RIFF/RF64 size fields include the list chunk. `listInfo = null` keeps the legacy header bytes and PCM data unchanged.
- The returned stream is not closed automatically (caller closes it); `onProgress(writtenFrames, totalFrames)` is called after each SPLG block is written.

## 4. Session archive (ZIP)

`SessionArchive.write(request, out)` validates the SPLG file with `SplgFormat.verify` before writing any bytes, then emits a deterministic local ZIP stream (it does not close `out`, and returns where each entry was placed). Entries appear in a fixed order: `<stem>.splg`; optional `<stem>.csv`; optional `<stem>-extended.csv`; `<stem>-report.md`; then optional `screenshots/<safe-name>` entries (at most 64 files, 64 MiB each, 256 MiB total). CSV files are streamed verbatim. The Markdown report contains the SPLG verification summary, metadata, the included file list and a note that the archive is local with no network access. Entry names are reduced to safe basenames and titles are Markdown-escaped. ZIP timestamps are fixed to 1980-01-01 (from a passed local-midnight instant), and deflated output contains no wall-clock data. Invalid requests fail before any output is produced. The app exposes this from the Files SPLG export dialog, bundling any same-stem `.csv` and `-extended.csv` sidecars and optionally up to 64 local images selected with the system picker; selected images are copied to a temporary cache directory for packaging.

## 5. Other

- Spectrum frames, display mapping, peaks and level statistics are in-memory data structures and are not persisted; see [ARCHITECTURE.md](ARCHITECTURE.md).
- A D1 study evaluated Opus / FLAC as SPLG codecs (desktop benchmarks only; see [TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/TODO.md)); neither is **implemented**. SPLG v1 still supports only `PCM16_RAW` and `PCM16_DEFLATE`, and no codec IDs or version slots are reserved. Opus is unsuitable for exact-PCM analysis archives; lossless FLAC is deferred pending real-session savings, device measurements, APK-budget and migration gates. Any lossy option must be a separate, explicitly labeled export/share feature rather than an SPLG codec.
