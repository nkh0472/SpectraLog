# SpectraLog 文件格式

简体中文 | [English](../FORMAT.md)

本文档给出 `:core` 模块实际实现（`core/src/main/kotlin/dev/spectralog/core/format/`）中的文件格式细节：

- [SPLG v1](#splg-v1) —— 只追加、抗崩溃的采集容器（`SplgFormat.kt`）
- [统计 CSV](#统计-csv) —— 每秒电平统计（`StatsCsvWriter.kt`）
- [WAV / RF64](#wav--rf64) —— 导入与导出（`WavCodec.kt`）

除非另有说明，所有多字节整数均为**小端序（little-endian）**。CRC 均为标准 IEEE 802.3 CRC-32（`java.util.zip.CRC32`，反射多项式 `0xEDB88320`，初值与结果异或 `0xFFFFFFFF`），以 `Int` 存储。

## SPLG v1

SPLG 是 SpectraLog 的采集容器，设计目标是**只追加**和**崩溃可恢复**：写入过程中只有追加，正常关闭时追加一个结束标记；即使进程被杀死或设备断电，读取器也能保留最后一个完整且通过校验的数据块。

### 文件整体布局

```
+---------------------------+  偏移 0
| 文件头 (32 字节)           |
+---------------------------+  偏移 32
| 数据块 0 (24 字节块头 + payload)
+---------------------------+
| 数据块 1 ...
+---------------------------+
| ...                        |
+---------------------------+
| 结束标记 (12 字节, 正常关闭时写入)
+---------------------------+
```

### 文件头（32 字节）

| 偏移 | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | 固定为 `"SPLG"`（`53 50 4C 47`） |
| 4 | 2 | u16 | `version` | 格式版本，当前为 `1`；读取器拒绝其他值 |
| 6 | 2 | u16 | `codec` | 编码 ID：`0 = PCM16_RAW`，`1 = PCM16_DEFLATE` |
| 8 | 4 | u32 | `sampleRate` | 采样率（Hz），必须 > 0 |
| 12 | 2 | u16 | `channels` | 声道数。写入器当前总是写 `1`；读取器接受 1–8 |
| 14 | 2 | u16 | `bitsPerSample` | 每样本位深；读取器只接受 `16` |
| 16 | 2 | u16 | `blockFrames` | 写入器每块的标称帧数（1–65535，默认 4096）；文件末尾最后一块可以少于该值 |
| 18 | 2 | u16 | `reserved` | 保留，写入 `0`，读取器忽略 |
| 20 | 8 | u64 | `startTimeMillis` | 采集起始 Unix 时间（毫秒） |
| 28 | 4 | u32 | `crc32` | 对偏移 `0..27`（前 28 字节）的 CRC-32 |

### 数据块

每个数据块由 24 字节块头和紧随其后的 payload 组成。

| 偏移（相对块头） | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | 固定为 `"BLK1"`（`42 4C 4B 31`） |
| 4 | 4 | u32 | `payloadLen` | payload 字节数；读取器要求 `1 <= payloadLen <= 16777216`（16 MiB） |
| 8 | 2 | u16 | `frames` | 该块包含的 PCM 帧数（u16，故单块最多 65535 帧） |
| 10 | 2 | u16 | `flags` | 位标志，见下 |
| 12 | 8 | u64 | `timestampMillis` | 该块起始帧的时间戳（Unix 毫秒） |
| 20 | 4 | u32 | `crc32` | 对 **payload 字节**（不含块头）的 CRC-32 |
| 24 | `payloadLen` | 字节 | `payload` | 编码后的样本数据 |

`flags` 定义：

| 位 | 名称 | 含义 |
| --- | --- | --- |
| bit 0（`0x0001`） | `FLAG_PAYLOAD_RAW` | 置位：payload 为原始 PCM 字节；清零：payload 为 zlib（RFC 1950）压缩流 |
| 其他位 | 保留 | 写入器写 0；读取器忽略 |

#### 样本数据

- 无论是否压缩，解码后的数据体积必须恰好等于 `frames * 2` 字节，即 `frames` 个 16 位有符号小端整数（PCM16），声道布局由文件头的 `channels` 决定（当前写入器只写单声道）。
- `PCM16_RAW`（codec = 0）：所有块都以 `flags = 1` 写入，payload 就是原始 PCM16 字节。
- `PCM16_DEFLATE`（codec = 1）：写入器用 `java.util.zip.Deflater(Deflater.BEST_SPEED)` 对原始 PCM 块做 zlib 封装（RFC 1950，默认 `nowrap = false`）压缩；**仅当压缩后字节数严格小于原始字节数时**才写入压缩 payload 并置 `flags = 0`，否则退回原始 payload 且 `flags = 1`。因此同一文件内可以混合出现原始块与压缩块。
- 读取器只看每个块自己的 `flags`：`flags & 1 != 0` 直接使用 payload；否则要求文件头 `codec == PCM16_DEFLATE`，用 `Inflater`（zlib 格式）解压，解压后大小超过 16 MiB 视为失败。
- 旧的写入器/新版本可能使用未知的编码 ID；读取器遇到未知 codec 直接报 `Unknown SPLG codec`。

#### 块时间戳

块头中的 `timestampMillis` 由写入器按下列公式计算（整数运算）：

```
timestampMillis = startTimeMillis + blockStartFrame * 1000 / sampleRate
```

其中 `blockStartFrame` 是块首帧在整段采集中的帧序号（从 0 开始，等于该块写入前已累计的帧数）。读取器不校验该字段，仅原样返回。

#### 写入与同步策略（`SplgWriter`）

- 构造时立即写出 32 字节文件头（`FileOutputStream(file, false)`，覆盖模式）。
- `writePcm16(samples, offset, length)` 把样本追加到长度为 `blockFrames` 的内部缓冲；缓冲满时写一个完整块（`sync = false`）。
- `writeNormalized(FloatArray, ...)` 先转换为 PCM16（样本乘以 32767，`roundToInt` 四舍五入后钳位到 `[-32768, 32767]` 再转为 Short）再走 `writePcm16`。
- `flush(sync = true)` 把当前未满块写出。
- 每个块写完后，若调用方要求 `sync`，或距上次 `fsync` 已超过 `syncIntervalMs`（默认 1000 ms），则调用 `FileOutputStream.fd.sync()`（`fsync`）。读完 `blockFrames` 自动触发的块写不强制同步，只有满足时间间隔才同步。
- `close()`：先以 `sync = true` 写出剩余未满块，再追加 12 字节结束标记，`flush()`、`fsync()` 并关闭文件。重复调用安全。

### 结束标记（12 字节）

| 偏移（相对标记） | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | 固定为 `"END1"`（`45 4E 44 31`） |
| 4 | 8 | u64 | `totalFrames` | 整个文件的 PCM 帧总数（跨所有数据块） |

结束标记只表示“写入被正常关闭”。读取器读到它后停止迭代，**不会**把该值与实际读取到的块帧数之和做一致性校验；需要精确帧数时请遍历数据块（`SplgReader.readNext` 累加）而不是只信尾标记。

### 读取与崩溃恢复（`SplgReader`）

1. 读取并校验 32 字节文件头：magic 必须为 `SPLG`，偏移 28 的 CRC 必须与偏移 `0..27` 的 CRC-32 一致，`version` 必须为 1，`codec` 必须已知，`sampleRate > 0`、`channels ∈ 1..8`、`bitsPerSample == 16`、`blockFrames > 0`，否则抛出 `IllegalArgumentException`（文件头损坏无法恢复）。
2. `readNext()` 循环读取数据块，遇到以下任一情况时停止并返回 `null`，同时把原因写入 `error`：

   | 情况 | `error` 内容 |
   | --- | --- |
   | 刚好在块边界到达文件尾（没有任何字节） | 不设置错误，正常结束 |
   | magic 不足 4 字节 | `Truncated block header (ignored tail)` |
   | magic 既不是 `BLK1` 也不是 `END1` | `Corrupt block magic (ignored tail)` |
   | `END1` 之后的 8 字节不足 | `Truncated end marker` |
   | 块头剩余 20 字节不足 | `Truncated block header (ignored tail)` |
   | `payloadLen == 0`、`payloadLen > 16 MiB`，或 `flags` 未置 RAW 位且文件头 codec 不是 `PCM16_DEFLATE` | `Invalid block header (ignored tail)` |
   | payload 字节不足 | `Truncated block payload (ignored tail)` |
   | payload CRC 不符 | `Block CRC mismatch (ignored tail)` |
   | 压缩块解压失败（含 zlib 数据错误、解压结果超过 16 MiB） | `Block decompression failed (ignored tail)` |
   | 解压/原始数据长度不等于 `frames * 2` | `Block frame count mismatch (ignored tail)` |

3. 因此崩溃留下的半块 payload、半截块头、半截结束标记，或者最后一块 CRC 坏掉（例如断电导致部分扇区未落盘），都只会被忽略，之前所有完整且 CRC 正确的块仍可读出。

#### 帧数快速路径（`SplgFormat`/`SplgReader.countFrames`）

- 若文件长度 ≥ 44 字节，且最后 12 字节以 `END1` 开头、其中的 `totalFrames`（按有符号 64 位解释）≥ 0，则直接返回该值，不扫描数据块。
- 否则回退到 `scanFrames`：顺序解码所有有效块并累加 `frames`（同样在第一个无效块处停止）。
- 注意：快速路径信任尾标记；对于被截断但从中间某处又碰巧以 `END1` 结尾的文件，`scanFrames` 才是严格按块校验的结果。

### 兼容性规则

- 文件头与块头的 `magic` 决定了版本；新增字段必须放在现有字段之后并通过 `version` 或保留位区分，不能改变 v1 已有偏移。
- v1 读取器对 `flags` 的其他位与 `reserved` 字段一律忽略，写入器应写 0。
- 单块上限：`blockFrames` 与块内 `frames` 均为 u16（≤ 65535），`payloadLen` 上限 16 MiB。因此 16 位单声道的最大块为 65535 帧（含块头共约 128 KiB 原始数据）；较大的 `blockFrames` 或声道数会在读取时被拒绝。

## 统计 CSV

`StatsCsvWriter` 输出一个独立的 UTF-8 文本文件（与 SPLG 分开，不嵌入 SPLG 容器内）：

- 首行表头固定为：

  ```
  timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db
  ```

- 每行数据使用 `Locale.US` 格式化：

  ```
  %d,%.2f,%.2f,%.2f,%.2f,%.2f
  ```

  即 `timestampMs`（整数毫秒）、`rmsDb`、`peakDb`、`noiseFloorDb`、`peakFrequencyHz`、`peakDbAtFrequency`（均保留两位小数，不添加千分位）。
- 每写一行立即 `flush()`；按设计以一秒为间隔写入一行，因此崩溃最多丢失当前这一秒。
- 行结束符由 `BufferedWriter.newLine()` 决定（在 Android/Linux 上为 `\n`）。

## WAV / RF64

`WavCodec` 处理 RIFF WAVE 与 RF64（`RF64` + `ds64` 块）容器，所有字段按 RIFF 约定为小端序。

### 解析（`info` / `parse`）

- 文件必须以 `"RIFF"` 或 `"RF64"` 开头，偏移 8 处为 `"WAVE"`；`RF64` 会标记 `rf64 = true`。
- 依次遍历 chunk（`id[4] + size u32`，奇数长度 chunk 后有一个填充字节）：
  - `fmt `：至少 16 字节，读取 `formatTag`、`channels`、`sampleRate`、`byteRate`（忽略）、`blockAlign`（忽略）、`bitsPerSample`；若 `formatTag == 0xFFFE`（`WAVE_FORMAT_EXTENSIBLE`）且 chunk ≥ 26 字节，则采用偏移 24 处的子格式 tag 代替。
  - `ds64`：至少 24 字节时读取 `riffSize`（忽略）与 `dataSize`（作为 RF64 的 data 大小）；若存在 `tableLength` 则跳过其后的表项。
  - `data`：记录数据起始偏移与大小。对 `RF64` 且 chunk size 为 `0xFFFFFFFF` 时使用 `ds64` 的 `dataSize`；其他情况若 size 为 `0xFFFFFFFF` 则取文件剩余长度；最终大小不超过文件实际剩余字节数，超出部分被截断到剩余长度。遇到 `data` 即停止遍历（忽略其后的 chunk）。
  - 其他 chunk：跳过（含奇数填充）。
- 可接受的范围：
  - `formatTag` 为 `1`（PCM）或 `3`（IEEE float）；
  - `channels` ∈ 1–8；`sampleRate > 0`；`bitsPerSample` ∈ 8..32 且为 8 的倍数；
  - IEEE float 只支持 32 位（`bitsPerSample == 32`）。
- 其余编码（A-law、μ-law、ADPCM 等）、缺失 `fmt `/`data`、或 float 非 32 位都会抛出 `IllegalArgumentException` / `require` 失败。
- `WavInfo` 提供 `blockAlign = channels * ceil(bits/8)`、`frames = dataSize / blockAlign`、`dataOffset`、`dataSize`、`rf64`。

### 导入（`WavCodec.import(wavFile, outSplg, codec = PCM16_RAW, onProgress)`）

- 生成新的 SPLG v1 文件，采样率沿用 WAV 的 `sampleRate`，写入器使用默认 `blockFrames = 4096`、单声道、16 位。
- 每次读取 8192 帧：
  - **快速路径**：输入为 PCM16 且单声道时直接按小端读出 `ShortArray` 写入；
  - 其他情况：逐样本解码为归一化 double，多声道取**算术平均**下混为单声道，再由 `writeNormalized` 转为 PCM16（`* 32767` 四舍五入并钳位到 `[-32768, 32767]`）。
- PCM 样本解码规则：

  | 位深 | 解码 |
  | --- | --- |
  | 8 位无符号 | `(byte - 128) / 128.0` |
  | 16 位有符号 | `s16 / 32768.0` |
  | 24 位有符号 | 符号扩展为 32 位后 `/ 8388608.0` |
  | 32 位有符号 | `s32 / 2147483648.0` |
  | 32 位 IEEE float | 按小端位模式转 `Float` 后作为 double |

- 不做重采样，不做音量归一化；`onProgress(已处理帧数)` 按块回调。

### 导出（`WavCodec.export(splgFile, out, onProgress)`）

- 仅支持**单声道** SPLG（文件头 `channels == 1`），否则 `require` 失败。
- 总帧数取自 `SplgReader.countFrames`（会走 `END1` 快速路径或回退扫描），`dataBytes = frames * 2`。
- 当 `dataBytes > 0xFFFFFFFF`（超过 4 GiB）时输出 RF64，否则输出普通 RIFF WAV；样本始终是**小端 PCM16**，数据按 SPLG 块顺序流式写出。
- 普通 RIFF 头（44 字节）：`"RIFF"`、`riffSize = 36 + dataBytes`（u32）、`"WAVE"`、`"fmt "`（size 16，PCM=1，声道数 1，采样率，`byteRate = sampleRate * 2`，`blockAlign = 2`，bits = 16）、`"data"`、`dataBytes`（u32）。
- RF64 头（80 字节）：`"RF64"`、`0xFFFFFFFF`、`"WAVE"`、`"ds64"`（size 28，`riffSize = 72 + dataBytes`、`dataSize = dataBytes`、`sampleCount = frames`、`tableLength = 0`）、与上面相同的 16 字节 `fmt ` 块、`"data"`、`0xFFFFFFFF`。
- 返回的流不会自动关闭（调用方负责关闭）；`onProgress(已写出帧数, 总帧数)` 在每个 SPLG 块写出后回调。

## 其他

- 频谱帧、显示映射、峰值、电平统计都是内存中的数据结构，不落盘；详见 [ARCHITECTURE.md](ARCHITECTURE.md)。
- Opus / FLAC 等编码**尚未实现**，SPLG v1 目前只支持上述 `PCM16_RAW` 与 `PCM16_DEFLATE` 两种编码；剩余工作见 [TODO.md](TODO.md)。
