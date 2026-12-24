# SpectraLog File Formats

English | [简体中文](zh-CN/FORMAT.md)

This document gives the file format details as implemented in the `:core` module (`core/src/main/kotlin/dev/spectralog/core/format/`):

- [SPLG v1](#splg-v1) — append-only, crash-safe capture container (`SplgFormat.kt`)
- [Statistics CSV](#statistics-csv) — per-second level statistics (`StatsCsvWriter.kt`)
- [WAV / RF64](#wav--rf64) — import and export (`WavCodec.kt`)

Unless otherwise noted, all multi-byte integers are **little-endian**. All CRCs are standard IEEE 802.3 CRC-32 (`java.util.zip.CRC32`, reflected polynomial `0xEDB88320`, initial value and final XOR `0xFFFFFFFF`), stored as an `Int`.

## SPLG v1

SPLG is SpectraLog's capture container, designed to be **append-only** and **crash-recoverable**: writes only append during recording and append an end marker on normal close; even if the process is killed or the device loses power, the reader keeps the last complete block that passes validation.

### Overall file layout

```
+---------------------------+  offset 0
| File header (32 bytes)     |
+---------------------------+  offset 32
| Block 0 (24-byte block header + payload)
+---------------------------+
| Block 1 ...
+---------------------------+
| ...                        |
+---------------------------+
| End marker (12 bytes, written on normal close)
+---------------------------+
```

### File header (32 bytes)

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

### Blocks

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
| other bits | reserved | Writer writes 0; reader ignores |

#### Sample data

- Whether compressed or not, the decoded data size must be exactly `frames * 2` bytes, i.e. `frames` signed 16-bit little-endian integers (PCM16); the channel layout is given by the header's `channels` (the writer currently writes mono only).
- `PCM16_RAW` (codec = 0): all blocks are written with `flags = 1`, and the payload is raw PCM16 bytes.
- `PCM16_DEFLATE` (codec = 1): the writer compresses raw PCM blocks with `java.util.zip.Deflater(Deflater.BEST_SPEED)` as zlib-wrapped data (RFC 1950, default `nowrap = false`); **only when the compressed byte count is strictly smaller than the raw byte count** is a compressed payload written with `flags = 0`, otherwise it falls back to the raw payload with `flags = 1`. A single file can therefore mix raw and compressed blocks.
- The reader looks only at each block's own `flags`: if `flags & 1 != 0`, the payload is used directly; otherwise the header `codec` must be `PCM16_DEFLATE` and the payload is inflated with `Inflater` (zlib format); an inflated size above 16 MiB is treated as failure.
- Older writers or future versions may use unknown codec IDs; the reader reports `Unknown SPLG codec` for an unknown codec.

#### Block timestamp

The block header's `timestampMillis` is computed by the writer with the following formula (integer arithmetic):

```
timestampMillis = startTimeMillis + blockStartFrame * 1000 / sampleRate
```

where `blockStartFrame` is the frame index of the block's first frame in the whole capture (starting from 0, equal to the number of frames accumulated before this block). The reader does not validate this field and returns it as-is.

#### Write and sync policy (`SplgWriter`)

- The 32-byte file header is written immediately on construction (`FileOutputStream(file, false)`, overwrite mode).
- `writePcm16(samples, offset, length)` appends samples to an internal buffer of length `blockFrames`; when full, it writes one complete block (`sync = false`).
- `writeNormalized(FloatArray, ...)` first converts to PCM16 (sample times 32767, rounded with `roundToInt`, clamped to `[-32768, 32767]`, then converted to Short) and passes through `writePcm16`.
- `flush(sync = true)` writes out the current partial block.
- After each block write, if the caller requested `sync`, or more than `syncIntervalMs` (default 1000 ms) has elapsed since the last `fsync`, `FileOutputStream.fd.sync()` (`fsync`) is called. Block writes triggered automatically when the `blockFrames` buffer fills are not forced to sync; they sync only when the time interval is met.
- `close()`: first writes any remaining partial block with `sync = true`, appends the 12-byte end marker, then `flush()`, `fsync()` and closes the file. Safe to call repeatedly.

### End marker (12 bytes)

| Offset (relative to marker) | Size | Type | Field | Description |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | Fixed `"END1"` (`45 4E 44 31`) |
| 4 | 8 | u64 | `totalFrames` | Total PCM frames in the whole file (across all blocks) |

The end marker only states that writing was closed normally. The reader stops iterating when it sees it and does **not** verify that the value matches the sum of frames actually read; when exact frame counts are needed, iterate the blocks (`SplgReader.readNext` accumulation) rather than trusting only the trailer.

### Reading and crash recovery (`SplgReader`)

1. Read and validate the 32-byte header: magic must be `SPLG`, the CRC at offset 28 must match the CRC-32 of offsets `0..27`, `version` must be 1, `codec` must be known, `sampleRate > 0`, `channels ∈ 1..8`, `bitsPerSample == 16`, `blockFrames > 0`; otherwise an `IllegalArgumentException` is thrown (a corrupt header is unrecoverable).
2. `readNext()` loops over blocks and stops returning `null` on any of the following, recording the reason in `error`:

   | Situation | `error` content |
   | --- | --- |
   | Exactly at a block boundary at end of file (no bytes at all) | no error set; normal end |
   | fewer than 4 bytes for magic | `Truncated block header (ignored tail)` |
   | magic is neither `BLK1` nor `END1` | `Corrupt block magic (ignored tail)` |
   | fewer than 8 bytes after `END1` | `Truncated end marker` |
   | fewer than 20 remaining header bytes | `Truncated block header (ignored tail)` |
   | `payloadLen == 0`, `payloadLen > 16 MiB`, or RAW flag not set and header codec is not `PCM16_DEFLATE` | `Invalid block header (ignored tail)` |
   | fewer than `payloadLen` payload bytes | `Truncated block payload (ignored tail)` |
   | payload CRC mismatch | `Block CRC mismatch (ignored tail)` |
   | compressed block fails to inflate (incl. zlib data error, inflated result above 16 MiB) | `Block decompression failed (ignored tail)` |
   | inflated/raw data length not equal to `frames * 2` | `Block frame count mismatch (ignored tail)` |

3. Therefore half-written payloads, half block headers, half end markers, or a last block with a bad CRC left by a crash (e.g. power loss before some sectors reached disk) are simply ignored, and all earlier complete blocks with valid CRCs remain readable.

#### Frame count fast path (`SplgFormat`/`SplgReader.countFrames`)

- If the file length is ≥ 44 bytes and the last 12 bytes start with `END1` with `totalFrames` (interpreted as signed 64-bit) ≥ 0, that value is returned directly without scanning blocks.
- Otherwise it falls back to `scanFrames`: sequentially decode all valid blocks and accumulate `frames` (likewise stopping at the first invalid block).
- Note: the fast path trusts the trailer; for a truncated file that happens to end with `END1` in the middle, `scanFrames` is the result that strictly validates by block.

### Compatibility rules

- The `magic` in the header and block headers determines the version; new fields must go after existing fields and be distinguished by `version` or reserved bits; v1 offsets must not change.
- The v1 reader ignores other bits of `flags` and the `reserved` field; writers should write 0.
- Per-block limits: `blockFrames` and block `frames` are both u16 (≤ 65535), and `payloadLen` is capped at 16 MiB. Thus the maximum 16-bit mono block is 65535 frames (about 128 KiB raw data including the block header); larger `blockFrames` or channel counts are rejected on read.

## Statistics CSV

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
- Each line is `flush()`ed immediately; by design one line is written per second, so a crash loses at most the current second.
- The line terminator is determined by `BufferedWriter.newLine()` (`\n` on Android/Linux).

## WAV / RF64

`WavCodec` handles RIFF WAVE and RF64 (`RF64` + `ds64` chunk) containers; all fields are little-endian per the RIFF convention.

### Parsing (`info` / `parse`)

- The file must start with `"RIFF"` or `"RF64"` with `"WAVE"` at offset 8; `RF64` sets `rf64 = true`.
- Walk chunks in order (`id[4] + size u32`, with one pad byte after odd-length chunks):
  - `fmt `: at least 16 bytes, read `formatTag`, `channels`, `sampleRate`, `byteRate` (ignored), `blockAlign` (ignored), `bitsPerSample`; if `formatTag == 0xFFFE` (`WAVE_FORMAT_EXTENSIBLE`) and the chunk is ≥ 26 bytes, the subformat tag at offset 24 is used instead.
  - `ds64`: when at least 24 bytes, read `riffSize` (ignored) and `dataSize` (used as the RF64 data size); if `tableLength` is present, skip the entries following it.
  - `data`: record data start offset and size. For `RF64` with chunk size `0xFFFFFFFF`, use the `ds64` `dataSize`; otherwise, if size is `0xFFFFFFFF`, use the remaining file length; the final size is clamped to the actual remaining file bytes. Chunk walking stops at `data` (later chunks are ignored).
  - other chunks: skipped (including odd padding).
- Accepted range:
  - `formatTag` is `1` (PCM) or `3` (IEEE float);
  - `channels` ∈ 1–8; `sampleRate > 0`; `bitsPerSample` ∈ 8..32 and a multiple of 8;
  - IEEE float is supported only at 32-bit (`bitsPerSample == 32`).
- Other encodings (A-law, μ-law, ADPCM, etc.), missing `fmt `/`data`, or non-32-bit float throw `IllegalArgumentException` / fail `require`.
- `WavInfo` provides `blockAlign = channels * ceil(bits/8)`, `frames = dataSize / blockAlign`, `dataOffset`, `dataSize`, `rf64`.

### Import (`WavCodec.import(wavFile, outSplg, codec = PCM16_RAW, onProgress)`)

- Creates a new SPLG v1 file reusing the WAV's `sampleRate`, with the writer's default `blockFrames = 4096`, mono, 16-bit.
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

### Export (`WavCodec.export(splgFile, out, onProgress)`)

- Supports **mono** SPLG only (header `channels == 1`); otherwise `require` fails.
- Total frames come from `SplgReader.countFrames` (using the `END1` fast path or falling back to scanning); `dataBytes = frames * 2`.
- When `dataBytes > 0xFFFFFFFF` (over 4 GiB), RF64 is written; otherwise a regular RIFF WAV. Samples are always **little-endian PCM16**, streamed out in SPLG block order.
- Normal RIFF header (44 bytes): `"RIFF"`, `riffSize = 36 + dataBytes` (u32), `"WAVE"`, `"fmt "` (size 16, PCM=1, channels 1, sample rate, `byteRate = sampleRate * 2`, `blockAlign = 2`, bits = 16), `"data"`, `dataBytes` (u32).
- RF64 header (80 bytes): `"RF64"`, `0xFFFFFFFF`, `"WAVE"`, `"ds64"` (size 28, `riffSize = 72 + dataBytes`, `dataSize = dataBytes`, `sampleCount = frames`, `tableLength = 0`), the same 16-byte `fmt ` chunk as above, `"data"`, `0xFFFFFFFF`.
- The returned stream is not closed automatically (caller closes it); `onProgress(writtenFrames, totalFrames)` is called after each SPLG block is written.

## Other

- Spectrum frames, display mapping, peaks and level statistics are in-memory data structures and are not persisted; see [ARCHITECTURE.md](ARCHITECTURE.md).
- Codecs such as Opus / FLAC are **not implemented**; SPLG v1 currently supports only the two codecs above, `PCM16_RAW` and `PCM16_DEFLATE`. Remaining work is tracked in [TODO.md](TODO.md).
