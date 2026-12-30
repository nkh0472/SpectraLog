# SpectraLog 文件格式

简体中文 | [English](../FORMAT.md)

本文档给出 `:core` 模块实际实现（`core/src/main/kotlin/dev/spectralog/core/format/`）中的文件格式细节：

- [SPLG v1](#1-splg-v1) —— 只追加、前缀可恢复的采集容器（`SplgFormat.kt`）
- [统计 CSV](#2-统计-csv) —— 每秒电平统计（`StatsCsvWriter.kt`）
- [WAV / RF64](#3-wav--rf64) —— 导入与导出（`WavCodec.kt`）
- [会话归档（ZIP）](#4-会话归档zip) —— 确定性的本地摘要包（`SessionArchive.kt`）

除非另有说明，所有多字节整数均为**小端序（little-endian）**。CRC 均为标准 IEEE 802.3 CRC-32（`java.util.zip.CRC32`，反射多项式 `0xEDB88320`，初值与结果异或 `0xFFFFFFFF`），以 `Int` 存储。

## 1. SPLG v1

SPLG 是 SpectraLog 的采集容器，设计目标是**只追加**和**崩溃可恢复**：写入过程中只有追加，正常关闭时追加一个结束标记；即使进程被杀死或设备断电，读取器也能保留最后一个完整且通过校验的数据块。

### 1.1 文件整体布局

```
+---------------------------+  偏移 0
| 文件头 (32 字节)           |
+---------------------------+  偏移 32
| 可选元数据 (`META`)        |  仅在调用方提供时写入
+---------------------------+
| 数据块 0 (24 字节块头 + payload)
+---------------------------+
| 数据块 1 ...
+---------------------------+
| ...                        |
+---------------------------+
| 结束标记 (12 字节, 正常关闭时写入)
+---------------------------+
```

### 1.2 文件头（32 字节）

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

### 1.3 可选文件头元数据（`META`）

元数据区在格式上是可选的：写入器可以省略它，此时文件字节与旧版 v1 布局完全一致（文件头后直接是第一个 `BLK1`）。SpectraLog 的采集写入器现在总会写入该区；没有元数据的旧文件仍可正常读取、校验和修复，旧文件回归包含在测试套件中。

存在时，该区只出现一次，紧跟在 32 字节文件头之后、第一个 `BLK1` 之前，由 16 字节区头和 TLV 载荷组成：

| 偏移 | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | 固定为 `"META"`（`4D 45 54 41`） |
| 4 | 2 | u16 | `version` | 元数据区版本，当前为 `1`；其他值被拒绝 |
| 6 | 2 | u16 | `reserved` | 必须为 `0`；非零值被拒绝 |
| 8 | 4 | u32 | `payloadLen` | TLV 载荷字节数；必须满足 `1 <= payloadLen <= 65536`（64 KiB） |
| 12 | 4 | u32 | `crc32` | 仅对 TLV 载荷字节（不含区头）的 CRC-32 |
| 16 | `payloadLen` | 字节 | `payload` | TLV 字段条目序列 |

每个 TLV 字段条目为：

| 偏移（相对字段） | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 2 | u16 | `tag` | 字段 ID（见下方字段表） |
| 2 | 2 | u16 | `fieldVersion` | 该字段载荷的版本；当前为 `1` |
| 4 | 4 | u32 | `length` | 载荷字节数 |
| 8 | `length` | 字节 | `payload` | 字段载荷；编码方式由 `tag` 决定 |

写入器按 `tag` 升序输出字段，每个 tag 最多一次；缺失（`null`）字段和空 `bookmarks` 列表不写入。读取器接受任意字段顺序，但会拒绝重复 tag、截断条目，以及超过剩余载荷的 `length`。未知 tag 和 `fieldVersion` 不为 `1` 的字段会被跳过（仍会检查其声明的长度边界）；`repair` 会逐字节复制原始元数据区，因此未知字段能经修复保留，而通过 `SplgMetadata` 重写时只重新输出已知字段。所有整数均为小端序，字符串为严格 UTF-8，且只输出文档列出的字段（从不写入时区、设备型号、Android 版本、位置或网络标识）。

| Tag | 字段 | 类型 / 载荷 | 说明 |
| --- | --- | --- | --- |
| 1 | `schema_version` | u32（4 字节） | 元数据模式版本；必填，当前为 `1`；其他值被拒绝 |
| 2 | `audio_source` | UTF-8 字符串，最多 256 个编码字节 | 自由文本音频来源描述 |
| 3 | `sample_rate` | u32（4 字节） | 采样率（Hz），`> 0` |
| 4 | `channels` | u16（2 字节） | 声道数，`1..8` |
| 5 | `bits_per_sample` | u16（2 字节） | 每样本位深，`1..65535` |
| 6 | `codec` | u16（2 字节） | SPLG 编码 ID（`0` 或 `1`），必须是已知编码 |
| 7 | `block_frames` | u16（2 字节） | 每块标称帧数，`1..65535` |
| 8 | `start_time_ms` | u64（8 字节） | 采集起始 Unix 时间（毫秒），与文件头字段一致 |
| 9 | `analysis` | 嵌套 TLV（见下） | 分析设置 |
| 10 | `calibration_offset_db` | f64（8 字节，IEEE 754） | 校准偏移（dB）；必须为有限值 |
| 11 | `app_version` | UTF-8 字符串，最多 64 个编码字节 | 写入该文件的 SpectraLog 版本 |
| 12 | `bookmarks` | 见下 | 书签；列表为空时整个字段不写入 |
| 13 | `source` | 嵌套 TLV（见下） | 转换录音的可选源文件信息；不存在时不写入 |
| 14 | `micCorrectionSha256` | UTF-8 字符串，恰好 64 个小写十六进制字符 | 用于显示/分析的麦克风校正 CSV 的 SHA-256；不存在时不写入 |

`analysis` 载荷本身也是使用相同 8 字节字段头的 TLV 序列：

| Tag | 字段 | 类型 / 载荷 | 说明 |
| --- | --- | --- | --- |
| 1 | `mode` | UTF-8 字符串，最多 128 个编码字节 | 分析模式名称 |
| 2 | `fft_size` | u32（4 字节） | FFT 大小，`>= 0` |
| 3 | `window` | UTF-8 字符串，最多 128 个编码字节 | 窗函数名称 |
| 4 | `hop` | u32（4 字节） | hop 大小，`>= 0` |
| 5 | `dc_removal` | u8（1 字节） | `0` = 关，`1` = 开 |
| 6 | `filter_preset` | UTF-8 字符串，最多 128 个编码字节 | 滤波预设名称 |
| 7 | `averaging` | UTF-8 字符串，最多 128 个编码字节 | 频谱平均设置 |
| 其他 | — | — | v1 读取器跳过 |

`mode` 记录实际分析模式：`FFT`、`THIRD_OCTAVE`、`CQT`、`FFT_RECORD_ONLY_SPARSE` 或
`RECORD_ONLY`。采集写入器只在 FFT 模式下写入 `fft_size`、`window` 与 `dc_removal`，在适用时
写入 `filter_preset` 与 `averaging`，`hop` 为实际有效跳步；省略缺失或不适用字段。
`FFT_RECORD_ONLY_SPARSE` 标识仅录制且保存 CSV 时使用的 FFT；普通 `RECORD_ONLY` 只记录模式与
跳步。没有元数据的旧文件仍可读取。

`bookmarks` 载荷：

| 偏移（相对 bookmarks 载荷） | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 2 | u16 | `count` | 书签数量，`0..256` |
| 2+ | 不定 | 条目 | `bookmarks` | `count` 个条目：`timestampMs` u64（8 字节，非负）、`labelLen` u16（2 字节，`0..128`）、`label` UTF-8 字节 |

书签为可选项：只有调用方提供带非空 `bookmarks` 列表的 `SplgMetadata` 时才导出/导入，默认不写入书签字段。最大数量为 **256**，标签最长 **128 个 UTF-8 编码字节**（允许空标签）。超过 256 个书签、标签过长或时间戳为负时，编码阶段（创建任何输出文件之前）直接抛出 `IllegalArgumentException` 拒绝，不做静默截断。读取器会拒绝声明数量超过 256、标签过长或 bookmarks 载荷内存在尾随字节的情况。

`source` 载荷记录转换录音的来源（WAV/RF64 导入时为原文件的声道数、位深、采样率、容器类型和混音方式）。SPLG 音频流本身仍为单声道 16-bit，采样率取自文件头。所有字段均可选：

| Tag | 字段 | 类型 / 载荷 | 说明 |
| --- | --- | --- | --- |
| 1 | `channels` | u16（2 字节） | 原始声道数，`1..65535` |
| 2 | `bits_per_sample` | u16（2 字节） | 原始位深，`1..65535` |
| 3 | `sample_rate` | u32（4 字节） | 原始采样率（Hz），`> 0` |
| 4 | `rf64` | u8（1 字节） | 原始容器是否为 RF64：`0` = 否，`1` = 是 |
| 5 | `downmix` | UTF-8 字符串，最多 64 个编码字节 | 使用的混音方式，如 `none` 或 `arithmetic_mean` |
| 其他 | — | — | v1 读取器跳过 |

校验与兼容规则：

- `SplgReader` 在文件头之后立即校验元数据区，并通过 `metadata` 暴露（不存在时为 `null`）。错误的 magic/版本、非零 `reserved`、长度不在 `1..65536` 内、区头/载荷截断、CRC 不符、TLV 格式错误（重复 tag、长度越界、非法 UTF-8、缺失或不支持的 `schema_version`、取值越界）都会使读取器构造函数抛出 `IllegalArgumentException`。
- `SplgFormat.verify` 校验同样规则，但以 `valid = false` 加 `error` 报告而不抛出；元数据区截断通过 `truncationOffset` 报告。合法时 `VerifyResult.metadata` 携带解码后的元数据。`META` 区若不在紧邻文件头之后的位置且只出现一次（例如重复区或出现在数据块之后），会报告为位置错误，`readNext()` 停止并记录 `Metadata chunk out of place (ignored tail)`。
- `SplgReader.scanFrames` 与 `countFrames` 会透明跳过合法元数据区（走读取器或未改动的 `END1` 快速路径）；`strictCountFrames` 接受合法元数据。未知块 magic 仍报 `Bad block magic` / `Corrupt block magic (ignored tail)`，未知 codec ID 仍报 `Unknown SPLG codec`。
- `SplgFormat.repair` 先校验文件头与元数据，把两者逐字节复制，再复制有效块前缀并重写 `END1`；元数据无效时，在创建任何输出之前修复就失败。`copiedBytes` 包含元数据区。

### 1.4 数据块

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
| bit 1（`0x0002`） | `FLAG_DISCONTINUITY` | 置位：本块起始帧与上一块不连续（丢帧、暂停恢复、采集重启） |
| bit 2（`0x0004`） | `FLAG_TIMESTAMP_ESTIMATED` | 置位：时间戳由帧数推导而非系统时钟，或系统时间发生跳变 |
| 其他位 | 保留 | 写入器写 0；读取器保留并忽略未知位 |

#### 1.4.1 样本数据

- 无论是否压缩，解码后的数据体积必须恰好等于 `frames * 2` 字节，即 `frames` 个 16 位有符号小端整数（PCM16），声道布局由文件头的 `channels` 决定（当前写入器只写单声道）。
- `PCM16_RAW`（codec = 0）：所有块都以 `flags = 1` 写入，payload 就是原始 PCM16 字节。
- `PCM16_DEFLATE`（codec = 1）：写入器用 `java.util.zip.Deflater(Deflater.BEST_SPEED)` 对原始 PCM 块做 zlib 封装（RFC 1950，默认 `nowrap = false`）压缩；**仅当压缩后字节数严格小于原始字节数时**才写入压缩 payload 并置 `flags = 0`，否则退回原始 payload 且 `flags = 1`。因此同一文件内可以混合出现原始块与压缩块。
- 读取器只看每个块自己的 `flags`：`flags & 1 != 0` 直接使用 payload；否则要求文件头 `codec == PCM16_DEFLATE`，用 `Inflater`（zlib 格式）解压，解压后大小超过 16 MiB 视为失败。
- 旧的写入器/新版本可能使用未知的编码 ID；读取器遇到未知 codec 直接报 `Unknown SPLG codec`。

#### 1.4.2 块时间戳

块头中的 `timestampMillis` 由写入器按下列公式计算（整数运算）：

```
timestampMillis = startTimeMillis + blockStartFrame * 1000 / sampleRate
```

其中 `blockStartFrame` 是块首帧在整段采集中的帧序号（从 0 开始，等于该块写入前已累计的帧数）。读取器不校验该字段，仅原样返回。

#### 1.4.3 写入与同步策略（`SplgWriter`）

- 构造时立即写出 32 字节文件头（`FileOutputStream(file, false)`，覆盖模式）。
- `writePcm16(samples, offset, length)` 把样本追加到长度为 `blockFrames` 的内部缓冲；缓冲满时写一个完整块。每写一个块都会递增 `blocksWritten`，并在第一次写块时启动周期性同步线程。
- `writeNormalized(FloatArray, ...)` 先转换为 PCM16（样本乘以 32767，`roundToInt` 四舍五入后钳位到 `[-32768, 32767]` 再转为 Short）再走 `writePcm16`。
- `flush(sync = true)` 把当前未满块写出；`sync` 为 true 时还会在调用线程上同步执行一次 `FileOutputStream.fd.sync()`（`fsync`）。
- 周期性同步：写完第一个块后，后台守护线程（`splg-sync-<文件名>`）每隔 `syncIntervalMs`（默认 1000 ms，必须为正数）醒来一次，只有 `blocksWritten > blocksSynced` 时才执行 `fsync`；若同步抛异常，`blocksSynced` 保持不变，下一个周期重试。因此缓冲写满时自动触发的块写不会在写入方（采集）线程上做 `fsync`。
- `close()`：先写出剩余未满块，停止并等待同步线程结束，然后在同步互斥锁内追加 12 字节结束标记、`flush()`、执行最后一次 `fsync()` 并关闭文件。重复调用安全。

### 1.5 结束标记（12 字节）

| 偏移（相对标记） | 长度 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- | --- |
| 0 | 4 | ASCII | `magic` | 固定为 `"END1"`（`45 4E 44 31`） |
| 4 | 8 | u64 | `totalFrames` | 整个文件的 PCM 帧总数（跨所有数据块） |

结束标记只表示“写入被正常关闭”。读取器读到它后停止迭代，**不会**把该值与实际读取到的块帧数之和做一致性校验；需要精确帧数时请遍历数据块（`SplgReader.readNext` 累加）而不是只信尾标记。

### 1.6 读取与崩溃恢复（`SplgReader`）

1. 读取并校验 32 字节文件头：magic 必须为 `SPLG`，偏移 28 的 CRC 必须与偏移 `0..27` 的 CRC-32 一致，`version` 必须为 1，`codec` 必须已知，`sampleRate > 0`、`channels ∈ 1..8`、`bitsPerSample == 16`、`blockFrames > 0`，否则抛出 `IllegalArgumentException`（文件头损坏无法恢复）。紧跟在文件头之后，如果接下来 4 个字节是 `META`，则读取并校验可选元数据区（见上文）并通过 `metadata` 暴露；元数据无效同样抛出 `IllegalArgumentException`。否则这 4 个字节留给 `readNext()`。
2. `readNext()` 循环读取数据块，遇到以下任一情况时停止并返回 `null`，同时把原因写入 `error`：

   | 情况 | `error` 内容 |
   | --- | --- |
   | 刚好在块边界到达文件尾（没有任何字节） | 不设置错误，正常结束 |
   | magic 不足 4 字节 | `Truncated block header (ignored tail)` |
   | magic 为 `META`（重复的元数据块，或出现在文件头位置之后的元数据） | `Metadata chunk out of place (ignored tail)` |
   | magic 既不是 `BLK1`、`END1` 也不是 `META` | `Corrupt block magic (ignored tail)` |
   | `END1` 之后的 8 字节不足 | `Truncated end marker` |
   | 块头剩余 20 字节不足 | `Truncated block header (ignored tail)` |
   | `payloadLen == 0`、`payloadLen > 16 MiB`，或 `flags` 未置 RAW 位且文件头 codec 不是 `PCM16_DEFLATE` | `Invalid block header (ignored tail)` |
   | payload 字节不足 | `Truncated block payload (ignored tail)` |
   | payload CRC 不符 | `Block CRC mismatch (ignored tail)` |
   | 压缩块解压失败（含 zlib 数据错误、解压结果超过 16 MiB） | `Block decompression failed (ignored tail)` |
   | 解压/原始数据长度不等于 `frames * 2` | `Block frame count mismatch (ignored tail)` |

3. 因此崩溃留下的半块 payload、半截块头、半截结束标记，或者最后一块 CRC 坏掉（例如断电导致部分扇区未落盘），都只会被忽略，之前所有完整且 CRC 正确的块仍可读出。

#### 1.6.1 帧数快速路径（`SplgFormat`/`SplgReader.countFrames`）

- 若文件长度 ≥ 44 字节，且最后 12 字节以 `END1` 开头、其中的 `totalFrames`（按有符号 64 位解释）≥ 0，则直接返回该值，不扫描数据块。
- 否则回退到 `scanFrames`：顺序解码所有有效块并累加 `frames`（同样在第一个无效块处停止）。
- 注意：快速路径信任尾标记；对于被截断但从中间某处又碰巧以 `END1` 结尾的文件，`scanFrames` 才是严格按块校验的结果。

#### 1.6.2 严格校验、修复与帧数统计

- `SplgReader.verify(file, timestampToleranceMs = 2L)` 只读扫描整个文件，校验文件头、可选元数据区（magic、版本、长度上限、CRC、TLV 字段边界及紧邻文件头的位置）、块 CRC、`frames * 2`、16 MiB 解压上限、时间戳单调性及其相对 `startTimeMillis + cumulativeFrames * 1000 / sampleRate` 的偏差，以及物理文件末尾唯一的 `END1` 是否与扫描帧数一致。返回的 `VerifyResult` 包含 `valid`、`header`、`blockCount`、`frameCount`、`durationMs`、`encodedPayloadBytes`、`rawPcmBytes`、`compressionRatio`、`firstInvalidBlockOffset`、`truncationOffset`、`endMarkerPresent`、`endMarkerTotalFrames`、`error` 与 `metadata`；损坏或不可读内容返回 `valid = false` 而不抛出异常。`flags` 不会放宽时间戳校验。
- `SplgReader.repair(file, output)` 先校验文件头与可选元数据区，把元数据（逐字节）和有效块前缀流式写入输出目录中的临时文件，追加新的 `END1`，再替换 `output`。原文件不会被修改，且源与目标路径不得相同。`RepairResult` 报告 `output`、`sourceWasValid`、`blockCount`、`frameCount`、`copiedBytes`（包含元数据区）、`droppedTailBytes` 与 `outputBytes`。
- `SplgReader.strictCountFrames(file)` 委托给 `verify`，在文件截断、CRC 或元数据错误、`END1` 伪造时抛出异常；合法元数据会被接受。`countFrames` 仍是显示用的快速路径；需要精确帧数的 WAV 导出、修复与统计可改用严格扫描。

### 1.7 兼容性规则

- 文件头与块头的 `magic` 决定了版本；v1 已有偏移不能改变。新的可选文件头信息放入 `META` 区（带版本的 TLV 字段）；固定文件头/块结构内的新增字段必须放在现有字段之后，并通过 `version` 或保留位区分。
- v1 读取器保留并忽略 `flags` 未知位（bit 0 仍决定 RAW 或压缩）；写入器应把未使用位（包括条件不适用时的 bit 1 与 bit 2）写 0。`reserved` 字段忽略。
- 单块上限：`blockFrames` 与块内 `frames` 均为 u16（≤ 65535），`payloadLen` 上限 16 MiB。因此 16 位单声道的最大块为 65535 帧（含块头共约 128 KiB 原始数据）；较大的 `blockFrames` 或声道数会在读取时被拒绝。

### 1.8 扩展点与兼容性

| 扩展点 | 读取器行为 | 写入器 / 版本规则 |
| --- | --- | --- |
| 可选文件头元数据（`META` 区 + 带版本的 TLV 字段） | v1 读取器解析该区，校验 magic/版本/长度/CRC/字段边界与位置，并跳过未知 tag 或未知字段版本的字段 | 新字段沿用 TLV 的 `tag` + `fieldVersion` + `length` 框架；改变既有含义时必须提升 `schema_version` 或区 `version`；仅在提供元数据时写入，因此旧文件保持字节一致 |
| 数据块头中的未知 `flags` 位 | 忽略；bit 0 仍决定 RAW 或压缩，已知语义位保持含义 | 写入器把未使用位写 0；可为未定义位赋予新含义而无需提升版本 |
| 未知 `codec` 值 | 报错（`Unknown SPLG codec`），不会按猜测的编码解码 | 支持新编码需要提升格式版本并更新读取器 |
| 未知数据块 `magic` | 停止并报错（`Bad block magic` / `Corrupt block magic (ignored tail)`），不会误解析 | 写入器从不写入未知块 magic，也不向既有文件插入新的块类型 |
| 更改现有字段偏移或含义 | 禁止：v1 的 32 字节文件头、24 字节块头、12 字节结束标记及其字段偏移/类型固定 | 任何不兼容修改都必须使用新的格式版本；旧文件必须仍可读取 |

旧文件回归：元数据出现之前写入的文件没有 `META` 区，第一个 `BLK1` 从偏移 32 开始，校验方式与之前完全一致；不传 `metadata` 的 `SplgWriter` 仍生成字节完全一致的旧版布局。

## 2. 统计 CSV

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
- 每写一行立即 `flush()`；按设计以一秒为间隔写入一行，因此崩溃数据损失可控。
- 行结束符由 `BufferedWriter.newLine()` 决定（在 Android/Linux 上为 `\n`）。

在 Android 写入端，逐秒行的计算（峰值搜索、底噪扫描与 `StatsCsvWriter` 写行 + flush）在专用守护线程 `segment-csv-writer` 上执行。采集线程只快照电平并入队行任务；64 行队列满时丢弃新行（计入 `droppedCsvRows`）而不拖慢采集，写行或关闭失败计入 `failedCsvRows`，后续行继续处理。分段轮转与 `close()` 会等待队列中的行和 CSV 关闭，因此缺行可能表示工作线程落后；时间戳仍取自采集时的采样。

### 2.1 Android 写入端的行语义

| 字段 | 取样方式 |
| --- | --- |
| `timestamp_ms` | 写行时的系统日历时间减去本段起点，单位 ms。调度使用单调时钟。第一帧满足条件时可能不足 1000 ms 就写出首行。 |
| `rms_dbfs`、`peak_dbfs` | 从上次电平快照或重置后累计的滤波后时域样本。结尾未满一个周期的部分不一定生成一行。 |
| `noise_floor_dbfs`、`peak_hz`、`peak_db` | 取一个满足条件的分析帧，包含已启用的频谱平均与校正。标称搜索范围从 40 Hz 至奈奎斯特频率。无峰时末两列为 `0.00,-160.00`，该值表示未检出峰，不能解释为直流测量。 |

[AnalysisSession](../../app/src/main/kotlin/dev/spectralog/app/AnalysisSession.kt) 在普通录制时使用选定分析器。仅录制时只在到达写行时间且样本足够时执行一次 FFT。因此八帧滑动平均覆盖约每秒更新一次的八帧，与普通模式下连续八个跳步的时间尺度不同。触发录制不写此 CSV。扩展统计另行分析文件。

例如前两行可能出现在 86 和 1094 ms。两帧之间持续 100 ms 的突发声可能提高第二行的时域峰值，却不影响其频谱峰值。不要擅自补行或按行数计算时长。当前分段轮转会先把跨界跳步写入即将关闭的 SPLG，重置统计后才累加该跳步电平。在 [C2](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/TODO.md) 完成前，应避免在分段边界按样本精确关联两者。时长按已验证的 PCM 帧数除以采样率计算。

### 2.2 互操作检查

- 每个压缩块独立使用 [RFC 1950 的 zlib 封装](https://www.rfc-editor.org/rfc/rfc1950)，内部为 [RFC 1951 的 DEFLATE](https://www.rfc-editor.org/rfc/rfc1951)。分别检查存储载荷的 CRC 和流内的 Adler-32。按声明的 PCM 字节数限制输出，严格验证时拒绝多余压缩输入。
- 读取 [WAVE](https://www.loc.gov/preservation/digital/formats/fdd/fdd000001.shtml) 时按块及其填充遍历，避免假定固定 44 字节文件头。导出前后核对样本数与采样率。48 kHz 单声道 PCM16 的 60 s 音频对应 2,880,000 帧、5,760,000 字节，不含容器开销。
- 保留受损原件，报告有效前缀长度、已知的首个失败偏移和结束标记状态。前缀可播放不能证明文件完整。核心层提供校验及修复接口，不代表“文件”界面提供修复按钮。

### 2.3 扩展统计 CSV

`ExtendedStatsCsv.write(file, out, options)` 与 `analyze(file, options)` 为既有 SPLG 录音生成单行、带版本的汇总。应用仅在用户于“文件”中明确导出且启用扩展统计设置时写出该文件；实时采集仍写入上文中不变的六列每秒 CSV。

- 表头固定（UTF-8、`Locale.US`、`\n`）：

  ```
  schema_version,leq_dbfs,l10_dbfs,l50_dbfs,l90_dbfs,crest_db,psd_noise_floor_dbfs_hz,noise_floor_p10_dbfs,noise_floor_p20_dbfs,noise_floor_median_dbfs,noise_floor_p90_dbfs,noise_floor_mad_db,peak_confidence,harmonicity_score
  ```

- 仅写一行表头与一行数据。`schema_version` 为 `1`；数值保留两位小数，不适用时留空。
- 分析前先用 `SplgFormat.verify` 校验输入；损坏或不支持的文件会抛出异常，不产生部分汇总。
- `Options(fftSize = 4096, window = VON_HANN, subtractDc = true, minHz = 40f, maxHz = null, hopFrames = fftSize / 2, micCorrection = null)` 控制 FFT 分析；采样率取自文件头。应用会传入当前的 FFT 大小、窗函数与去直流设置。当提供并启用麦克风校正曲线时，它只应用于每个分析帧的 FFT 相关 PSD、稳健底噪与峰值列；整体/百分位电平、峰值因子与谐波度不变。
- `leq_dbfs` 为全部样本的 RMS 电平；`l10_dbfs` / `l50_dbfs` / `l90_dbfs` 为不重叠 1000 ms RMS 窗口的百分位（包含末尾不足一秒的窗口）；`crest_db` 为峰值减 RMS。Lp 使用升序排序索引 `floor((n - 1) * (1 - p / 100))`。
- `psd_noise_floor_dbfs_hz` 为适用帧 PSD 估计的中位数。稳健底噪列为各分析帧的第 10/20/50/90 百分位与 MAD 统计的中位数。
- `peak_confidence` 为各分析帧中最强峰（dB 最高）的置信度。`harmonicity_score` 为受限制的分析帧样本（首帧及其后每第 10 帧）中音高状态为 `OK` 的 `PitchDetector` 置信度中位数；没有符合条件的帧时留空。
- 没有可分析的完整 FFT 帧时，FFT 相关字段留空。该文件是单行汇总，不是第二份每秒日志。

## 3. WAV / RF64

`WavCodec` 处理 RIFF WAVE 与 RF64（`RF64` + `ds64` 块）容器，所有字段按 RIFF 约定为小端序。

### 3.1 解析（`info` / `parse`）

- 文件必须以 `"RIFF"` 或 `"RF64"` 开头，偏移 8 处为 `"WAVE"`；`RF64` 会标记 `rf64 = true`。
- 依次遍历 chunk（`id[4] + size u32`，奇数长度 chunk 后有一个填充字节）：
  - `fmt `：至少 16 字节，读取 `formatTag`、`channels`、`sampleRate`、`byteRate`（忽略）、`blockAlign`（忽略）、`bitsPerSample`；`WAVE_FORMAT_EXTENSIBLE`（`formatTag == 0xFFFE`）要求 fmt chunk 至少 40 字节，并校验偏移 24 处的完整 16 字节 SubFormat GUID。只接受 PCM 与 IEEE float 的 GUID，其他 GUID 抛出异常，不能只凭 tag 误接受。
  - `ds64`：至少 24 字节时读取 `riffSize`（忽略）与 `dataSize`（作为 RF64 的 data 大小）；若存在 `tableLength`，只跳过其后尚未读取的表项，不再多跳已读入的 chunk 内容。
  - `data`：记录数据起始偏移与大小。对 `RF64` 且 chunk size 为 `0xFFFFFFFF` 时使用 `ds64` 的 `dataSize`；其他情况若 size 为 `0xFFFFFFFF` 则取文件剩余长度。非严格解析把最终大小截断到文件实际剩余字节数，并在发生截断时设置 `WavInfo.truncated`；`parse(..., strict = true)` / `info(..., strict = true)` 则抛出 `WAV data chunk declares X bytes but only Y bytes are available`。遇到 `data` 即停止遍历（忽略其后的 chunk）。
  - 其他 chunk：跳过（含奇数填充）。
- 可接受的范围：
  - `formatTag` 为 `1`（PCM）或 `3`（IEEE float）；
  - `channels` ∈ 1–8；`sampleRate > 0`；`bitsPerSample` ∈ 8..32 且为 8 的倍数；
  - IEEE float 只支持 32 位（`bitsPerSample == 32`）。
- 其余编码（A-law、μ-law、ADPCM 等）、缺失 `fmt `/`data`、或 float 非 32 位都会抛出 `IllegalArgumentException` / `require` 失败。
- `WavInfo` 提供 `blockAlign = channels * ceil(bits/8)`、`frames = dataSize / blockAlign`、`dataOffset`、`dataSize`、`rf64` 与 `truncated`。

### 3.2 导入（`WavCodec.import(wavFile, outSplg, codec = PCM16_RAW, onProgress, metadata = null)`）

- 生成新的 SPLG v1 文件，采样率沿用 WAV 的 `sampleRate`，写入器使用默认 `blockFrames = 4096`、单声道、16 位。
- 传入 `metadata` 时写入可选的 SPLG 元数据区（见上文）；应用会记录 `audio_source = "wav"`，并在 `source` 中记录原容器的声道数、位深、采样率、RF64 状态与混音方式。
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

### 3.3 导出（`WavCodec.export(splgFile, out, onProgress, listInfo)`）

- 仅支持**单声道** SPLG（文件头 `channels == 1`），否则 `require` 失败。
- 总帧数取自 `SplgReader.countFrames`（会走 `END1` 快速路径或回退扫描），`dataBytes = frames * 2`。
- 当 `dataBytes > 0xFFFFFFFF`（超过 4 GiB）或 `36 + listChunk.size + dataBytes` 超过 `0xFFFFFFFF`时输出 RF64，否则输出普通 RIFF WAV；样本始终是**小端 PCM16**，数据按 SPLG 块顺序流式写出。
- 普通 RIFF 头（44 字节）：`"RIFF"`、`riffSize = 36 + dataBytes`（u32）、`"WAVE"`、`"fmt "`（size 16，PCM=1，声道数 1，采样率，`byteRate = sampleRate * 2`，`blockAlign = 2`，bits = 16）、`"data"`、`dataBytes`（u32）。
- RF64 头（80 字节）：`"RF64"`、`0xFFFFFFFF`、`"WAVE"`、`"ds64"`（size 28，`riffSize = 72 + dataBytes`、`dataSize = dataBytes`、`sampleCount = frames`、`tableLength = 0`）、与上面相同的 16 字节 `fmt ` 块、`"data"`、`0xFFFFFFFF`。
- 传入 `WavCodec.ListInfo(software, comment, date)` 时，在 `fmt ` 与 `data` 之间写入 `LIST/INFO` 块，非空的 `ISFT`、`ICMT`、`ICRD` 按 UTF-8 写入并零填充到偶数长度；RIFF/RF64 大小字段包含该 list 块。`listInfo = null` 时保持旧版头字节与 PCM 数据不变。
- 返回的流不会自动关闭（调用方负责关闭）；`onProgress(已写出帧数, 总帧数)` 在每个 SPLG 块写出后回调。

## 4. 会话归档（ZIP）

`SessionArchive.write(request, out)` 在写出任何字节前先用 `SplgFormat.verify` 校验 SPLG 文件，然后生成确定性的本地 ZIP 流（不会关闭 `out`，并返回每个条目的位置）。条目顺序固定：`<stem>.splg`；可选的 `<stem>.csv`；可选的 `<stem>-extended.csv`；`<stem>-report.md`；随后是可选 `screenshots/<safe-name>` 条目（最多 64 个文件，每个 64 MiB，总计 256 MiB）。CSV 原样流式写入。Markdown 报告包含 SPLG 校验摘要、元数据、文件清单，以及归档为本地生成且不访问网络的说明。条目名会缩减为安全的基名，标题会做 Markdown 转义。ZIP 时间戳固定为 1980-01-01（由传入的本地零点时刻换算），deflate 输出不含实际时钟数据。无效请求会在产生任何输出前失败。应用在“文件”页的 SPLG 导出对话框中提供此功能，打包同目录同名的 `.csv` 与 `-extended.csv` 伴随文件，并可通过系统选择器附加最多 64 张本地图片；所选图片会复制到临时缓存目录用于打包。

## 5. 其他

- 频谱帧、显示映射、峰值、电平统计都是内存中的数据结构，不落盘；详见 [ARCHITECTURE.md](ARCHITECTURE.md)。
- D1 已调研把 Opus / FLAC 用作 SPLG 编码（仅桌面基准，见 [TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/TODO.md)）；两者均**尚未实现**。SPLG v1 仍只支持 `PCM16_RAW` 与 `PCM16_DEFLATE`，未预留任何编码编号或版本槽位。Opus 不适合精确 PCM 分析归档；无损 FLAC 暂缓，待真实录音节省率、真机测量、包体预算与迁移条件满足后再考虑。任何有损选项都必须作为单独、明确标注的导出/分享功能，而不能用作 SPLG 编码。
