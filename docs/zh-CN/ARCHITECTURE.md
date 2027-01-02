# SpectraLog 架构说明

简体中文 | [English](../ARCHITECTURE.md)

[数据流](#1-运行边界) · [模块](#2-模块划分) · [验证](#6-测试与验证策略) · [限制](#7-已知限制与未决事项)

> 本文档描述 SpectraLog 的模块划分、核心 DSP 管线与应用层结构。  
> **状态说明**：`:core` 模块已实现，397 个 JUnit 4 单元测试（`:core:test`）通过；`:app:testDebugUnitTest`（1196 个应用测试，109 个套件）、`:app:assembleDebug`、`:app:lintDebug`（0 errors）、`:app:assembleRelease` 与 `:app:signReleaseV31V32` 当前均在本地通过。调试 APK 已在模拟器上验证采集、回放、导入、响度/真峰值、频谱平均、示波器、首次启动手势引导、LeakCanary 与 Android 13+ 应用内语言选择；API 37.2 的 release 构建会注册前台内存预算。签名的 v1.4.4 release APK 已在本地与 GitHub 上验证（包名 `dev.spectralog`、版本 1.4.4、versionCode 104040、APK Signature Scheme v2/v3/v3.1/v3.2；SHA-256 `FC382C0AD303478389FECB8EAB4522EAC0FBFE967282DABADAF9924C6C1E4002`）。v1.4.4 已于 2026-12-25 发布（签名的 universal APK，963,440 字节，`LICENSE` 与 `NOTICE` 已随应用打包）。GitHub Actions 的 “Test core” 任务（run 51777340321）与 `v1.4.4` 标签的 release 任务（run 51777367603）均已成功；CI 不发布调试 APK。随后一次 API 37.2 模拟器验证覆盖了调音器模式、触发阈值预检、硬件能力检查（仅模拟器分类）、SAF 选择器流程、上下文次级监看控件（长按复制读数、仅选区显示的频段功率、触发启用时显示的预检悬浮控件、设置中的实时显示与基线入口）、紧凑 Files 操作按钮、调音器指针仪表与小提琴目标以及 API 30+ 全屏黑屏；应用内语言选择器、校准向导（含引导式频响测量）、简单/专业设置布局、监听 HUD/录制控件/暂停监听、紧凑标题栏与悬浮统计窗、输入路由/逻辑声道选择、更新后的自动 dB 范围统计、通用调音器预设/参考音播放/可选读数置信度、主界面快捷调参与视图保留、组合式首次引导及下方列出的其余功能（含瀑布图两侧细线渲染、1.7.4 声学分析工具、按网格暂存的瀑布历史、最大保持的网格归属、录音控件间的自动范围保留、窄主机统计窗与峰值标签引线）尚未在设备上手动验证。调音器居中音准指针（缺少 987.77 Hz 信号源）、API 26–29 旧版沉浸路径、TalkBack 指针朗读与调音器翻译字符串也仍待验证。尚未实现或尚未验证的工作以明确清单记录在 [TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/TODO.md)。

## 1. 运行边界

可从 [AnalysisSession](../../app/src/main/kotlin/dev/spectralog/app/AnalysisSession.kt) 的 `runCapture` 或 `runReplay` 追踪数据。下表描述数据依赖，同一工作线程上的实际调用顺序执行。

| 边界 | 输入与消费者 | 修改约束 |
| --- | --- | --- |
| 采集 | 单声道 PCM16 → 触发门控、SPLG 写入器 | 原始样本独立于可变分析缓冲区。跳步归属按实际接收它的分段写入器确定。 |
| 计量 | 未滤波浮点样本 → 响度、真峰值、可选计权与当前音高输入 | 在原地滤波前消费。|
| 分析 | 滤波后浮点样本 → 示波器、电平累计器、FFT 缓冲区或频带滤波器组 | 仅 FFT 分支加窗与去直流。功率平均后再做频率响应校正。区分 CSV 累计电平与单帧频谱字段。 |
| 显示 | 待交付的最新帧 → 主线程 → 频谱和瀑布历史 → Canvas 或 GL | 未交付的帧可能被覆盖。观察者仍可能读取已发布数组时禁止复用。仅凭缺帧无法判断 PCM 是否丢失。 |
| 离线 | 已保存的 PCM → 按当前设置回放，或独立计算扩展统计 | 文件头记录采集上下文。更换设置后结果可能变化，详见[格式约定](FORMAT.md)。 |

### 1.1 时钟、内存与生命周期

- 48 kHz、4096 点、请求间隔 100 ms 时，跳步上限为 4096 样本，即 85.33 ms。工作线程按**有效**跳步评估耗时，界面另按屏幕刷新周期评估。回放节奏、CSV 日历时间和 PCM 时长使用不同时间依据。
- [Waterfall](../../app/src/main/kotlin/dev/spectralog/app/Waterfall.kt) 的历史行载荷为 `12 × 512 × 512` 字节，即 3 MiB，另有对象、暂存区与纹理开销。开启示波器后，按每秒发布 40 次、每次复制 8192 个浮点数计算，仅数组载荷的分配速率约为 1.25 MiB/s。
- 停止、重启或切换输入时，先检查取消与旧线程退出，再检查监听器绑定和待交付数据。音高回调检查会话代次，频谱帧与状态通知需分别核查。避免在绘制回调执行存储操作，界面解绑时应保持正在进行的录音。
- Android 对[麦克风前台服务](https://developer.android.com/develop/background-work/services/fgs/service-types)有启动限制。权限、可见状态下启动和已有录制熄屏后持续运行需要分别验证。

## 2. 模块划分

仓库是一个 Gradle 多模块工程（`settings.gradle.kts` 中 `include(":app", ":core")`），只包含两个模块：

| 模块 | 类型 | 职责 |
| --- | --- | --- |
| `:core` | 纯 JVM Kotlin 库（`kotlin.jvm` 插件） | DSP（窗函数、FFT 引擎抽象、频谱分析、显示映射、峰值/底噪、电平统计、响度计量、分析滤波器、测试信号）、声学分析器（RT60、房间驻波、THD/THD+N、阶次分析）与文件格式（SPLG、WAV/RF64、统计 CSV）。不依赖 Android API，JVM target 17。 |
| `:app` | Android 应用（`com.android.application`，AGP 9.5.3 内置 Kotlin） | 原生平台 View 界面、`AudioRecord` 麦克风采集、熄屏采集前台服务、频谱/瀑布图/示波器渲染（OpenGL ES 2.0 + Canvas 回退）、SAF 导入导出、WAV/SPLG 回放与 MP3/M4A/AAC/FLAC 解码及解码缓存、响度显示、仅采集模式、黑屏遮罩、组合式首次引导（含手势示意）、应用内语言与内存预算、PFFFT JNI 桥接。包名 / applicationId 为 `dev.spectralog`。 |

`:app` 对 `:core` 只有单向依赖；`:core` 通过 `FftEngine` 接口与 `DisplayMap` 等纯函数为两个平台（JVM 测试与 Android 运行时）提供相同行为。

### 2.1 `:core` 源码布局

```
core/src/main/kotlin/dev/spectralog/core/
├── dsp/
│   ├── WindowFunction.kt      # 9 种窗函数 + 相干增益
│   ├── FftEngine.kt           # FftEngine 接口 + JTransformsFft
│   ├── SpectrumAnalyzer.kt    # SpectrumFrame + SpectrumAnalyzer
│   ├── SpectrumAverager.kt    # 滑动功率 / 指数频谱平均
│   ├── BandSpectrumAnalyzer.kt# 1/3 倍频程 + Constant-Q 频带分析器、频带中心
│   ├── DisplayMap.kt          # 频率/dB ↔ 屏幕坐标，列降采样
│   ├── PeakDetector.kt        # PeakDetector + SpectrumStatistics
│   ├── SpectralNoiseFloor.kt  # 按 ENBW 归一化的 PSD 底噪
│   ├── BandPowerIntegrator.kt # 按 ENBW 归一化的频带积分电平
│   ├── RobustNoiseFloor.kt    # 稳健底噪百分位与 MAD
│   ├── PitchDetector.kt       # YIN 单音音高、音名与音分
│   ├── AcousticWeighting.kt   # A/C/Z 计权、Leq 与百分位统计
│   ├── EnvelopeSpectrum.kt    # 基带调制谱、峰值与边带
│   ├── HarmonicFamilyDetector.kt # f0 候选与谐波族匹配
│   ├── PeakTracker.kt         # 时域峰值关联、漂移、峰宽/Q
│   ├── EventDetector.kt       # 阈值/谱通量/峰值因子/频带能量事件检测
│   ├── MicCorrection.kt       # CSV 麦克风修正曲线、插值与 SHA-256
│   ├── LevelStats.kt          # LevelSnapshot + LevelStats
│   ├── LoudnessMeter.kt       # LoudnessSnapshot + LoudnessMeter (BS.1770-4 + 真峰值)
│   ├── TruePeakDetector.kt    # 4 倍过采样真峰值检测器
│   └── SignalFilter.kt        # SignalFilter, BiquadFilter, FilterChain, FilterPreset
├── signal/
│   └── TestSignal.kt          # TestSignalGenerator
├── format/
    ├── SplgFormat.kt          # SplgFormat + SplgWriter + SplgReader
    ├── SplgMetadata.kt        # 可选版本化文件头元数据与书签
    ├── SplgAnalysisComparison.kt # 录制时与当前分析元数据的只读对比
    ├── SessionArchive.kt      # 确定性本地会话 ZIP 与 Markdown 报告
    ├── WavCodec.kt            # WAV/RF64 解析、导入、导出
    ├── StatsCsvWriter.kt      # 每秒统计 CSV
    └── ExtendedStatsCsv.kt    # 带版本的单行扩展统计 CSV
└── acoustics/
    ├── Rt60Analyzer.kt        # Schroeder RT60、EDT/T20/T30 倍频程
    ├── RoomModes.kt           # Welch 平均、20–300 Hz 驻波搜索
    ├── ThdAnalyzer.kt         # 平顶窗 THD/THD+N 与谐波幅度
    └── OrderAnalysis.kt       # 阶次电平、RPM 估计与阶次 CSV
```

测试位于 `core/src/test/kotlin/dev/spectralog/core/`（`dsp/SpectrumAnalyzerTest.kt`、`dsp/SpectrumAveragerTest.kt`、`dsp/BandSpectrumAnalyzerTest.kt`、`dsp/PeakConfidenceTest.kt`、`dsp/SpectralNoiseFloorTest.kt`、`dsp/BandPowerIntegratorTest.kt`、`dsp/RobustNoiseFloorTest.kt`、`dsp/PitchDetectorTest.kt`、`dsp/TunerPitchAnalyzerTest.kt`、`dsp/AcousticWeightingTest.kt`、`dsp/EnvelopeSpectrumTest.kt`、`dsp/HarmonicFamilyDetectorTest.kt`、`dsp/PeakTrackerTest.kt`、`dsp/PeakDriftTrialTest.kt`、`dsp/EventDetectorTest.kt`、`dsp/MicCorrectionTest.kt`、`dsp/LoudnessMeterTest.kt`、`dsp/TruePeakTest.kt`、`dsp/ScopeMathTest.kt`、`dsp/SignalFilterTest.kt`、`dsp/BaselineCompatibilityTest.kt`、`dsp/PartialSpectrumTest.kt`、`signal/SignalToneGeneratorTest.kt`、`signal/TestSignalSpectrumTest.kt`、`format/ContainerTest.kt`、`format/SplgStrictTest.kt`、`format/WavRobustTest.kt`、`format/SplgMetadataTest.kt`、`format/SplgAnalysisComparisonTest.kt`、`format/SessionArchiveTest.kt`、`format/ExtendedStatsCsvTest.kt`、`format/SplgWriterSyncTest.kt`、`acoustics/Rt60AnalyzerTest.kt`、`acoustics/RoomModesTest.kt`、`acoustics/ThdAnalyzerTest.kt`、`acoustics/OrderAnalysisTest.kt`），使用 JUnit 4。应用 JVM 测试位于 `app/src/test/kotlin/dev/spectralog/app/`（`BackNavigationTest.kt`、`HarmonicSelectionRulesTest.kt`、`SignalWindowSizingTest.kt`、`SpectrumHoldPolicyTest.kt`、`ScopeFormatTest.kt`、`SpectrumViewTransformTest.kt`、`SessionUiStateStoreTest.kt`、`WorkerStopWaiterTest.kt`、`AutoDbRangeTest.kt`、`GestureAxisLockTest.kt`、`TunerReadoutFormatterTest.kt`、`TunerToneTest.kt`、`ArchiveScreenshotNamesTest.kt`、`TriggeredCaptureGateTest.kt`、`SegmentRotationTest.kt`、`TunerModeStateTest.kt`、`PcmHopReaderTest.kt`、`BenchmarkTest.kt`、`ReplayPacingTest.kt`、`LiveDisplayCheckTest.kt`、`SessionReportingTest.kt`、`WaterfallAlignmentTest.kt`、`WaterfallPaletteTest.kt`、`OnboardingTest.kt`、`PerformanceActionTest.kt`、`ActiveFilePolicyTest.kt`、`AudioSourceIdentityTest.kt`、`StorageEstimateTest.kt`、`FileOperationsTest.kt`、`ReplayCacheTest.kt`、`PairedTrialTest.kt`、`CaptureMetadataTest.kt`、`IntegrityCheckTest.kt`、`RecoveryOperationsTest.kt`、`AccessibilityStepsTest.kt`、`FileListLoaderTest.kt`、`RecordOnlyAnalysisTest.kt`、`RecordOnlyDataEquivalenceTest.kt`、`ReadingCopyTest.kt`、`ReplayPauseTest.kt`、`BandPowerReadingTest.kt`、`ConfigSlotTest.kt`、`SafUrisTest.kt`、`TriggerPreviewTest.kt`、`CapabilityCheckTest.kt`、`CalibrationWizardTest.kt`、`FrequencyResponseWizardTest.kt`、`DisplayFrameCoalescerTest.kt`、`WaterfallCursorGeometryTest.kt`、`DisplayDefaultsTest.kt`、`TunerNeedleMathTest.kt`、`TunerTargetsTest.kt`、`AppLanguageTest.kt`、`AcousticCsvTest.kt`、`AcousticInputTest.kt`、`AcousticReadoutTest.kt`、`AutoRangeRestartPolicyTest.kt`、`WaterfallHistoryCacheTest.kt`）。

## 3. DSP 管线（`:core`，已实现）

算法细节见 [ALGORITHMS.md](ALGORITHMS.md)。

### 3.1 分析流程

```
归一化 PCM (FloatArray, [-1, 1])
        │
        ├─ FFT 模式：长度为 fftSize 的帧 ─► SpectrumAnalyzer.analyze(input, timestampMs)
        │     1. 逐点乘窗函数
        │     2. subtractDc = true 时减去加窗后的帧均值
        │     3. FftEngine.forwardInto(work, packed)  → 打包的实数 FFT 输出
        │     4. 幅度 → dBFS（底噪下限 floorDb = -140 dB）
        │
        └─ 1/3 倍频程 / Constant-Q：一个分析跳步 ─► BandSpectrumAnalyzer.analyze(hop)
               RBJ 带通滤波器组 → 各频带均方 → dBFS 频带电平
        │
        ▼
SpectrumFrame(sampleRate, fftSize, binsDb, timestampMs, binFrequenciesHz, analysisMode)
        │
        ├──► DisplayMap.dbForColumn / normalizedLevel → 频谱列、瀑布图列
        ├──► PeakDetector.findPeaks / refineFrequency / harmonicFrequencies
        └──► SpectrumStatistics.noiseFloorDb
```

### 3.2 `WindowFunction`

`core/src/main/kotlin/dev/spectralog/core/dsp/WindowFunction.kt` 中的枚举包含 9 种窗，系数对称、使用 `N-1` 作为分母（`x = 2π·index/(N-1)`）：

`VON_HANN`、`HAMMING`、`BLACKMAN`、`BLACKMAN_HARRIS`（4 项系数）、`FLAT_TOP`（5 项系数）、`RECTANGULAR`、`TRIANGULAR`、`WELCH`、`COSINE`。

- `create(size)`：生成窗系数数组。
- `coherentSum(size)`：窗系数之和，用于幅度校准中的相干增益补偿。
- `size <= 1` 时返回 1；越界索引返回 0。

### 3.3 `FftEngine` 与打包输出

`FftEngine` 定义 `val size: Int` 与 `fun forward(windowed: FloatArray): FloatArray`。

输出布局与 JTransforms `realForward` / PFFFT ordered real forward 一致：

| 数组位置 | 含义 |
| --- | --- |
| `out[0]` | DC（实数） |
| `out[1]` | Nyquist（实数） |
| `out[2k]`、`out[2k+1]` | bin `k` 的实部 / 虚部，`1 <= k < size/2` |

这样 JVM 引擎（`JTransformsFft`）与原生引擎（PFFFT，已在 `:app` 中实现）可以互换，无需额外重排。`JTransformsFft` 要求 `size` 为不小于 8 的 2 的幂，内部使用 `org.jtransforms.fft.FloatFFT_1D`，对输入副本做 `realForward`。

### 3.4 `SpectrumAnalyzer` 与 `SpectrumFrame`

- 构造参数：`sampleRate`、`fftSize`、`window = VON_HANN`、`subtractDc = true`、`floorDb = -140f`、可选 `fftEngine`（传入 null 时使用 `JTransformsFft(fftSize)`）。
- 输入必须是长度等于 `fftSize` 的归一化样本（`[-1, 1]`）。
- 幅度校准：每 bin 幅度为 `|X[k]| / Σw[n]`，内部 bin 乘 2；DC 与 Nyquist 不乘 2。**远离直流和奈奎斯特频率的整频点孤立满幅正弦读数约为 0 dBFS**。
- 输出 `SpectrumFrame.binsDb` 长度为 `fftSize/2 + 1`，索引即 bin；`binWidthHz = sampleRate / fftSize`；`binForFrequency` / `dbAtFrequency` 提供按频率查询。
- **非均匀频带帧**（`analysisMode = THIRD_OCTAVE` 或 `CQT`）的 `fftSize = 0`，并携带与 `binsDb` 等长的递增 `binFrequenciesHz` 数组；`binWidthHz` 返回 0，`binForFrequency` 查找最近的频带中心，`frequencyOfBin` 返回中心频率，`binsForRange` 选择请求范围内的中心。均匀 FFT 帧保持原有 bin 映射。`DisplayMap.dbForColumn`、`PeakDetector` 与 `SpectrumStatistics` 使用这些辅助方法，因此同一套渲染/峰值逻辑同时适用两种帧；频带帧跳过抛物线峰值细化并直接返回频带中心。
- 由于幅度低于底噪下限时会被钳位，`binsDb` 中的值不会低于 `floorDb`。

### 3.5 `DisplayMap`

屏幕坐标约定：`x` 从 0（左）到 1（右），`y` 从 0（上）到 1（下）。

- 默认 `logScale = true`、`minHz = 20`、`maxHz = 24000`、`topDb = 0`、`bottomDb = -120`。
- 应用通过 `SpectrumRangePolicy.maxHz(analysisMode, sampleRate)` 覆盖 `maxHz`：FFT 跟随奈奎斯特（`fs/2`），48 kHz 到 24 kHz、96 kHz 到 48 kHz；频带模式保持 `min(24 kHz, fs/2)`。`SpectrumGridCache` 增补到 96 kHz 的网格项以支持 96 kHz 坐标轴。
- 对数轴：`f = minHz * (maxHz/minHz)^x`；线性轴：`f = minHz + (maxHz-minHz)*x`。
- dB 轴：`y = (topDb - db)/(topDb - bottomDb)`，反向为 `yToDb`。
- `dbForColumn(frame, column, columns)`：把第 `column` 列的屏幕区间映射为频率区间，取覆盖 bin 的**最大** dB 值（降采样，避免窄峰丢失）；`normalizedLevel` 再把该值归一化到 0..1，用于瀑布图着色。

### 3.6 峰值与底噪

- `PeakDetector.findPeaks`：在 `[minHz, maxHz]` 内寻找同时满足 `v > db[b-1]` 与 `v >= db[b+1]`、且不低于 `minDb`（默认整帧最小值）的局部峰，按 dB 降序，最多 `maxPeaks = 8` 个。
- `refineFrequency`：对峰值 bin 使用相邻三 bin 的对数幅度（dB）做抛物线插值，偏移量限制在 ±0.5 bin。
- `harmonicFrequencies`：由基频生成 2×…N× 谐波频率，最多 `maxCount = 8` 个且不超过 `maxHz`。
- `SpectrumStatistics.noiseFloorDb`：取 `[minHz（默认 40 Hz）, maxHz（默认 Nyquist）]` 内各 bin 的 20 百分位。

这些对象不持有 Android 依赖，界面层若需要平滑/保持（peak hold）等显示策略，应在应用层实现；分析仪级的帧平均由 `SpectrumAverager`（§3.12）完成。

### 3.7 `LevelStats`

- 累计平方和、绝对值峰值与样本计数，`addNormalized` 接收 `[-1, 1]` 的 float，`addPcm16` 接收 16 位 PCM（除以 32768）。
- `takeSnapshot(reset = true)` 返回 `LevelSnapshot(rmsDb, peakDb, sampleCount)`；RMS 为 `20·log10(sqrt(mean(v²)))`，峰值同样转换为 dBFS，零值/极低值钳位到 -160 dB。
- 设计为每秒调用一次 `takeSnapshot()` 并把结果写入统计 CSV。

### 3.8 `TestSignalGenerator`

确定性测试信号：基频（默认 1000 Hz）幅度 0.25 的正弦，叠加极小的 2/3 次谐波与 xorshift 噪声（约 -84 dB/样本，按源码常量）。用于无真实麦克风的测试与演示。

### 3.9 `LoudnessMeter`

- 对 1–8 声道归一化样本计算 ITU-R BS.1770-4 响度：`LoudnessMeter(sampleRate, channelWeights)` 为每个声道接收一个非负有限权重（默认单声道 `[1.0]`；立体声 `[1.0, 1.0]`；5.1 常用 `[1.0, 1.0, 1.0, 0.0, 1.41, 1.41]`）。K 加权 = 每声道的高架滤波器（f0 ≈ 1681.97 Hz，+4.0 dB，Q ≈ 0.707）后接 RLB 高通（f0 ≈ 38.14 Hz，Q ≈ 0.500），系数按实际采样率用 atan 形式计算。
- `add(samples, count)` 仅接受单声道输入；`addInterleaved(samples, frames)` 接受交错多声道帧（声道顺序与 `channelWeights` 一致）。
- 100 ms 跳步（`hopSamples = sampleRate / 10`，至少为 1）；瞬时（momentary）= 4 个跳步（400 ms），短时（short-term）= 30 个跳步（3 s），保存在 30 跳步的环形缓冲中。
- 整体响度由 100 ms K 加权均方块（与 400 ms 块 75 % 重叠）经 0.05 LU 直方图计算：先应用绝对 -70 LUFS 门限，再应用相对 -10 LU 门限；`LUFS = -0.691 + 10·log10(meanSquare)`。
- 同一窗口也在未加权输入上累计，供 RMS 模式使用（`rmsIntegratedDb`、`rmsMomentaryDb`、`rmsShortTermDb`）；原始 RMS 的分母计入所有声道。`LoudnessSnapshot` 同时携带加权响度、未加权 RMS 值与 `truePeakDb`。
- 真峰值由 `TruePeakDetector`（internal）逐声道跟踪：通过固定的 48 抽头加窗 sinc 滤波器（每相位 12 抽头，Kaiser β = 8.6）做 4 倍过采样，并计及原始样本幅度。快照保留自上次复位以来各声道的最大值，没有样本或峰值为零时返回 NaN。
- K 加权在 1 kHz 附近设计为约 0 dB，因此满幅度 1 kHz 单声道正弦读数约为 0 LUFS、约 0 dBFS RMS。响度计计量输入给它的信号；应用向它提供分析滤波器之前的未滤波单声道输入。

### 3.10 `SignalFilter` / `FilterPreset`

- `SignalFilter` 接口：`process(x: Float): Float`、`process(buffer: FloatArray, offset: Int = 0, length: Int = buffer.size)`、`reset()`。
- `BiquadFilter` 实现低通、高通、带通与陷波（转置直接 II 型），频率与 Q 可配置（Q 默认 0.70710678）。
- `FilterChain` 依次执行一组滤波器；`FilterPreset.create(sampleRate)` 构建所选滤波器链，截止频率钳位到 Nyquist 以下（`sampleRate * 0.49f`）。
- 滤波器仅作用于分析路径（FFT、电平统计、示波器）；响度、真峰值与写入 SPLG 采集的 PCM 使用未滤波输入。

### 3.11 频带分析模式（1/3 倍频程与 Constant-Q）

- `BandSpectrumAnalyzer`（`core/src/main/kotlin/dev/spectralog/core/dsp/BandSpectrumAnalyzer.kt`）是流式频带分析器：每个频带运行一个 RBJ 带通 `BiquadFilter`（带通，中心频率 `f`，品质因数 `Q`），在一个跳步内累加输出平方，再用 `alpha = 1 − exp(−hopSeconds / max(0.02, Q/(π f)))` 平滑平均功率（首个跳步直接以平均功率初始化），最后按 `20·log10(sqrt(2·power))` 转为 dBFS 并钳位到 `floorDb`。正好位于频带中心的满幅度正弦读 0 dBFS。
- **1/3 倍频程**（`ThirdOctave`）：20 Hz–20 kHz 的 31 个 IEC 风格标称中心（`NOMINAL_CENTERS_HZ`），由 `centerFrequencies(sampleRate)` 限制在 `min(20000 Hz, 0.45·sampleRate)` 以内；`Q = 1/(2^(1/6) − 2^(−1/6))` ≈ 4.32。这些中心与 Q 由 IEC 61260-1 固定，不可由用户调整。48 kHz 默认有 31 个频带，覆盖 20 Hz–20 kHz。
- **Constant-Q**（`ConstantQ`）：从 20 Hz 起每倍频程 12、24 或 48 个几何间隔频带（`SUPPORTED_BINS_PER_OCTAVE`；默认 24），`Q = 1/(2^(1/BPO) − 1)`（≈ 16.8、34.1 或 68.8）；48 kHz 默认 24 BPO 时在 `0.45·sampleRate` 以下共有 240 个频带。低频分辨率更细。专家设置提供每倍频程频点数与 **A4 基准频率 (Hz)**（400–480，默认 440），后者仅移动 CQT 音名轴标签，不改变频带中心或电平。
- 频带帧使用 `fftSize = 0` 与 `binFrequenciesHz = centres`；FFT 大小、窗函数与去直流不适用于它们，但变换间隔（跳步）、可选输入滤波、峰值检测、显示映射与瀑布图仍然适用。`SettingsAvailability.appliesToMode` 隐藏模式专属控件：FFT 大小、窗函数与去直流只在 FFT 模式出现，Constant-Q 的 BPO（`CQT_BINS_PER_OCTAVE`）与 A4 基准（`CQT_A4_REFERENCE`）设置只在 Constant-Q 模式出现。仅采集模式下工作线程仍用 FFT 路径生成每秒 CSV 行。改变 `AnalysisConfig.analysisMode` 会重启当前采集。

### 3.12 `SpectrumAverager`

- `SpectrumAveraging` 包含 `NONE`、`POWER_AVERAGE` 与 `EXPONENTIAL`；`SpectrumAverager(mode, frames = 8, timeConstantMs = 500f)` 在线性功率域变换 `SpectrumFrame` 并转换回 dBFS。元数据（采样率、FFT 大小、时间戳、非均匀频率、分析模式）保持不变。
- `POWER_AVERAGE` 对最近 `frames` 帧保留滑动算术平均（应用中可选 2–32 帧）。`EXPONENTIAL` 使用基于时间的指数移动平均，`alpha = 1 − exp(−dt / timeConstantMs)`，并从第一帧重新开始。`NONE`（以及 `POWER_AVERAGE` 且仅一帧）返回原始帧；bin 数量变化时状态复位。功率在转换为 dB 前钳位到 1e-30。

## 4. 格式层（`:core`，已实现）

字段级定义见 [FORMAT.md](FORMAT.md)，这里只列 API 与职责：

| 类型 | 职责 |
| --- | --- |
| `SplgFormat` | 常量（`VERSION=1`、`HEADER_SIZE=32`、`BLOCK_HEADER_SIZE=24`、`MAX_PAYLOAD_BYTES=16 MiB`、`FLAG_PAYLOAD_RAW=1`）、`Codec` 枚举、`Header`、头部编解码与 CRC 校验。 |
| `SplgWriter` | 先写出 32 字节头；把 PCM 攒满 `blockFrames`（默认 4096）后写块。周期性 `fsync` 由第一次写块时启动的守护同步线程执行（每 `syncIntervalMs` 醒来一次，默认 1000 ms，仅当有新块时才同步）；`close()` 停止该线程、写出 12 字节 `END1` 尾标记并做最后一次 `fsync`。默认单声道 16 位，采样率任意正数。 |
| `SplgReader` | 校验文件头，逐块读取并验证 CRC / 解压 / 帧数；遇到截断或损坏的尾部时停止，并把原因写入 `error` 属性。 |
| `WavCodec` | `info/parse` 解析 WAV/RF64；`export(splgFile, out, onProgress)` 流式导出 PCM16 WAV，数据或 RIFF 长度超出无符号 32 位时（如超过 4 GiB）用 RF64；`import(wavFile, outSplg, codec, onProgress)` 把 WAV 转成单声道 PCM16 SPLG。 |
| `StatsCsvWriter` | 写表头与逐秒统计行，每行 flush。类与 `write` 为 `open`，便于测试替换慢速或失败存储。 |
| `ExtendedStatsCsv` | `analyze(file, options)` 严格校验 SPLG 并计算 Leq/Lp/峰值因数、PSD/稳健底噪与峰值/谐波性统计；`write(file, out, options)` 输出文件页显式导出使用的带版本单行 CSV。 |
| `SessionArchive` | `write(request, out)` 校验 SPLG 后写出确定性本地 ZIP，包含 SPLG、可选实时/扩展 CSV、Markdown 报告与有界可选截图；不访问网络。 |
| `SplgAnalysisComparison` | `compare(recorded, current)` 供文件对话框比较录制时与当前分析字段，省略不适用字段并保留未知值；只读。 |

## 5. 应用层结构（`:app`）

> 下面按当前开发树中 `app/src` 的实现描述应用层。应用层已有清单、资源（含英语及 9 种翻译的 `values-*` 字符串资源）、应用内语言元数据与界面实现；`:app:assembleDebug` 与 `:app:testDebugUnitTest` 通过，调试 APK 已在模拟器上验证可用，签名的 universal release APK 已作为 v1.4.4 发布。

### 5.1 音频采集与前台服务

- 采集源：`AudioRecord`（麦克风，PCM 16 位，`READ_BLOCKING`），在独立线程读取到分析管线。`AudioSourceResolver` 先尝试配置的预设，仅在初始化或打开/检查失败时回退到 `DEFAULT`；`start()` 失败是最终结果。`CaptureSourceIdentity.Device` 记录请求与实际初始化的预设，`AnalysisSession` 据此生成状态行（`Preset: <label>`）和 SPLG `audio_source` 元数据；预设只是请求，不代表物理麦克风身份或已施加的处理。`CaptureInputResolver` 按配置的音源预设、逻辑声道（`MONO`、`LEFT` 或 `RIGHT`）与输入路由生成有序尝试列表：先在当前预设内尝试请求的声道与路由，再退回单声道与系统路由，最后才回退 `DEFAULT`；只有初始化或检查失败会继续尝试，`start()` 失败是最终结果。`InputSelection` 列出平台报告的输入路由（非零 `AudioDeviceInfo` id），仅当所选路由或任一报告的路由支持立体声采集时才提供 Left/Right；不支持的偏好回退到单声道与系统默认。路由通过 `AudioRecord.setPreferredDevice` 请求，并用 `getRoutedDevice` 观察实际路由；采集身份记录请求与实际初始化的预设、路由和声道，以及回退和确认状态。Android 不向应用逐只提供内置物理麦克风，也不公开立体声声道与物理麦克风的映射，因此 Left/Right 选择由 `StereoChannelReader` 解交错送入单声道分析路径的逻辑立体声声道。
- 熄屏/后台采集由**前台服务** `CaptureService` 承载（带常驻通知），避免应用退到后台后被系统挂起；通知渠道与权限（`RECORD_AUDIO`、Android 13+ 的 `POST_NOTIFICATIONS` 等）由应用层处理。
- 若设备不支持目标采样率或采集失败，`AnalysisSession` 会把状态切到 `ERROR` 并上报错误信息。

### 5.2 分析管线与回放

- 实时路径：未滤波输入 → `LoudnessMeter`（响度、RMS、真峰值）→ 采集落盘；另一路先做可选分析滤波，再更新 `LevelStats` 与环形缓冲区 → `SpectrumAnalyzer.analyze` / `BandSpectrumAnalyzer.analyze` → 可选 `SpectrumAverager` → 可选频响校正 → `SpectrumFrame` → 界面频谱与瀑布图、峰值检测和到期的 CSV 行（`StatsCsvWriter`）。当 `analysisMode` 为 `THIRD_OCTAVE` 或 `CQT` 时，滤波后的跳步交给 `BandSpectrumAnalyzer`；仅采集且保存 CSV 时仍用 FFT 路径并把稀疏帧送入平均器；仅保存 SPLG 的仅采集模式不做频谱分析。
- 可选的 `FilterPreset` 链（`SignalFilter`）仅作用于分析路径（FFT、电平统计、示波器）；响度、真峰值与 SPLG 采集使用未滤波输入。
- 工作线程通过最新帧槽（`AtomicReference`）向界面发布帧；`AnalysisSession.Listener` 提供 `onFrame(frame, level, sequence)`、`onWaveform(samples)`、`onLoudness(loudness)`、`onPitch(pitch)`、`onLevel(level)`、`onPerformance(performance)` 与 `onStatus(state, message)`；仅在启用波形投递（`setWaveformEnabled`）时才发送示波器波形样本。
- **调音器模式**（`AnalysisConfig.tunerMode`，与 `showTuner` 分开持久化）：`startCapture` 将工作线程分派到 `runTunerCapture`，而非 `runCapture`。该路径只使用 `TunerPitchAnalyzer`：截止频率为分析率 0.4 倍的 4 阶 Butterworth 低通滤波、抽取到 8–16 kHz（因子 `round(inputRate / 12000)`）、至少 2048 样本的滑动窗口（`max(2048, PitchDetector.minimumFrameSize(outputRate))`）、125 ms 检测周期（`stride = outputRate * 125 / 1000`）和 0.5 置信度阈值。结果通过同一个 `onPitch` 槽发布，`onLevel` 每 100 ms 发布一次；不产生 FFT 帧、瀑布图、`SpectrumAverager`、滤波链、响度、SPLG 采集或 CSV，并强制关闭录制。`tunerMode` 开启时隐藏常规分析界面，显示可滚动的调音器面板：指针仪表（`TunerNeedleView`）、音名/目标/频率/音分/清晰度/电平读数、预设选择器（Chromatic、吉他、贝斯、尤克里里、小提琴、中提琴、大提琴）、乐器预设的 Auto/手动目标行、参考音播放/停止按钮和退出控件（调音器采集激活时隐藏开始录制）。`TunerNeedleMath` 将 ±50 音分映射到仪表，并提供 ±5 音分的居中容差与偏低/偏高/中性方向；低置信度和不适用结果保持中性，永不判定为准音。`TunerTargets` 定义 Chromatic 以及吉他、贝斯、尤克里里、小提琴、中提琴、大提琴预设与空弦目标，提供自动最近目标/手动选择与参考音目标解析；`tunerPreset`/`tunerTarget` 单独持久化在 `AppPrefs`，并迁移旧 `tunerInstrument`/`tunerViolinString` 值。`TunerToneGenerator` 生成相位连续的 48 kHz PCM16 参考正弦波，`TunerTonePlayer` 通过 `AudioTrack` 播放并提供淡出与同步启停；切换目标/预设、暂停、切后台、隐藏面板或销毁 Activity 时停止。`tunerReadoutConfidence` 关闭时，`PitchDetector.detect(..., computeConfidence=false)` 跳过置信度 FFT 计算并返回 `PitchStatus.ESTIMATE`（confidence 为 0，频率估计不变）；调音器模式始终计算置信度，频谱读数使用默认关闭的 `tunerReadoutConfidence` 与 `TunerReadoutFormatter.format(pitch, showConfidence)`。`TunerModeState.visibility` 推导面板/频谱/瀑布图/示波器/读数/页脚/常规控件的可见性；指针与状态文本带无障碍描述（设备 TalkBack 指针朗读仍待验证）。
- **仅采集模式**：启用 `AnalysisConfig.recordOnly` 且正在采集时，工作线程跳过逐跳 FFT、响度、波形与界面发布。启用 CSV 时，`RecordOnlyAnalysis` 保留独立的滤波、FFT 环形缓冲、分析仪与平均器，每个跳步推进滤波和环形缓冲；到期（`ringSamples >= fftSize && now − lastCsvMs >= 1000`）时将经过平均与麦克风校正的帧交给 `SegmentWriter`。仅保存 SPLG 时不创建滤波、FFT 环形缓冲、分析仪、平均器、电平或波形状态，并跳过分析计算；`SegmentWriter` 仍执行分段轮转，且只在启用 CSV 时累计每秒 RMS/峰值。界面隐藏频谱、分隔条、瀑布图与示波器，并在状态区显示仅采集提示。
- **触发式录制**：开启 `triggeredRecording` 并录制时，`runCapture` 将每个原始 PCM 跳步送入 `TriggeredCaptureGate`（RMS dBFS 阈值，默认 −30 dBFS）。有界预卷环形缓冲保留触发前的样本。首个达到或超过阈值的跳步会新建 `trigger-<timestamp>.splg`，先写入预卷，再写入触发跳步，随后持续写入，直到低于阈值的音频累计达到配置的后卷时长；期间再次触发会重置后卷倒计时。每个写入器的起始时间会按已写入的预卷与触发跳步样本数回退，从而保持时间戳连续且 CRC 有效。触发模式要求启用 SPLG 采集，并禁用每秒 CSV；原始 PCM 不做修改，SPLG 格式不变。设置中提供开关、阈值、预卷与后卷；这些选项会使当前工作线程重启。触发式录制默认关闭。监听时提供 10 秒主动预检（`TriggerPreview`）：与门控共享 `TriggerMath.isTriggered(levelDbfs, thresholdDbfs)`，用并行 `TriggeredCaptureGate` 汇报原始跳步计数/占比/背景范围与假想预录/后录片段，不创建文件也不修改设置；仅在实时监听时接收跳步，并在会话/设置/录制/退到后台/调音器变化时失效。正常监听且启用触发保存时，频谱左下角显示紧凑的 **预览触发** 悬浮按钮；未启用触发、调音器模式、黑屏、录制或回放时隐藏。
- **分段存储**：正常 SPLG 采集启用且 `segmentDurationSeconds` 或 `segmentMaxMegabytes` 不为零时，`runCapture` 会在某个跳步写入后检查当前写入器是否达到配置的帧数或字节阈值（先到先切；字节检查只统计已刷新的块），随后切换到新的 `capture-<timestamp>.splg`。每段拥有独立写入器；启用每秒统计时也拥有独立 CSV，CSV 行时间戳相对于本段起点。各段起始时间从原始采集起点加上累计已写帧数得到。`segmentRetentionCount` 非零时，打开后续段会删除最旧的已完成 SPLG 及其同名 CSV，使总段数（含活动段）不超过该值；活动段永不删除。触发模式忽略分段与保留设置。这些选项会使活动工作线程重启，默认关闭。轮转前会等待待处理的 CSV 行写完并关闭 CSV，以便保留策略删除同名侧车。
- **采集分析元数据**：采集写入器总会写入可选的 v1 `analysis` 元数据：实际分析模式与有效跳步；仅在 FFT 模式下写入 FFT 大小/窗/去直流，适用时写入滤波预设与平均设置；仅录制且保存 CSV 时写入稀疏 FFT 标记，并附带产生该文件时的麦克风校正 SHA-256 摘要。频带与仅录制路径省略不适用字段；不保存 CSV 的仅录制只写模式与跳步。没有 `META` 区的文件仍可读取，且字节与旧版 v1 布局一致。
- **回放（重放）**：`AnalysisSession.playFile` 直接读取 SPLG 文件（`SplgReader`）。WAV/RF64 输入用 `WavCodec.import` 转成 SPLG；其余音频（MP3 / M4A / AAC / FLAC）由 `AudioDecode`（平台 `MediaExtractor` + `MediaCodec`，下混为单声道 PCM16）解码到临时 SPLG。得到的 PCM 送入与实时采集**相同**的分析管线（同一未滤波的 `LoudnessMeter`、`SpectrumAnalyzer`、`SpectrumAverager`、`DisplayMap`、`LevelStats` 与滤波器），并按配置的分析间隔回放。回放不写采集文件；`FilesActivity` 通过 `FilesActivity.EXTRA_PLAY_PATH` 传递所选路径。回放路径属于应用功能（release 构建同样包含）；各格式仅在模拟器上做过手工验证，尚无自动化测试；见 [TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/TODO.md)。文件分析回放还可暂停：工作线程在下一跳边界等待且不轮询，界面保留最后一帧、光标与文件内样本时间；恢复时将计时起点平移暂停时长，因此不会出现追赶式突发更新。停止、切换来源或离开页面会释放暂停中的工作线程；实时监听、录制与示波器保持功能不受影响。
- **回放解码缓存**（`ReplayCache`）：缓存键为 `SourceKey(identity, size, modifiedMs)`，其摘要是 `"v1|<identity>|<size>|<modifiedMs>"` 的 SHA-1；缓存位于应用的外部缓存目录（可用时，`externalCacheDir ?: cacheDir`）。条目先写临时文件再改名就位，播放期间标记为活动，并按路径、大小与修改时间复用。缓存最多保留 1 / 2 / 4 / 8 个文件（`cacheFileLimit`、`cacheFileOptions`），在启动与恢复时清理；活动条目不会被淘汰。
- 线程模型：采集/写入与回放运行在专用工作线程；FFT 在工作线程计算，最新帧通过帧槽交给 UI 线程；音频读取不等待渲染。停止时先分离工作线程并立即报告 `IDLE`，再用协程异步等待其结束（最多 2500 ms 超时），因此调用线程（包括主线程）从不 join 工作线程。新启动的工作线程会在打开 `AudioRecord` 前于自身线程内等待仍在退出的旧线程；超时后仍未结束的线程会留在退出列表中，供后续启动再次检查。`SplgWriter` 的块写入仍在采集线程上，但周期性 `fsync` 由专用的守护同步线程执行（见 [FORMAT.md](FORMAT.md)），不发生在 UI 线程。逐秒 CSV 统计不在采集线程计算：`SegmentWriter` 只做电平快照并把行任务（采集帧、电平快照、采集时间戳）放入容量 64 行的有界队列，由守护线程 `segment-csv-writer` 取出执行 `PeakDetector.findPeaks`、`SpectrumStatistics.noiseFloorDb` 和 `StatsCsvWriter.write` + flush。队列满时丢弃新行并累加 `droppedCsvRows`；写行或关闭失败累加 `failedCsvRows`，不会传播到采集线程。轮转和 `close()` 会等待队列中的行与 CSV 关闭。
- 性能监控：对于每个非仅采集的跳步，工作线程统计音频获取之后的工作（滤波、采集写入、FFT/频带分析、电平与响度测量以及发布），并维护指数滑动平均（`0.8 × 旧值 + 0.2 × 新值`）。每秒通过 `PerformanceSnapshot(analysisLoadPercent, fps, overloaded)` 报告一次；送达帧率统计主线程接收频谱的次数，未计绘制或实际呈现。比较目标为 `min(1000 / 有效跳步毫秒数, 60)`，采用固定上限。当 `analysisLoadPercent >= 85` 或送达帧率大于零且低于期望值的 70 % 时显示界面警告。警告行带有一个小的关闭按钮；关闭后该次运行内不再显示，直到用户返回主界面且设置发生变化；点击警告本身会打开设置。
- 性能基准：`设置 → 设备检查`（`CapabilityCheckActivity` 页面，控件已从性能区移来）在 UI 线程之外运行 `Benchmark.run(settings, ...)`。`Benchmark.Settings.fromConfig` 在 UI 线程快照所选分析模式、实际采样率、FFT 大小、窗函数、去直流选项与相关可选阶段开关。首先测试选中配置，随后运行代表性合成用例，并去除重复项。每个用例报告有效跳步/间隔、每秒更新次数、适用的 FFT 频点间距与帧长、平均毫秒数、预算、负载以及实际创建引擎的后端（`NATIVE`、`JVM`，频带模式为无）。结果还会列出合成测试未覆盖的环节（音频输入、已启用的可选阶段、文件 I/O 与渲染），并解释请求间隔被 FFT 大小限制时的有效值。采集或回放进行中时拒绝运行；在 `onDestroy` 中中断并关闭对话框；只测量分析。25 ms 跳步平均 1.5 ms 只代表 6% 的预算占用，不能推算 CPU 占用率、屏幕帧率或录音稳定性。
- 实时显示检查：设置 → 设备检查中的 **检查实时显示** 按钮返回分析页并测量正在运行的会话，调音器模式下隐藏。检查运行时频谱左上角显示可点按的紧凑状态条，展示当前阶段并可取消本轮检查。首个有效帧后等待 2 秒稳定，再采集 15 秒；首个有效帧超时为 5 秒。使用同一个单调时钟和会话内序号，关联工作线程跳步、生成的频谱、UI 帧交付与频谱视图真正绘制的新频谱（同一序号重复绘制只计一次）。记录包含窗口首尾的交付/绘制最长间隔、工作线程音频输入后处理 p95 与相对有效间隔的超时次数、阻塞读取或测试信号节奏 p95，并仅在用户已开始录制时记录写入 p95/最大值；固定 16384 跳基本类型缓冲限制内存占用并注明截断。检查不启动采集或录制、不写文件或偏好、不改变设置；会话/设置/退后台/视图隐藏/刷新率变化会使本轮失效，当前无实时监看或仅录制时拒绝运行。结果明确列出未测环节（面板实际呈现、瀑布图/GPU 渲染、音频连续性与 CPU 占用），不给出评分阈值。
- 成对实时实测：一次实时显示检查完成后，仅在内存中保留该次结果。只有恰好更改一个选项（有效跳步、FFT 大小，或一个已启用的显示层：示波器、最大保持、响度、谐波或峰值），且输入、分析、路由、显示与录制条件一致时，后续检查才会与上次结果比较；否则展示为独立结果。成对对话框显示改前与改后的更新率、最长间隔、超时次数与分辨率或更新节奏变化，复用共享性能建议，并可在确认后恢复上一个取值。设备上的对话框、恢复或重启流程与翻译字符串仍待验证。
- 性能建议：`PerformanceAction` 在实时显示检查与持续过载警告之间共用一条基于观察证据的建议。可见目标为 `min(1 / 有效跳步, 屏幕刷新率, 应用显式绘制上限)`；应用显式绘制上限来自**最大帧率**偏好（`AppPrefs.maxFrameRateHz`，默认 0 表示不限制），由 `FrameRateCap` 映射（滑块 0–75 % 对应 15 fps 至设备最大值，最后 25 % 不限制），并记录为 `PerformanceActionEvidence.appDrawCapHz`（成对试验传 null）。设置上限后，`MainActivity.allowFrameDrain` 按 `FrameRateCap.minIntervalNanos` 限制合并后的频谱/瀑布图与示波器绘制，并重新投递帧回调，使待绘制数据在下一个垂直同步周期绘制而不是被丢弃；刷新率未知时只报告观测值，不按猜测的刷新率评分。判断顺序：测量不完整则复测；有慢写入证据的超时则比较相同设置下的监听与用户自行开始的录制；无慢写入证据的超时则对 FFT 尝试下一个能增大有效跳步的受支持间隔（保持频点间距），对频带尝试另一种模式；生成率偏低时检查采样率、读取次数、生成器节奏与观测窗口；交付不足时检查待交付帧替换/主线程工作，或关闭一个已启用的显示层；更新不规则时关闭一个已启用显示层复测；稳定则保留当前设置。试探性阈值：工作线程压力为至少 5% 的跳步超时或连续 3 次超时；可见更新低于目标的 80%，或最大间隔超过 `max(150 ms, 3 个可见更新周期)`；生成接近目标为 80%；慢写入为写入 p95 ≥ 跳步的 25% 或最大值超过 1 个跳步；持续警告需连续两个异常窗口才显示、连续两个正常窗口才恢复，并保留用户关闭操作。检查与警告不会自动改变采集、采样、保存文件或偏好；只在已启用时建议关闭可选显示层，未测环节保持明确。

### 5.3 视图与渲染

- 仅在平台 View 上实现（无 Compose / AppCompat）。
- 会话 UI 状态：`MainViewModel`（作用域属于 `MainActivity` 的 `AndroidViewModel`）是会话派生 UI 状态的单一来源。它在 `init` 中注册 `AnalysisSession` 观察者（在 `onCleared` 中移除），并通过 `StateFlow` 发布 `MainUiState(sessionState, isRecording, statusMessage, replayPaused)`；`isRecording` 是“有效录制中”标志（`sessionState == CAPTURING && AnalysisSession.recording`），因此在回放、空闲或错误状态下保持为 false，即使原始录制标志在工作线程结束后仍为 true；`replayPaused` 仅在文件分析回放暂停时为 true。每次观察者回调与显式 `syncSession()` 都读取 `AnalysisSession.state` / `recording` / `statusMessage` 的当前值，而不信任回调参数，因此队列中的旧回调不会把 UI 状态回退。`MainActivity` 继承 `ComponentActivity`，通过 `lifecycleScope` 与 `repeatOnLifecycle(STARTED)` 收集该 Flow，并据此渲染录制控件、黑屏按钮、仅采集布局、悬浮统计窗与性能警告；`onStatus` 仅保留一次性副作用（会话不再活动时清除瞬态电平/检查数据，回放结束后恢复实时监看）。配置仍由 Activity 持有（`AnalysisConfig` / `AppPrefs`），因此配置手势既不会发布 UI 状态，也不会额外触发 `applyConfig()`。纯状态推导与 StateFlow 存储位于 `SessionUiStateStore`，由 JVM 测试覆盖。状态与输出报告位于 `SessionReporting` 与 `SessionStatusUi`：`SessionStatusModel` 推导会话阶段、通知类型、音频权限规则、回放仅作分析的标注与校验结果；`CaptureOutputPlan.of(config, recording)` 镜像采集工作线程的输出计划（调音器模式从不录制，触发模式抑制 CSV 且要求 SPLG，仅录制并启用 CSV 时使用稀疏 FFT 抽样，保留数量包含当前段）。`SessionStatusUi` 把这些结果映射为资源文本及 `Outputs:` 汇总，供主界面、设置与前台通知共用；采集工作线程只发布离散的触发门控转换（ARMED、WRITING_EVENT、OFF），不逐跳轮询。
- 监听 HUD、紧凑标题栏与悬浮控件：`MonitorHud` 推导紧凑的键值状态表行；实时监听隐藏 Slot/Preset 与 11.7 Hz 输出参数，状态/详情与输出格式行只在录制时或出现错误时显示（回放也显示 OUTPUTS），错误在所有状态始终可见。`RecordControlView` 位于主界面横向滚动操作行的最左侧，并与其他标题栏按钮使用相同的紧凑 12 sp 字号与视觉高度，指示点 14 dp：空闲时为空心红圈与“未录制”，录制中为 1 Hz（500 ms 开/关）闪烁的实心红点与已录时长，回放时为强调色方块与“回放”。标题栏通过 `compactTouchTarget` 为每个操作保留至少 48 dp 触达目标，同时保持可见按钮紧凑。`MonitorOverlay` 推导可收起半透明统计窗的状态：浮窗停靠在瀑布图容器右下方；正常字号宽 260 dp，字号每增大 1.0× 加宽 120 dp（200% 为 380 dp），上限为宿主宽度减 16 dp、下限 160 dp；展开时 alpha 0xE0、圆角 8 dp，收起后变为 48 dp、alpha 0x66、圆角 24 dp 的半透明按钮并隐藏数据行与暂停图标。48 dp 顶部栏包含箭头（`HudWindowIconView`）与暂停/播放图标，折叠状态保存在 `onSaveInstanceState`（`stats_window_collapsed`）；`MonitorOverlay.restoreCollapsed(saved)` 默认收起（新安装首次启动即折叠），`restoredCollapsed(instanceState, persisted)` 优先当前界面状态、其次 `AppPrefs.statsWindowCollapsed` 记住的上次退出状态。`MonitorOverlay.isNarrowHost` 把宽度小于 480 dp 的宿主（例如 420 dp 自由窗口）视为窄主机：行垂直内边距降为 1 dp（大字号除外），`maxScrollHeightPx(availableHeightPx, density, landscape, narrowHost)` 允许最多 90 % 剩余高度（`NARROW_HOST_MAX_SCROLL_FRACTION = 0.9`），而非竖屏的 45 %，仍受 dp 上限约束。`statsWindowWidthPx(hostWidthPx, density, fontScale, collapsed, customWidthPx)` 把默认宽度钳制在 160 dp..宿主−16 dp；用户拖动过的宽度（`customWidthPx > 0`，由 `AppPrefs.statsWindowWidthDp` 记住）在相同范围内原样返回，收起与展开不会改写它。`MainActivity` 在宽度未变时也会重新应用规格（跨过 480 dp 阈值时），并在窄主机时向行规格传入 `narrowHost`。行区域在竖屏上限为剩余高度的 45%（300 dp），横屏为剩余高度的 100% 且至多 240 dp；`MaxHeightScrollView` 用 `display.rotation` 判断横屏以支持原地旋转，`statsAdvancedRow` 位于 `statusTable` 内并随数据行滚动。`HudRowKey.HISTORY` 位于 PARAMS 之后、RMS 之前并显示瀑布历史时间跨度。开启**显示高级统计**后，`RealtimeAdvancedStats` 基于完整 1 秒 RMS 窗增加实时 Leq、峰值因数（最高观测峰值 − 实时 Leq）与 L10/L50/L90；开关保存在 `AppPrefs.showAdvancedStats`，独立于配置槽位，**?** 帮助说明实时近似值及离线导出列。`MonitorPause` 只暂停普通实时监听，停止采集并冻结显示；暂停意图在录制、回放、调音器与黑屏模式期间保留，回到实时监听时恢复；暂停图标随浮窗可见性变化，并在全屏黑屏时隐藏。`MainHeaderLayout.fitsSingleRow(availableWidthPx, toolbarPaddingPx, titleWidthPx, actionsWidthPx, slackPx)` 只在测量到标题与操作按钮宽度能够容纳时才让二者共用一行；否则标题保持单行（自动字号 12–18 sp）独占一行，包含录制控件的操作行占满整行并横向滚动。`HeaderActionLayout.rows(availableWidthPx, actionWidthsPx, maxRows)`（`MAX_ROWS = 2`）在当前宽度、字号与语言下把所有可见操作（录制、快捷、设置、文件、工具的原顺序）贪心装入一行，装不下时折到第二行；单行时保持右对齐外观，两行仍装不下时第二行保留余下操作，由外层横向滚动显示。`MainActivity.updateActionRows()` 用保守的必需宽度（实测 12 sp 标签宽加内边距/余量，每个操作至少 48 dp；录制控件取其最宽标签）在首选行与次行之间移动可见操作，在行宽变化时以及 `applyConfig` 改变操作可见性后重算，并让隐藏操作留在首选行且不占宽度。`RecordControlLayout.requiredWidthPx(minimumWidthPx, paddingStartPx, indicatorPx, indicatorGapPx, paddingEndPx, slackPx, labelWidthsPx)` 用各状态（空闲、回放与 `00:00:00` 计时）标签中最宽的一个计算录制控件宽度，下限为 48 dp；`MainActivity` 把 `RecordControlView` 及其触达目标外层固定为该宽度，因此空闲、回放与计时标签切换时不会移动右对齐的其它按钮。`RangeSelectButtonView` 保持 48 dp 触达目标，绘制 32 dp 半透明圆与放大镜图形（选择为放大镜、放大为带加号的放大镜、取消为带叉的放大镜），按钮位于统计窗顶部栏，统计窗收起时隐藏；`PeakLabel` 格式化分隔条频率/电平文本与不带序号的峰值标签；频谱会把峰值读数移到框选覆盖层左侧。设备渲染、闪烁时序、触达委托行为与 TalkBack/焦点顺序仍待真机验证；峰值标签布局、320 dp/200% 字号与横屏统计窗已在 API 37.2 模拟器上验证。
- 主界面快捷调参：`QuickParams` 决定显示哪些控件、何时禁止修改以及保留哪些视图状态。主界面操作行中的紧凑 **快捷** 按钮位于录制控件之后、设置、文件与工具之前，打开以带标签下拉行提供分析模式、FFT 大小、窗函数与间隔的对话框（选项与设置一致，简单与专业模式均可使用），另含**每倍频程频点数**（仅 Constant-Q）、**峰值追踪**与**追踪谐波**开关以及**瀑布历史时间跨度**滑块（5–3600 秒）；对话框内容可滚动。`QuickParams.visibleFields(mode, analysisMode)` 镜像 `SettingsTierMap`/`SettingsAvailability`（频带模式隐藏仅 FFT 行、每倍频程频点数只在 Constant-Q 出现），两个仅界面开关在录制与回放期间永不被阻止，且从不进入 `changedFields`；主界面标题栏已移除，标题以低不透明度水印显示在频谱左下角、dB 轴旁；包含录制控件的操作行位于顶部，占满整行并可横向滚动。调音器模式与仅录制布局中隐藏。录制与文件回放期间数值禁用并说明原因。应用取值后立即保存、刷新配置、在需要时重启实时采集并提示结果。分析模式与频率范围不变、仅更改 FFT 大小、窗函数或间隔时，保留当前频率范围/缩放/平移、手动或自动 dB 范围与瀑布历史；`AutoDbRange.resetStatsKeepingRange()` 在 FFT 大小/窗函数变化后保持当前显示范围直到收集到 5 个新帧，`WaterfallHistory.setInterval` 保留历史行并把它们的时间桶重排到新间隔。仅更改瀑布历史时间跨度会保留历史并更新 HUD 的历史行。暂停后恢复，或在相同 `CaptureHistoryKey`（分析模式、采样率、音源、声道、设备、去直流、滤波/自定义滤波、测试信号、平均与调音器模式）下停止后重新开始录制，会保留瀑布历史；`AutoRangeRestartPolicy.forBeginCapture(keepDisplayRange, sameCaptureGrid)` 在纯录音起停、暂停/继续或录制开关权限授予期间保持显示范围、阻尼进度与调整中提示，返回前台时保留范围但重置统计，网格变化时重置。键变化时 `MainActivity.switchWaterfallHistory` 把旧行暂存到 `WaterfallHistoryCache`（`DEFAULT_MAX_ENTRIES = 2`），安装全新的空历史（`adoptHistory(null)`）并为新键恢复任何已暂存的行，因此切回之前的配置会恢复其历史（回放与调音器模式也会暂存实时行）。分析模式或频率范围变化沿用现有复位/清空规则；其他配置变化保持原有失效行为。设备上的 TalkBack/焦点顺序、48 dp 触达目标、嵌套对话框动画与实时重启抖动仍待验证。
- 组合式首次引导：一个可跳过的引导先以一行简单/专业模式卡片开始（点选只记录选择；点下一步才推进，专业模式下打开详细设备检查），随后覆盖频谱手势、瀑布图/示波器与录制控件、小工具种类，并以仅专业模式出现的引导式频响校准结束；简单模式四步、专业模式五步，末尾不重复模式选择页。`OnboardingFlow`/`FirstRunOnboarding` 控制步骤顺序、提示门控与重播门控；`OnboardingIllustrationView` 绘制非模式步骤的随主题变化的插画；`PrefsOnboardingStore` 保存 `onboardingSeen`，旧版 `gestureGuideSeen`/`capabilityCheckSeen` 会迁移已有用户，避免重复提示。MainActivity 只展示一次引导，SettingsActivity 在关于按钮正下方提供**重播首次引导**并通过 `EXTRA_OPEN_CALIBRATION` 深链到校准向导；`CalibrationEntry.shouldStopLiveMonitoring` 让 MainActivity 在打开向导前停止普通实时监听，录制与文件回放仍受保护。在专业模式下于模式页点下一步时打开详细设备检查，不需要录音权限。`OnboardingTourState` 在从引导打开设备检查或校准向导时保持当前步骤；仅完成、跳过或外部关闭才算已看，重看中断时保留之前的答案。`AudioSourceAvailability` 只禁用设备检查中失败的音源预设（回退、未验证与仅模拟器预设仍可选），`AudioInputFailure` 报告具体的采集失败原因与当前可用输入。首次设备检查往返、引导完成与校准深链已在 API 37.2 模拟器上验证；真机探针、TalkBack 与翻译字符串仍待验证。

- 频谱图：`SpectrumView`（平台 View）用 Canvas 绘制网格、频谱曲线、检查线与峰值标注，数值使用 `Locale.US` 格式化。双指手势由 `GestureAxisLock` 判定并锁定为单轴：水平缩放/平移频率，垂直缩放/平移 dB，捏合步进经过阻尼；当前手势期间另一轴保持不变。启用 `AnalysisConfig.autoRange` 时，`AutoDbRange` 在预热 1 秒后适配当前可见频率范围的 dB 刻度：每帧以有限窗口频点（排除停在分析器 −135 dB floor 钳位上的频点）的 p20 为底噪、最强频点为峰值，用最近 5 帧的中位数聚合底噪与峰值，再拟合 30–120 dB 跨度并保留 6 dB 余量，底部限制在 −120 dBFS（顶部上限 0 dBFS）。单调的顶部水位保留已拟合的最高顶部（首次拟合不被 0 dBFS 锁住），重置统计时清空。每次拟合后的前 10 秒（`dampingWindowMs = 10 000`）以阻尼方式逼近目标：每次更新显示上下限最多移动 `dampingMaxStepDb = 2` dB，且忽略不超过 `dampingHysteresisDb = 1` dB 的变化，窗口结束后直接应用目标；`AutoDbRange.isAdjusting` 在阻尼窗口内或目标未达到时为真，`AutoRangeHint.shouldShow(autoRangeEnabled, tunerMode, suspended, paused, adjusting)` 决定频谱下方是否显示灰色 **Auto range adjusting…** 提示（调音器、黑屏、暂停或关闭自动范围时隐藏）。`SpectrumGridCache`（按模式标注刻度：FFT 通用网格、1/3 倍频程 31 个 IEC 标称中心、Constant-Q C0–C11 音名，每个音名下方另有一行小字频率，由 `SpectrumAxisFormat.cqtHz` 格式化并相应增大顶部边距）、`PeakLabelLayout`（避让坐标轴、网格标签、范围按钮与已放置峰值）、`SpectrumColumnSampler` 与 `FixedNumberText` 降低绘制热路径的分配与格式化开销；`ScopeView` 按波形、尺寸与最大幅度缓存路径。非录制、无回放、无平均且无全谱消费者（基线、CSV 等）时，`LiveSpectrumComputePolicy` 将 `SpectrumAnalyzer`/`BandSpectrumAnalyzer` 的 dB 转换与带计算限制在可见窗口 ±1 频点（覆盖 ≤75%）；FFT 本体仍处理完整帧，隐藏频点使用 −140 dB floor，基线采集/导出、扩展统计与回放强制计算全谱。频率范围改变时由 `resetStats()` 重新开始历史；瀑布图配色跟随同一范围。双击会复位频率轴、最大保持和自动范围；手动 dB 手势会暂停自动适配，直到下次双击。最大保持可按配置的 dB/s 衰减率随帧时间戳衰减。启用的 Beta 吸附选项会把检查频率吸附到约 10 dp 内最近的近期峰值。悬浮统计窗顶部栏中的放大镜选区按钮（统计窗收起时隐藏）允许在频谱上拖出频率框选区域并将该区域放大为显示范围；左侧 dB 轴标签使用瀑布图调色板配色，标题以低不透明度水印显示在频谱左下角、dB 轴旁（避开轴标签）；与瀑布图交互时可暂时隐藏标记。分隔条上方显示可见范围内最强峰的频率，下方显示其电平；状态表把其他峰值列为相对该峰的电平。
- 峰值追踪（可选，默认关闭）：应用层 `PeakTracker`（纯 Kotlin，独立于核心时域跟踪器）跟随单个谱峰。状态为 `SEARCHING`、`TRACKING`、`HOLDING` 或 `LOST`；1.7.5 起跟踪器绝不自动设置或自动重捕目标：启用但无目标时保持 `SEARCHING` 并提示点选。`selectFrequency`（在频谱上点选）是设置目标的唯一入口：在点选频率 ±max(5%·f, 25 Hz) 的窗口内寻找最近的显著局部峰（显著性 ≥6 dB），找不到时依次回退到窗口内最近的局部峰与最近的频点。锁定后只考虑 ±max(3.5%·f, 15 Hz) 窗口内的峰并取最近者，因此邻峰更强时仍留在同一峰上；漏帧进入 `HOLDING`，超过 12 帧或 600 ms 未匹配则报告 `LOST` 并断开轨迹，不再自动重捕（重新点选才恢复锁定）。缩放或平移使目标离开可见范围同样会丢弃锁定与轨迹，缺口超过 1 s 清空轨迹；轨迹保留 5 分钟。`PeakTrackText` 格式化音名（取自 CQT A4 基准）、电平、频率与变化率（Hz/s，500 ms 窗口），`PeakTrackHarmonics` 列出 2×–5× 谐波次数。`SpectrumView` 绘制锁定线、圆点与标签，并在开启**追踪谐波**时绘制 2×–5× 虚线谐波标记；`WaterfallOverlay` 用 `R.color.peak_track` 绘制轨迹折线。两个开关是仅界面的 `AppPrefs` 键（`peakTrackingEnabled`、`peakHarmonicsEnabled`），在主界面快捷参数中提供，不进入 `AnalysisConfig`、槽位、录制、CSV 与诊断。
- 基线：设置 → 变换分区末尾的 **基线** 按钮返回分析页并打开保存/清除/取消对话框（长按频谱保留给复制读数）。保存时把当前帧及其来源信息复制为内存 `BaselineSnapshot`：实际采样率、实际频率网格（FFT 频点或频带中心）、滤波器、有效跳步、平均参数与麦克风校正标识在会话启动时推导一次，并随每帧发布。FFT 基线要求分析模式、实际采样率、FFT 大小、窗函数与去直流相同；频带基线要求模式、实际采样率与中心频率序列相同，并忽略无效的 FFT 参数；两者都要求频率网格、滤波器、有效跳步、平均参数与校正标识相同。来自旧工作线程运行或缺来源信息的帧会作为过期帧被拒绝。兼容时视图叠加 `当前谱 − 基线谱` 的 dB 差值，不改变主曲线、最大保持、峰值、检查读数、CSV 或采集。不兼容时隐藏差值并显示一次页脚/提示原因（网格、处理或通用设置），直到恢复兼容；调色板、缩放与显示平滑不会使基线失效。基线不持久化，进程结束后不保留。
- 无障碍替代操作：仅手势操作提供可聚焦的自定义动作与硬件按键替代操作。`SpectrumView` 支持键盘与 PageUp/PageDown 频率检查和缩放，并提供频率步进、缩放、复位、复制读数、基线及框选/放大/取消范围动作；`WaterfallGestureOverlay` 提供光标步进、历史时间跨度调整与中心点击；`ScopeView` 提供 A/B 光标步进与复位；瀑布分隔条提供高度步进。主要手势与选区目标为 48 dp；工具栏、频谱悬浮控件与文件操作等次级按钮采用紧凑样式；文件行描述包含名称、大小和日期，操作标签包含文件名。状态说明使用 API 30+ `stateDescription`，旧版本回退到 `contentDescription`；状态变化以文本或勾选标记配合颜色表达，不单靠颜色。朗读只在用户操作或状态变化时发生。设备 TalkBack、320 dp 宽度、200% 字号、横竖屏、主题及翻译字符串仍待验证。
- 复制读数：长按频谱（超过触摸 slop 且单指，带触觉反馈）从同一带来源信息的帧生成最多四条当前读数：检查光标与最近的插值显示峰值，各自包含绝对电平，并在基线兼容时包含基线差值。视图提供可聚焦的无障碍复制读数动作；无活动、非调音器模式的当前帧时拒绝操作，调音器模式下隐藏；对话框标题为**当前曲线**，以单选行列出同一帧的读数，**复制读数**复制所选读数，**导出**通过 `CurveExport` 将当前显示曲线保存为 CSV（列 `frequency_hz,current_db,max_hold_db`，元数据注释带人类可读时间戳，其中 `# frame_time:` 为墙钟时间、`# exported_at:` 保留）。复制前立即复核会话令牌；光标与峰值数字沿用屏幕上的格式。只复制选定读数与分析模式，不含路径、历史或 SPL 偏移。设备上的长按时序、对话框布局、剪贴板、TalkBack 与语言切换仍待验证。
- 频段功率：只有存在有效选区时，频谱右下角才显示紧凑的 **频段功率** 悬浮按钮。按下后确认选定的 FFT 范围、实际频点单元边界和纳入频点数，报告以 dBFS 表示的 RMS 等效电平。仅使用内部频点；DC/奈奎斯特边界、频带帧、空范围、过期会话和无来源帧会给出不可用说明。无有效选区与调音器模式下隐藏，且不写入文件、不开始录制或更改设置。设备上的选区、对话框与 TalkBack 行为仍待验证。
- 配置槽位：设置页的**配置槽位**分区可将完整的 `AnalysisConfig`（分析模式、采样率、FFT 设置、滤波、显示、录制、触发与 SPL 偏移、计权及麦克风校正曲线）保存为具名本地快照。`ConfigSlotCodec` 使用带版本的行格式并容错解码；空白、过长或重名（大小写不敏感）会被拒绝，应用前会校验内置校准。设置页和页脚显示当前槽位及未保存更改。监看中应用时，若工作线程配置发生变化会重启采集；录制与文件分析回放期间会阻止应用。**恢复默认**需确认，使用相同的录制/回放保护，并在应用后清除当前槽位。槽位不包含也不修改主题、两个仅界面的峰值追踪开关、基线、活动会话、文件列表、回放位置或采集文件。设备上的槽位管理对话框与重启流程仍待验证。
- 校准工具：设置 → 电平与校准在保留手动输入、CSV 导入与 ±200 dB 钳制的同时，提供**编辑频响曲线**编辑器、**频响向导**与**SPL 偏移向导**。`MicCorrectionEditorState` 驱动统一编辑器：查看曲线与频点、增改删频点、导入经 `MicCorrectionCurve.parseCsv` 校验的 UTF-8 CSV（1–48000 Hz、2–4096 个严格递增的有限频点、SHA-256）、导出 CSV，并一次性应用以启用校正并保存精确文本、哈希与名称；无效导入保留工作曲线，取消不改动设置。引导式频响向导每次只填写一个参考频段，可用上一段/下一段切换（也可加载参考 CSV）；`CalibrationGuide` 建议先做频响再做 SPL 偏移。引导式向导让外部校准麦克风放在手机旁，确认设备与摆位，接受逐频段参考 dB（−200..200）或覆盖全部频段中心的参考 CSV，并对当前采样率支持的 250–8000 Hz 每个 1/3 倍频程中心播放内置 PCM16 测试音（8、16、44.1 或 48 kHz；4 kHz 拒绝）。`FrequencyResponseStimulus` 生成 1.0 秒噪声窗口和每频段 1.5 秒测试音（间隔 0.15 秒），`FrequencyResponsePlayer` 通过 `AudioTrack` 播放，`FrequencyResponseWizard` 使用临时且不持久化的 FFT 配置（4096、von Hann、25 ms、无滤波、无平均、去除直流、不启用麦克风校正）并用 `BandPowerIntegrator` 对每个频段积分；它拒绝过短、缺频段、噪声过大、过低、削波、余量不足、不稳定或帧数不足的结果及越界参考。随后计算参考与实测差值的均值及零均值相对校正（|校正| ≤12 dB、参考极差 ≤60 dB），生成带注释头的既有两列 CSV，并在一次性确认应用前展示相对响应、校正与 SHA-256；取消保留原曲线。手机只录制一路单声道输入，所以外部麦克风是参考而不是应用内的第二路通道，结果为频段间的相对响应而非绝对灵敏度；绝对电平仍使用 SPL 偏移流程。两个向导在录制、回放、测试信号或调音器模式下都会拒绝运行，引导式向导会请求麦克风权限。`FrequencyResponseWizard` 的输入框使用 `numericField` 并在键盘弹出时采用 `adjustResize` 与 `requestIme`，`parseFrReferenceNumber` 同时接受点号与逗号作为小数分隔符。`FrequencyResponseWizardTest`（47 个测试）覆盖状态、数学、逗号/点号解析与 CSV 路径。设备界面、AudioTrack 时序/锚定、权限、旋转、实际声学测量与翻译字符串仍待验证。
- 瀑布图：`WaterfallGlView`（**OpenGL ES 2.0 着色器**，512×512 亮度环形纹理 + 256×1 调色板纹理）与 `WaterfallCanvasView`（环形 `Bitmap` 的 **Canvas 回退**）；`MainActivity` 优先尝试 GL 视图，失败时回退到 Canvas 视图。
- 瀑布图历史：显示的时间跨度可在 5 s 至 1 h 之间调整（在瀑布图上双指垂直捏合 `WaterfallGestureOverlay`，同样采用单轴锁定和阻尼步进；或使用设置滑块），与可见高度无关。拖动分隔条跟随手指：向下拖动会让频谱变高、瀑布图变矮；分隔条高 10 dp，手柄高 3 dp。`Waterfall` 维护有界的 12 级 × 512 行 × 512 列金字塔（`WF_WIDTH = 512`、`WF_ROWS = 512`、`LEVELS = 12`）；每级以 `baseIntervalMs << level` 为桶间隔保存在字节环形缓冲中，0 表示无数据/背景哨兵，1..255 为桶内最大值派生的数据。历史数据按固定的 0 至 −160 dB 参考范围存储；改变显示 dB 范围时只重映射调色板，不改写历史。给定时间跨度时选择满足 `bucketMs * 512 >= spanMs` 的最细一级；间隔处插入空行，长时间中断会重置该级，改变时间跨度不会清空历史。短帧缺口（`WATERFALL_JITTER_MAX_GAP_INTERVAL_PERCENT = 150`，即不超过 1.5× 基础桶间隔）下 `WaterfallHistory` 会把上一有效行复制到空桶，而不是留空；更长的缺口仍保留空行（可见背景）。改变横轴频率映射（对数/线性、最小或最大频率）会丢弃失效的旧行，并显示最多每 2 秒一条的合并提示；仅改变显示 dB 范围、配色、时间跨度或间隔时保留历史；更改间隔会把缓存的行桶重排到新时序。瀑布图只渲染原始电平；GL 调色板为单行 256 项 RGB，数据纹理每格使用一个亮度字节。覆盖层支持单指点击或拖动选择检查频率，并在选中频率两侧绘制两条细线（由 `WaterfallCursorGeometry.flankingXs` 计算，中间净空约 7 dp，顶部带小圆点手柄）；启用 `showWaterfallGuides` 时还绘制可选的虚线谐波/峰值辅助线。交互期间辅助线隐藏，频谱在瀑布图交互期间隐藏峰/谐波标记。`WaterfallOverlay` 在历史数据左侧绘制半透明时间轴（`WaterfallTimeAxis`，标注**现在**与 **−X s**），刻度从 1 秒–24 小时的整齐步长中选取。`WaterfallSink` 接口提供 `colormap`、`timeSpanSeconds`、`intervalMs`、`setDisplayMap`、`pushFrame`、`clear`、`onHostPause` 与 `onHostResume`；`setDisplayMap` 在丢弃旧历史行时返回 true。暂停后恢复，或在相同 `CaptureHistoryKey` 下停止后重新开始录制，会保留历史。行属于 `CaptureHistoryKey` 所编码的配置（模式、采样率、音源/声道/设备、去直流、滤波/自定义滤波、测试信号、平均或调音器模式）：`CaptureWaterfallPolicy.shouldClear(previous, next)` 报告变化时，`MainActivity.switchWaterfallHistory` 经 `Waterfall.handOffHistory` 交出实时历史，`WaterfallHistoryCache`（`DEFAULT_MAX_ENTRIES = 2`）暂存旧行，而 `adoptHistory` 安装全新的空历史；选择有已暂存行的键时会把那个 `WaterfallHistory` 对象装回视图（该路径继续保留的行），回放或调音器模式同样暂存实时行；null 交接会安装全新空历史，同时保留旧对象不变以便暂存。不同采集网格的行绝不会混在同一个历史中。
- 示波器：`ScopeView` 是 Canvas 时域视图，带 8 × 4 分度网格，可在设置中启用（默认关闭；仅采集模式下隐藏）。`ScopeMath` 以 0.005 的迟滞选择配置触发电平上的上升/下降沿（找不到时退回到最近的窗口），然后测量 Vpp、居中 RMS 与由上升过零点得到的频率。视图支持自动/±1/±0.5/±0.25/±0.1 的垂直量程、可选的时间/格（0.2–10 ms，受采样率与 8192 点窗口限制）、带 ΔT 与 1/ΔT 的可拖动 A/B 光标、保持/运行，以及示波器设置对话框。`AnalysisSession` 在后端维护一个独立的 8192 点波形环形缓冲（分析滤波器之后追加），并在启用波形交付时发送副本。
- 设置预览（`PreviewViews`）：`WindowPreviewView` 绘制所选窗函数的 1024 点曲线，设置界面同时显示相干增益（`Σw/N`）与 ENBW（`N·Σw²/(Σw)²`，单位 bin）；`ColormapPreviewView` 绘制配色渐变与二维演示网格。
- 主题与帮助：`ThemeMode.kt` 定义四档 `AppTheme`（`SYSTEM`、`LIGHT`、`DARK`、`BLACK`）、`ResolvedTheme`（`LIGHT`、`DARK`、`BLACK`）、`ThemeResolution.resolve(theme, systemNight)`、`isNight`、`forcedNight` 及 `AppPrefs` 使用的编解码（`KEY_APP_THEME = "appTheme"`，默认 `SYSTEM`），以及纯黑配色的 `BlackThemeColors.map(colorRes)`。`UiTheme` 解析已存主题（`resolved`、`isNight`、`color(context, colorRes)`）、应用到 Activity（`applyActivityTheme` 对 `BLACK` 选 `R.style.Theme_SpectraLog_Black`），并在显式主题下通过 `wrap(base)` 强制 `uiMode`，另负责系统栏样式。`LocalizedActivity`/`LocalizedComponentActivity` 把 `LocaleBinding` 与 `ThemeBinding` 合成 `AppearanceBinding`：`attachBaseContext` 包装上下文，`onCreate` 应用主题，配置变化时若 **跟随系统** 下系统夜间模式翻转（或主题在别处变化）则通过 `recreateIfAppearanceStale` 重建界面。纯逻辑由 `ThemeModeTest` 覆盖。`SettingsActivity` 默认以简单模式打开，并提供显示全部控件的专业模式；设置分区可折叠，每个选项提供简短的“?”提示（`helpMap`）；仅与所选平均模式对应的控件可用（指数平均的时间常数选择器、功率平均的帧数选择器），且最大值保持关闭时衰减开关与速率禁用。显示、示波器、瀑布图与平均相关选项的帮助对话框嵌入 `HelpDiagramView` 绘制的前后对比示意图；滤波器选项绘制所选（可为自定义）滤波器的真实幅频响应（160 个对数间隔点），并显示与设置页滤波器说明及自定义编辑器一致的 `FilterSummary` 说明。**重播首次引导**位于关于按钮正下方，设置列表中原有的提示行已移除。峰值吸附与显示平滑默认开启（旧安装一次性迁移），基线按钮下提供说明其参考对比用途的提示，配置槽位分区始终显示槽位保存操作。枚举选择器是点击后弹出单选对话框的文本按钮，而不是原生下拉框，因此在其上纵向滚动不会误打开菜单。关于对话框显示版本、构建日期和短 git 哈希，提供 GitHub 仓库按钮与打开仓库新 issue 页面的**发送反馈**按钮，并提供**许可证**与**第三方声明**按钮，在学习中心文本资源阅读器中打开打包在 `app/src/main/assets` 中的 `LICENSE` / `NOTICE` 文本（这两个文件不再附加到 GitHub release 附件）。`UiLabels` 把枚举值映射为本地化名称；窗函数名称在所有语言中保持标准英文。`AppPrefs` 持久化全部选项（音源、采样率、测试信号、分析模式、FFT 大小、窗函数、间隔、去直流、滤波器预设或自定义滤波（类型、频率、Q）、频谱平均模式/帧数/时间常数、对数/线性轴、自动 dB 范围、最大保持及衰减率、峰值、峰吸附 Beta、谐波、响度方法、显示响度、调音器读数、调音器模式、高级统计显示开关、示波器及其时间/格、垂直量程、触发电平/触发沿与光标开关、峰值数量、瀑布图时间跨度及辅助线、配色、主题（`appTheme`）、峰值追踪与追踪谐波（`peakTrackingEnabled`/`peakHarmonicsEnabled`，仅界面）、统计窗折叠状态（`statsWindowCollapsed`）、保持屏幕常亮、触发式录制（阈值、预卷、后卷）、分段采集（时长、大小、保留数量）、仅采集、SPLG 编码、回放缓存数量、最大帧率、信号发生器面板宽高）；`cacheFileLimit` 取 1 / 2 / 4 / 8。它还记录组合式首次引导是否已显示，并迁移旧版手势引导与能力提示标记。它还保存简单/专业模式选择（`settingsMode`，默认 `SIMPLE`）、界面语言代码（`appLanguage`）、调音器读数置信度、调音器预设与目标；**语言**分区提供系统默认及十种明确语言（English、Deutsch、Español、Français、日本語、한국어、Português (Brasil)、Русский、简体中文、繁體中文），通过 `AppLocales` 立即生效（Android 13+ 使用 `LocaleManager`，更低版本使用保存的 `appLanguage` 偏好）；各 Activity 继承 `LocalizedActivity` 或 `LocalizedComponentActivity`，`recreateIfAppearanceStale` 会在有效语言或主题变化后刷新当前界面。设备检查页提供不持久化的合成基准测试，以及持久化的最大帧率上限（`maxFrameRateHz`，默认 0 表示不限制）；`FrameRateCap` 把滑块映射到 15 fps–设备最大值或不限制；信号发生器面板尺寸保存在 `signalWindowWidthDp` / `signalWindowHeightDp`。
- 共享 UI 组件：`UiStyle` 保存设计令牌（6 dp 圆角、12/8 dp 按钮内边距、13/12 sp 按钮文字、20/8 dp 对话框内边距、6 dp 间距、36 dp 对话框按钮高度）及辅助函数（`dp`、`color`、`controlBackground`、`textView`）；`UiComponents` 构建统一样式的按钮、对话框容器与向导，并提供 `numericField`/`textField`/`makeImeFriendly`（`numberDecimal` 数字键盘、`adjustResize` 与延迟聚焦）处理数字输入。`DialogButtonRules` 把按钮槽位映射为角色：`POSITIVE` 为 `PRIMARY`，`NEGATIVE` 与 `NEUTRAL` 为 `NEUTRAL`；`UiComponents.builder` 创建的对话框经它排布正/负/中性按钮。整个应用已迁移到这套组件：按钮、标签块、选择器、对话框容器与向导改走组件，残留的 `GradientDrawable` 背景改走 `UiStyle`，`SignalGeneratorPanel` 输入框使用 `numericField`，自绘控件颜色走 `UiTheme.color`。频响向导的输入框使用 `numericField`（`adjustResize` 与 `requestIme`），`parseFrReferenceNumber` 接受点号或逗号作为小数点。
- 工具、回放传输与音源诊断：主界面操作行的**工具**对话框打开调音器、**信号发生器**、**响度计**与**学习中心**，其后是**声学分析**分组（**RT60 混响时间**、**房间驻波**、**THD / THD+N**、**阶次分析 (Beta)**）。各行经 `addGroupHeader`（分隔线加强调色标签）分组，列表位于限制为屏幕高度 60 % 的 `MaxHeightScrollView`（`TOOLS_DIALOG_SCROLL_FRACTION = 0.6f`）中，下方为取消按钮；窄屏或横屏宿主滚动同一列表。`SignalToneGenerator` 生成 20 Hz–20 kHz（且 ≤0.45×采样率）的 48 kHz PCM16 信号，支持六种波形、默认 1 次的 1–64 次谐波、平坦/1/k/1/k²/指数衰减与全部/奇/偶/无分布（`HarmonicDistribution`，`NONE` 静音），并归一化到安全增益；正弦波按所选衰减与分布合成全部谐波，`supportsEvenHarmonics` 对三角波、方波与半方波返回 false（偶次谐波禁用且不勾选）。`SignalGeneratorActivity`/`SignalGeneratorPanel` 把波形选择器放在频率下方，谐波次数为拖动滑块，奇数/偶数为多选复选框（都未勾选即静音），次数为 1 时禁用衰减与奇偶选项；`HarmonicSelectionRules` 保留跨波形切换的用户奇次/偶次意愿（不支持偶次的波形禁用并取消勾选偶次，切回支持它的波形恢复），半正弦的奇次复选框保持可用并用于选择基频；面板可通过右下角手柄同时调整宽度与高度（内容在变矮时滚动）并可折叠为单个按钮（大小由 `SignalWindowSizing`/`AppPrefs` 持久化），频率无效时停止播放；面板显示扬声器性能提示。`PcmStreamPlayer`（也供 `TunerTonePlayer` 使用）通过 `AudioTrack` 流式播放并带淡入淡出；调音器参考音目标约 −8 dBFS，`TunerTargetCentering` 让所选目标行保持居中。`LoudnessMeterActivity`/`LoudnessSession` 复用核心 `LoudnessMeter` 显示积分、400 ms 瞬时、3 s 短时、真峰值与 RMS，明确标注非认证；`LoudnessChartView` 在 30 秒窗口内叠加显示当前可见指标组的历史曲线（图例、空状态与无障碍描述）；打开时停止普通实时监听（录制中会停止并提示），返回主界面后恢复监听。`LoudnessSplOffset.displayOffset(enabled, splOffsetDb)` 在启用时返回钳制到 −200..200 dB 的偏移，关闭或非有限值返回 null；`shift(levelDb, offsetDb)` 作用于响度计中所有以 dBFS 为参考的读数（RMS 积分/瞬时/短时、真峰值、计权 Leq、L10/L50/L90）以及历史曲线与轴；LUFS/LU 响度、LRA 与峰值因数不受影响，显示偏移时图表标题切换到 `tools_loudness_chart_title_spl`（“约 dB SPL / LUFS”）。`LoudnessReadout.weightedPercentiles` 为 L10/L50/L90 三行统一标注一次单位：显示偏移时为 **dB SPL**，关闭时为 **dBFS**，三行均为占位符时不标单位。文件分析回放提供暂停/继续、±5 秒跳转、0.5×/1×/1.5×/2× 倍速与进度条：`ReplayCursor` 在 SPLG 流中按帧 seek，`ReplayPacer.setSpeed` 使跳步截止时间无突发、无空档，`ReplayPauseControl` 在跳步边界应用 seek/变速；`SplgReader.countFrames` 在存在 END1 尾部时提供总时长，未知时隐藏进度条。`AudioSourceAvailability` 与 `AudioInputFailures` 为设备检查和界面分类失败的音源与采集启动错误。
- 声学测量工具（Beta）：`Rt60Activity`、`RoomModesActivity`、`ThdActivity` 与 `OrderActivity`（配 `OrderSpectrumChart`）继承共享的 `AcousticMeasurementActivity`，并使用 `AcousticInput`（数值解析）、`AcousticCsv`（CSV 写出）与 `AcousticReadout`（数值格式化）；`Rt60Activity` 还应用 `Rt60Readout`（`MIN_R_SQUARED = 0.5`）：拟合的 EDT/T20/T30 在 R² 缺失、非有限或低于阈值时显示 **—**，并在表格下方把这些频段列为低置信度，而核心结果与 CSV 导出仍保留原始数值；四个 Activity 均以 `exported=false` 注册。每个页面都在名为 `AcousticCapture` 的守护采集线程上以 48 kHz（`LoudnessSession.DEFAULT_SAMPLE_RATE`）采集单声道 PCM16，点开始后请求 `RECORD_AUDIO`，并提供开始/停止、清空与导出 CSV；除下文 1.7.5 房间驻波激励外，自身不播放声音。暂停会停止采集并完成测量；返回键丢弃结果。无格式参数的说明串用 `getString(resId)` 读取并把 `%%` 还原为 `%`，不走 `String.format`；只有带参数的说明才走格式化路径，纯说明串中的字面 `%` 统一转义为 `%%`，因此 locale 的字面百分号不会再让页面崩溃（1.7.5 THD 说明串修复）。RT60 最多录制 10 秒，到 10 秒自动停止，并在 `Rt60Analysis` 守护线程上按倍频程分析 EDT/T20/T30；少于 0.5 秒的采集会以过短被拒绝。房间驻波在采集过程中送入 `RoomModeAccumulator`（默认 `RoomModeOptions`：16384 点 von Hann、50 % 重叠、20–300 Hz），停止时在 `RoomModesAnalysis` 守护线程上完成，并在 `RoomSpectrumView` 中显示平均谱及频率/电平/Q/带宽表；不足一个完整 FFT 帧会被拒绝。自 1.7.5 起房间驻波页面还有内置低频激励（`RoomExcitation`：20–300 Hz 的 `PinkNoiseRenderer`/`LogSweepRenderer`，经 `PcmStreamPlayer` 以当前媒体音量播放；不自动开始、不改变音量，随停止测量、暂停或页面销毁而停止）、**导出激励 WAV** 的 SAF 操作（`RoomExcitation.writeWav` → `WavCodec.writePcm16Mono`，带 `LIST INFO` 元数据，30 秒 48 kHz/16-bit 单声道，建议名 `spectralog-room-excitation-<timestamp>.wav`）、提示手机扬声器通常无法还原 200 Hz 以下声音的引导面板（建议耳机、外置音箱或把导出的 WAV 放到另一台设备播放），以及由 `RoomExcitationHint` 给出的不阻止测量的低频激励不足提示（至多 1 个模式且 20–120 Hz 中位电平比 120–300 Hz 低 6 dB 以上）。THD 最多录制 1 秒，输入基频不足 8 个周期会被拒绝，报告基频与 H2–H10 以及 THD/THD+N（% 与 dB），**加入扫频表**把当前点追加到最多 200 个点的扫频表；导出 CSV 写出扫频表。阶次分析逐帧以单个静态 RPM 计算互不重叠的 4096 点 von Hann 帧，RPM 来自手动输入或 20–500 Hz 内最强峰配合输入的发动机阶次，最多接受 600 帧（`MAX_FRAMES`，到达后自动停止并提示），显示最新帧的阶次谱与阶次/频率/电平表。导出通过 SAF `ACTION_CREATE_DOCUMENT`（`text/csv`，建议名 `spectralog-<kind>-<timestamp>.csv`），带 `# key: value` 元数据行、LF 行尾、`Locale.US` 小数与不可用值的空单元格；导出列见 [USAGE.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/USAGE.md)，算法见 [ALGORITHMS.md](ALGORITHMS.md) §10。
- 学习中心（离线文档）：`LearningCenterActivity`（继承 `LocalizedActivity`，纯平台 View）通过 `LearningDoc`/`LearningDocs` 的本地化标题与说明列出五份随应用打包的文档（README、USAGE、ALGORITHMS、ARCHITECTURE、FORMAT），并提供**在线仓库**卡片，用于仅保留在仓库中的 VALIDATION、DEVELOPMENT 与 TODO（`LearningDocs.onlineOnlyDocPaths`）。`ListView` 中可复用的 `BaseAdapter` 把 `MarkdownParser` 的块经 `buildLearningRows` 渲染为：标题（API 28+ 标记为无障碍标题）、段落、项目符号与编号列表、引用块、横向滚动的围栏代码块、分隔线、表格（三列以内以等宽单元格显示在 `LearningTableRowView` 圆角卡片中，卡片填满整行并统一绘制轮廓和分隔线；更宽的表格经 `LearningTable` 改为标签/数值行）、由后台线程解码并缓存于 8 MiB `LruCache` 的图片，以及行内代码、粗体、斜体与链接；纵向间距由 `LearningSpacing` 定义。`Slugger` 生成确定性锚点（转小写、去 HTML 标签、去除标点/符号但保留 `-` 与 `_`、保留 CJK、重复标题加 `-1`/`-2` 后缀），并忽略代码围栏内的 `#` 行；工具栏的**目录**按钮列出当前标题并跳转到所选锚点。`EXTRA_TEXT_ASSET` 使 Activity 脱离文档库、以阅读器单独打开 `LICENSE`/`NOTICE` 文本（标题改为对应名称、隐藏**目录**，返回键直接关闭）。`LearningDocs.resolveLink` 按仓库布局解析相对 Markdown 文档、锚点、图片与 `LICENSE`/`NOTICE`：文档、锚点、图片与文本资源在应用内打开，`http`/`https` 交给 `ACTION_VIEW`，无法解析或不安全的链接显示提示。阅读在单线程执行器上异步进行并带世代令牌；每份文档保留滚动位置，返回键沿文档历史回退，系统返回在 API 33+ 使用 `OnBackInvokedCallback`、低版本回退到 `onBackPressed`。应用语言为中文时文档库选择中文文档，否则选择英文文档，本地化文件缺失时回退英文；指向具体文件的链接打开其指明的语言版本。`SettingsHelpLinks` 将全部 60 个设置 id 映射到文档及中英文锚点；**?** 帮助对话框的**查看章节**按钮打开对应章节，未映射时回退到使用指南开头。该 Activity 以 `exported=false` 注册并使用应用主题，工具栏与文档库行保留 48 dp 触控目标。
- 导航、视图保留与尺寸：`BackNavigation.decide` 按黑屏 → 信号发生器浮层 → 回放 → 调音器 → 应用的顺序消费系统返回键（`EXIT_BLACKOUT`、`CLOSE_SIGNAL_GENERATOR`、`EXIT_REPLAY`、`EXIT_TUNER`、`EXIT_APP`）。`SignalWindowSizing` 定义悬浮面板的最小/默认尺寸（默认宽 320 dp、最小宽 240 dp、最小高 120 dp、默认高为可用高度的 62% 且上限 560 dp、边距 10/56/24 dp、标题 44 dp、手柄 32 dp）。`SpectrumHoldPolicy` 以 `SpectrumHoldKey(analysisMode, FrequencyGrid)` 作为最大保持的键，其中网格取 `frame.provenance?.grid ?: FrequencyGrid.of(frame)`（`FrequencyGrid` 为 `UniformFft(sampleRate, fftSize, binCount)` 或 `BandCentres(frequenciesHz)`）；快照记录该归属，因此切换分析模式或更改采样率、FFT 大小、Constant-Q 每倍频程频点数会重置最大保持，而仅改变 dB 范围、窗函数或 CQT A4 基准（只缩放或重标标签，不改变网格）会保留它。`PeakLabelLayout.labelLimit(plotWidthPx, density, requested)` 大致每 110 dp 绘图宽度给出一个峰值标签，且不少于最强的两个；`needsLeader(dotY, labelTop, labelBottom, dotRadius, labelGap)` 在标签无法紧邻圆点时增加带钳制锚点的细引线，圆点障碍按标签间距收缩以保持引线可见。`DisplayStateHandoff`/`DisplayStateHandoffStore`（单槽，只消费一次）在 Activity 重建（如从 SAF 文件选择器返回）时携带视图映射、最大保持快照、`WaterfallHistory` 与 `CaptureHistoryKey`，`keepsDisplayRangeOnResume` 仅在设置未变化时保留范围。`CurveExport` 通过从 `# exported_at:` 减去经过偏移（`wallClockTimestampMs`）得到人类可读的墙钟 `# frame_time:`，而帧时间戳仍为单调 uptime；`# exported_at:` 保留。`SpectrumGridCache` 按模式标注频率轴（FFT 通用网格、1/3 倍频程 31 个 IEC 标称中心、Constant-Q 的 C0–C11 音名，`f = A4·2^((midi−69)/12)`），保留 8 dp 避让，并把模式与 A4 基准纳入缓存键。`SettingsAvailability` 隐藏不适用于当前模式的控件（FFT 大小、窗函数与去直流仅 FFT；`CQT_BINS_PER_OCTAVE` 与 `CQT_A4_REFERENCE` 仅 Constant-Q）；`ConstantQ.SUPPORTED_BINS_PER_OCTAVE` 为 12/24/48（默认 24），`ThirdOctave` 中心与 Q 由 IEC 61260-1 固定，A4 基准（400–480 Hz，默认 440）只移动 CQT 音名标签。
`MainActivity.enterBlackout()` 仅在录制中且非调音器模式时可用。它显示全屏纯黑遮罩，把 `screenBrightness` 设为 0 并保持 `FLAG_KEEP_SCREEN_ON`，同时隐藏状态栏与导航栏：API 30+ 使用 `WindowInsetsController.hide(WindowInsets.Type.systemBars())`、`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE` 并清除浅色栏外观；API < 30 使用旧版沉浸标志。保存并设置刘海模式（API 28+ `SHORT_EDGES`；API 30+ `ALWAYS`）；黑屏期间重新获得焦点会再次隐藏系统栏。点击遮罩、按返回键、暂停、停止、`onDestroy` 或进入调音器模式都会退出并恢复亮度、刘海模式与系统栏；除非会话本身停止，采集继续进行。每台设备首次进入可能出现一次性系统“全屏显示”确认：第一次点击会关闭该提示而不唤醒，随后点击才会唤醒。黑屏仍不是屏幕锁。
- 调色板定义集中在 `ColormapData`（256 级 RGB 表）与 `Palettes`（配色索引与共用入口），供两条渲染路径共用。可用配色：Viridis、Magma、Inferno、Plasma、Roseus、Roseus（reversed）、Grayscale；**默认深色主题使用 Roseus，浅色主题使用 Roseus（reversed）**。Viridis、Magma、Inferno、Plasma 来自 mpl-colormaps（CC0，Nathaniel J. Smith、Stefan van der Walt，Viridis 另含 Eric Firing）；Roseus 为 MIT，Copyright (c) 2021 Myungchul Keum；许可详情见 `NOTICE`。 GL 渲染线程在锁下快照调色板输入，复用线程私有的 768 字节直接调色板缓冲与可复用 `IntArray(768)` RGB 缓存，仅当配色或 dB 范围实际变化时重传；EGL 上下文重建时失效并重新上传。瀑布历史推入复用 512 字节行暂存，Canvas 仅在真实调色板输入变化时重映射；`waveformRing.copyOf` 保持不变。

### 5.4 原生 FFT

- 内置 **PFFFT v1.3.2**（`vendor/pffft`，见 `NOTICE` 与其 `LICENSE.txt`），通过 JNI 暴露与 `FftEngine` 等价的接口（打包输出布局见 3.3）。
- 构建：CMake 4.4.5 / NDK 30.0.16248370，ABI 为 `arm64-v8a`、`armeabi-v7a` 与 `x86_64`（`app/build.gradle.kts` 的 `ndk.abiFilters`，打包为单个 universal APK），C++ 静态 STL（`-DANDROID_STL=c++_static`），优化参数：`app/build.gradle.kts` 的 `cppFlags` 传入 `-O3 -ffast-math`，`app/src/main/cpp/CMakeLists.txt` 亦对目标设置 `-O3`。
- 原生库源码位于 `app/src/main/cpp/`：`CMakeLists.txt` 构建 `spectralog_fft` 共享库（`pffft_jni.c` + `vendor/pffft/src/pffft.c`、`pffft_common.c`），由 `app/build.gradle.kts` 中的 `externalNativeBuild.cmake` 指向；Kotlin 侧为 `fft/NativeFft`（实现 `FftEngine`、`AutoCloseable`）与 `fft/PffftNative`。
- 运行时若原生库加载失败或引擎尺寸不支持，回退到 `JTransformsFft`，保证 JVM 测试与设备行为一致。

### 5.5 SAF 导入导出

- 导入 / 回放：通过 `FilesActivity` 的 SAF 选择器选取文件；`Imports.importDocument` 把文件复制到采集目录（文件名经清理并保证唯一）后交给回放。回放输入：SPLG、WAV / RF64（`WavCodec.import`），以及 MP3 / M4A / AAC / FLAC（`AudioDecode` 经 `MediaExtractor` + `MediaCodec` 解码）；WAV 与解码输入先转为单声道 PCM16 SPLG，转换得到的输入会经过 `ReplayCache`。
- 导出：在“文件”中可对 CSV 条目打开只读滚动预览对话框（最多前 200 行或约 120,000 个字符，并提示截断）。把 SPLG 捕获经 `WavCodec.export` 导出为 WAV、直接把 SPLG 文件复制到用户选择的位置、通过 `SessionArchive` 导出会话 ZIP（可带 CSV 伴随文件、Markdown 报告及在“文件”导出对话框中选择的可选截图），或在设置启用扩展统计后通过 `ExtendedStatsCsv` 导出扩展统计 CSV；每秒实时 CSV 保持不变，扩展分析只在用户显式导出时执行。声学测量工具通过 `AcousticMeasurementActivity.exportCsv` 单独导出结果 CSV（`ACTION_CREATE_DOCUMENT`、`text/csv`，建议名 `spectralog-<kind>-<timestamp>.csv`），内容由 `AcousticCsv` 构建。
- SAF URI 处理：`SafUris.isAllowed` / `SafUris.isAllowedDocumentUri` 要求 `content` scheme 与语法有效的 authority，才会允许设置页麦克风校正导入、“文件”页导入/导出/截图、`ExportOperations`、`AcousticMeasurementActivity.exportCsv` 与 `Playback.Imports` 的持久授权调用。`SafUris.openInput`、`SafUris.openOutput` 与 `SafUris.openAssetFileDescriptor` 集中封装上述流程的全部 `ContentResolver` 打开调用：每个 helper 都会再次校验 URI，拒绝空路径与规范化后以 `/data` 开头的文档路径，然后再打开提供方流或描述符。被拒绝的 URI 会作为无效输入或提供方错误报告，不会到达 resolver。罕见自定义 authority 与设备上的选择器流程仍待验证。
- 活动输出文件：`AnalysisSession` 发布当前打开的 SPLG/当前段与 CSV 配套文件的规范化路径，合并各工作线程的集合并通知 `FilesActivity`。文件行把活动输出标为“正在写入”并禁用导出/删除操作；每次操作前重新检查当前活动集合和行、对话框或 SAF 选择器打开时记录的文件身份（规范化路径、大小、修改/创建时间与文件键），导出执行线程也会再检查。该保护是检查-执行式校验，不是文件系统锁；界面、SAF 与元数据路径仍待设备验证。
- 可恢复文件操作：导入与导出先写入私有临时文件，在发布前校验 SPLG/WAV/CSV 内容与帧数，导入以不冲突名称发布，并区分取消、空间不足、访问失败、源文件变化、源文件损坏、不支持、提供方与截图错误，给出可操作的重试提示；只清理本次操作创建的临时文件与孤立的零字节目标。回放缓存命中会完整校验，损坏项会重建；活动文件检查保持有效。设备上的 SAF 提供方、授权过期与进程终止行为仍待验证。
- 只读分析对比：SPLG 行的**比较分析设置**操作会校验文件，在只读对话框中把存储的可选分析元数据与当前设置进行比较，并标注未知或不适用字段；它从不写入文件或应用设置。设备对话框与 SAF 路径仍待验证。
- 完整性检查：SPLG 行的**完整性检查**操作在 `FileTaskRunner` 上顺序运行 `SplgFormat.verify`，报告完整、存在可验证前缀、没有可用音频或读取失败，并给出有效帧数、时长、结束标记状态与已知错误偏移；通过 `VerifyResult.readFailure` 区分 I/O/权限读取失败与内容损坏。操作开始前及得到结果后都会重新检查活动/缺失/过期身份，页面销毁后丢弃结果，读取失败可重试，列表与启动时不扫描文件。设备对话框、SAF 与权限丢失路径仍待验证。
- 另存恢复副本：当**完整性检查**发现存在可验证前缀且至少有一个完整音频块时，“文件”页提供**保存恢复副本**。确认对话框会说明保留的帧数、时长以及其余部分为何被舍弃（块损坏、结束标记缺失/不匹配或末尾多余字节），绝不跨过损坏块拼接，也不复制 CSV。恢复操作只把本次独占的临时路径传给 `SplgFormat.repair`，严格校验副本与解码帧数，并重新核对活动/缺失/过期身份后以不冲突的新名称发布；原文件与无关文件保持不变。设备对话框与 SAF 路径仍待验证。
- 异步文件列表：`FilesActivity` 在独立守护执行器上加载采集目录，并通过 `ListView`/`BaseAdapter` 复用行视图；目录扫描、扩展名过滤、元数据与身份读取及按最新优先排序都在后台完成。单调请求令牌会拒绝已取消或已被取代的结果，回调更新列表前也会检查生命周期与令牌状态。行与操作保留捕获到的 `File` 与 `FileIdentity`（绝不依赖列表位置），活动文件保护保持有效，并通过行键与视图键尽力恢复键盘/无障碍焦点。设备上的滚动、TalkBack 焦点与滚动后删除仍待验证。工具栏以 48 dp 的 **←** 返回控件开头（无障碍描述为 `tools_back`），点击结束该 Activity；标题单行并省略超出部分。
- 设置项（音源、采样率、测试信号、分析模式、FFT 大小、窗函数、间隔、去直流、滤波器预设或自定义滤波（类型、频率、Q）、频谱平均模式/帧数/时间常数、对数/线性轴、最大保持、峰值、谐波、响度方法、显示响度、调音器读数、示波器、峰值数量、瀑布图时间跨度、配色、主题（`appTheme`）、峰值追踪与追踪谐波（仅界面）、统计窗折叠状态（`statsWindowCollapsed`）、保持屏幕常亮、触发式录制（阈值、预卷、后卷）、分段采集（时长、大小、保留数量）、仅采集、SPLG 编码、回放缓存数量、信号发生器面板宽度/高度、每倍频程频点数与 A4 基准频率）由 `AppPrefs` 持久化，`SettingsActivity` 提供界面；设置界面还显示窗函数与配色预览以及窗函数指标（相干增益、ENBW）。设置界面默认以简单模式打开；调音器模式从主界面的工具对话框进入。录制设置显示存储参考：单声道 PCM16 载荷的十进制 MB（每十分钟与每小时）、实际保存卷的可用空间（外部应用文件或内部回退），并说明 Deflate、触发/仅 CSV/无输出、保留策略、MiB 分段上限与块级超量，以及可用空间仅供参考；估算在进入页面或相关设置变化时刷新，且从不触发删除。

### 5.6 构建配置

- `app/build.gradle.kts`：`compileSdk 37.2`（`compileSdk = 37` 加 `compileSdkMinor = 2`）、Build-Tools `37.0.0`、`targetSdk 36`、`minSdk 26`、JVM target 17；debug 构建带 `applicationIdSuffix = ".debug"` 与 `versionNameSuffix = "-debug"`，并包含 LeakCanary 2.14；release 开启 R8 压缩与资源收缩（`isMinifyEnabled = true`、`isShrinkResources = true`）。应用内语言支持由 `resourceConfigurations` 与 `app/src/main/res/resources.properties` 经 `generateLocaleConfig` 生成。release 构建带有 `<memory-budget>` 清单（前台/可感知/后台为 256/192/128 MiB），`SpectraLogApplication` 通过 `MemoryBudgetCompat` 注册超预算监听；debug 构建不带预算，也不注册。release 签名读取四个 `SPECTRALOG_KEYSTORE*` 环境变量或仓库根目录被忽略的 `keystore.properties`（`storeFile`、`storePassword`、`keyAlias`、`keyPassword`）；完全无签名配置时 release APK 未签名（不回退 debug 签名），配置不完整或无效会使构建失败。`:app:signReleaseV31V32` 使用 Build-Tools 37.0.0 的 `apksigner` 对 K0 输出追加 APK Signature Scheme v3.1（C1 lineage）与 v3.2（C2 + ML-DSA PQC1 混合 lineage）签名，写出 `app-release-v31-v32.apk`；它通过 `SPECTRALOG_HYBRID_BUNDLE_DIR` 或 `keystore.properties` 的 `hybridBundleDir` 指向混合密钥包。详情见 [DEVELOPMENT.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/DEVELOPMENT.md)。
- `syncLearningDocs`（`app/build.gradle.kts` 中的 `SyncLearningDocsTask`）在每次构建时把仓库中的 `README.md`、`README.zh-CN.md`、`LICENSE`、`NOTICE`、`docs/**/*.md` 与 `docs/images/**` 镜像到生成资源目录 `learning/` 下（保留仓库路径），并通过 `androidComponents.onVariants` 注册为生成 assets 来源，因此每次构建都会打包最新文档，仓库中不提交生成的副本。
- AGP 9.5.3、Gradle 9.9.4、Kotlin 2.4.21；`:app` 使用 AGP 内置 Kotlin，`:core` 使用 `kotlin.jvm` 插件。
- 全局 Gradle 配置：`org.gradle.caching=true`、`org.gradle.configuration-cache=true`、`android.useAndroidX=true`、`android.nonTransitiveRClass=true`、`kotlin.code.style=official`。

## 6. 测试与验证策略

- JVM 侧：`:core:test`（397 个测试，36 个套件）覆盖窗函数/分析仪校准、频谱功率/指数平均、1/3 倍频程与 Constant-Q 频带校准（含非均匀帧的映射、峰值与底噪）、显示映射、峰值与峰值置信度、电平统计、滤波、响度计量与真峰值（含间采样峰值与多声道权重）、A/C/Z 计权统计、包络调制谱、谐波族候选、峰值跟踪、事件检测、麦克风修正曲线、示波器触发选择/测量/时间基准、SPLG 往返与损坏恢复以及标志/严格校验/修复、异步周期同步与关闭时落盘（`SplgWriterSyncTest`，9 个测试）和可选元数据（含源文件信息）、WAV/RF64 导入导出以及 GUID 校验、严格截断与 LIST/INFO、确定性会话归档 ZIP/报告、CSV 输出（含带版本扩展统计 CSV）、YIN 音高检测、轻量调音器音高分析（参数范围、抽取、5–10 Hz 周期、阈值分级）与测试信号频谱（`SignalToneGeneratorTest`、`SignalFilterTest`），以及基线兼容性、部分频谱限制、声学分析器（RT60、房间驻波、THD/THD+N 与阶次分析）。`:app:testDebugUnitTest`（1181 个测试，107 个套件）覆盖信号发生器面板尺寸（`SignalWindowSizingTest`）、视图/最大保持保留（`SpectrumHoldPolicyTest`）、返回顺序（`BackNavigationTest`）、谐波选择规则（`HarmonicSelectionRulesTest`）、首次引导流程、提示门控与旧标记迁移（`OnboardingTest`，25 个测试）、设置层级与默认值（`SettingsModeTest`、`ConfigSlotTest`）、输入路由/声道选择与立体声解交错（`InputSelectionTest`、`CaptureInputResolverTest`、`StereoChannelReaderTest`）、引导式频响校准与数学（`FrequencyResponseWizardTest`，47 个测试）、监听 HUD 行可见性、录制计时与暂停状态（`MonitorHudTest`，25 个测试）、示波器数值格式化、频谱变换数学（含极端双指缩放与无效缩放参数边界）、会话 UI 状态/StateFlow 更新、会话阶段/通知/输出计划报告、非阻塞工作线程等待、部分 AudioRecord 读取补齐、自适应 dB 范围、单轴手势锁定、调音器读数格式化、调音器模式状态/可见性与选项独立性、归档截图文件命名、触发式录制预卷/后卷门控时序、分段采集轮转/保留、后台逐秒 CSV 统计（`SegmentCsvAsyncTest`，7 个测试）；`WaterfallAlignmentTest` 覆盖横轴映射变化、垂直参数保留历史、空历史、Log/线性切换、双击复位与手势取消，以及新行与光标列一致。 `WaterfallPaletteTest` 覆盖单行 256 项 RGB 调色板表等价性、可复用 GL 调色板缓冲与 RGB 缓存、仅在实际配色或 dB 范围变化时标脏、上下文重建重传与历史行暂存复用。`PcmHopReaderTest` 覆盖有序部分/零/负数 AudioRecord 读取与整跳累积；`BenchmarkTest` 覆盖基准设置快照、用例去重与顺序、有效时长、标注和取消。`SegmentRotationTest` 覆盖分段边界写入顺序、仅保留一段以及下一段打开失败。`ReplayPacingTest` 覆盖绝对样本时钟回放截止时间、假时钟下的处理延迟与取消、44.1 kHz 舍入、尾部不足一跳以及独立的抖动/节奏误差指标。`LiveDisplayCheckTest` 覆盖启动条件、阶段时长与首个有效帧超时、预热与迟到样本排除、重复绘制去重、窗口首尾间隔、处理 p95/超时、写入计时、固定缓冲截断、失效与重启。`SessionReportingTest` 覆盖派生的会话阶段、通知、输出计划、校验、权限处理、触发转换与熄屏配置保持；`SessionUiStateStoreTest` 覆盖 StateFlow、回放暂停状态与触发阶段默认值。`PerformanceActionTest` 覆盖可见目标上限与刷新率未知处理、阈值边界、判断顺序、FFT 间隔选择、绘制间隔跟踪、警告滞回与共享证据映射。`ActiveFilePolicyTest` 覆盖规范化文件身份、活动输出集合、缺失/过期/替换文件与操作拦截顺序；`SegmentRotationTest` 另覆盖轮转期间活动 SPLG/CSV 的发布。`LearningCenterTest`（23 个测试）覆盖确定性标题锚点（CJK、重复标题、标点与围栏中的 `#` 行）、Markdown 块级/行内解析（列表、代码跨度内含竖线的表格、引用、分隔线、围栏代码、换行、内联图片标签与 HTML 标签的安全处理）、文档目录与语言回退、相对/站内/外部/不安全链接解析、`LICENSE`/`NOTICE` 处理、真实文档的全部链接可解析、全部 60 个设置 id 对应有效的中英文锚点，以及十个语言目录的 `learning_*` 字符串键集合一致。
- 核心单谱线漂移试验：`PeakDriftTrialTest`（7 个测试）在种子固定合成信号（48 kHz/4096 点 von Hann/1024 样本跳步，200–4000 Hz 前 8 个峰值）上记录静止单音与扫频的频率/斜率误差、交叉峰身份、短时缺口失锁/重捕、样本时间驱动的漂移、关联耗时与噪声抖动；试验仅保留结论；核心 `PeakTracker` 在慢速交叉后可能无提示跟随另一分支而非结束跟踪，因此 1.7.3 的应用层跟踪器加入了显式 `HOLDING`/`LOST` 状态与有界搜索窗口。
- 核心声学分析器（1.7.4）：`Rt60AnalyzerTest`（13 个测试）覆盖倍频程滤波、Schroeder 衰减积分、尾部噪声补偿、衰减起点自动检测、EDT/T20/T30 拟合与 R²、信噪比/阈值与斜率拒绝以及 10 秒分析上限；`RoomModesTest`（13 个测试）覆盖 Welch 16384 点 von Hann 50 % 重叠平均、频点宽度与段数、第 10 百分位噪声底、突出度与高于噪声电平过滤、抛物线频率插值、−3 dB 带宽/Q 与分辨率受限标记、排序与 20 个模式上限；`ThdAnalyzerTest`（15 个测试）覆盖最小二乘基频拟合、精确谐波频率上的平顶窗 H2–H10 幅度、百分比与 dB 的 THD 与 THD+N、8 周期下限、不可测回退、直流偏移与扫频表排序；`OrderAnalysisTest`（12 个测试）覆盖阶次/频率与 RPM 换算、主峰 RPM 估计、均匀 FFT/全谱/频点数帧门控、PEAK、PEAK_INTERPOLATED 与 BAND_POWER 电平、30–60000 RPM 范围、累加器顺序/重置与 CSV 输出。设备麦克风采集、真实房间与实体机械仍待验证。
- 应用音源身份：`AudioSourceIdentityTest`（18 个测试）覆盖首选初始化、仅在初始化/检查失败时回退 `DEFAULT`、`start()` 失败不重试、句柄释放、测试信号与未知音源、身份约束（含请求/初始化的路由与声道及回退/确认标记），以及状态/元数据一致；真实设备上的 AudioRecord 预设、路由与声道接受及回退行为仍待验证。
- 应用输入路由与声道选择：`InputSelectionTest`（10 个测试）覆盖路由 id 与重名标签规范化、立体声能力、可用声道选项与回退到单声道；`CaptureInputResolverTest`（15 个测试）覆盖跨声道、路由与音源预设的尝试顺序、仅初始化失败时重试、`start()` 失败终止、句柄释放，以及请求/观察路由的确认与回退；`StereoChannelReaderTest`（11 个测试）覆盖左/右声道提取、跨读取暂存、部分/零/负读取与单声道转换。平台路由报告、不同厂商的立体声行为以及立体声声道到物理麦克风的映射仍待验证。
- 应用存储估算：`StorageEstimateTest`（15 个测试）覆盖十进制 MB 与 MiB 运算、按大小轮转的块级超量、Deflate/触发/仅 CSV/无输出行、保留数量含当前段、可用空间查询失败与内部回退；设置界面布局、语言小数分隔符与设备 `StatFs` 路径仍待验证。
- 应用基线兼容性：`BaselineContextTest`（13 个测试）与 `BaselineCompatibilityTest`（6 个测试）覆盖产生帧的会话上下文与实际网格、过期/无来源帧、FFT 与频带模式比较规则、回放采样率不同于麦克风设置、滤波/有效跳步/平均/麦克风校正标识、仅显示设置变化、恢复兼容与自减为零；设备界面、真实回放/麦克风接线与回放期间的实时麦克风校正变化仍待验证。
- 应用文件操作恢复：`FileOperationsTest`（9 个测试）与 `ReplayCacheTest`（6 个测试）覆盖失败分类、暂存导入/导出校验、不覆盖已有文件的发布、孤立零字节目标清理，以及回放缓存完整校验与重建；设备上的 SAF 提供方、授权过期与进程终止行为仍待验证。
- 应用回放暂停：`ReplayPauseTest`（14 个测试）覆盖在下一跳边界暂停且不发布新帧或不推进样本时间、恢复时无追赶式突发、首跳暂停、取消/释放/中断以及计时起点平移；`SessionUiStateStoreTest`（10 个测试）覆盖 `replayPaused` 的推导、在 REPLAYING 之外忽略该状态以及独立的状态发射。设备界面、真实回放时序与暂停工作线程行为仍待验证。
- 应用成对实时实测：`PairedTrialTest`（20 个测试）覆盖首次检查、未改选项、修改多项与条件不匹配时的独立结果、仅改单个选项（有效间隔、FFT 大小或显示层）的比较、改前与改后的更新率/间隔/超时与分辨率/节奏摘要、刷新率容差与 FFT 间隔上限、中断后的链条断开、再次修改设置后仍恢复上一取值、可见时零绘制与一次长停顿、6% 占用率时的显示层建议，以及复用共享决策函数。设备上的对话框、恢复/确认/重启流程与翻译字符串仍待验证。
- 应用采集分析元数据：`CaptureMetadataTest`（10 个测试）与 `SplgAnalysisComparisonTest`（8 个测试）覆盖模式/跳步/FFT/滤波/平均生成、省略不适用字段、旧文件处理和只读录制时/当前对比；`SplgMetadataTest`（27 个测试）与 `SessionArchiveTest`（12 个测试）覆盖元数据编码与归档报告。文件对话框与 SAF 行为待验证。
- 应用按需完整性检查：`IntegrityCheckTest`（7 个测试）覆盖完整、可验证前缀、没有可用音频与读取失败分类、有效帧数/时长/结束标记报告、失败偏移、读取失败与内容损坏的区分、合法空文件以及活动/缺失/过期行资格；`SplgStrictTest`（18 个测试）覆盖读取失败时原字节不变与 256 块流式校验。设备对话框、SAF 与权限丢失路径仍待验证。
- 应用恢复副本：`RecoveryOperationsTest`（17 个测试）覆盖可验证前缀的开放资格、保留/舍弃说明、副本严格校验与解码帧数、不冲突发布、失败清理、活动/缺失/过期保护以及保持原文件不变；文件对话框与 SAF 路径仍待验证。
- 应用无障碍：`AccessibilityStepsTest`（10 个测试）覆盖框选动作、对数/线性频率步进与钳位、缩放上下限与单调性、选择钳制、光标比例、5–3600 s 时间跨度翻倍/减半、瀑布高度 20–70%、最近的 2 ms 示波器时间基准及频率/电平格式化。真实视图的焦点顺序、TalkBack 朗读、320 dp/200% 字号、横竖屏、主题及翻译字符串仍待验证。
- 应用复制读数：`ReadingCopyTest`（11 个测试）覆盖光标与最近插值峰值、绝对电平与基线差值读数、不兼容基线、无效/无来源/过期/超出范围帧、频带模式、当前快照令牌检查、页脚/峰值数字格式与载荷文本。设备上的按钮与对话框布局、剪贴板确认、TalkBack 与语言切换仍待验证。
- 应用频段功率：`BandPowerReadingTest`（23 个测试）覆盖内部频点选择、48 kHz/4096 矩形窗下 1500 Hz 0.25 参考给出约 −15.05 dBFS、第二个等功率频点增加约 3.01 dB、包含端点的频点中心、实际边界、非有限电平、窗函数/ENBW 处理、DC/奈奎斯特/非法范围/频带帧/过期/无来源拒绝、NO_LEVEL 处理与 RMS 格式化。设备上的选区、确认/结果对话框与 TalkBack 行为仍待验证。
- 应用配置槽位：`ConfigSlotTest`（35 个测试）覆盖槽位序列化往返、带版本的容错解码与默认值、重名/重复 ID 处理、保存/应用/重命名/删除结果、脏状态、校准引用、录制/回放切换策略、响度关闭/Save CSV 开启默认与缺键/显式覆盖、输入路由/声道槽位持久化与旧版槽位默认值、旧瀑布图背景槽位被忽略且不重写键以及恢复默认的录制/回放保护。设备上的槽位管理对话框、页脚/指示器渲染、翻译字符串与重启流程仍待验证。
- 应用触发阈值预检：`TriggerPreviewTest`（14 个测试）覆盖安静背景、单次脉冲、持续单音与阈值附近波动；相同 PCM 下与 `TriggeredCaptureGate` 判定一致；包含阈值的相等比较；预录/后录假想音频与片段合并；跳步时长依赖；自动停止；重叠提示；空/非法输入的防御处理；以及设置跳步公式。设备界面与预检流程已在 API 37.2 模拟器上验证（安静与超阈值结果、自动停止、不创建文件且不改设置）；真机音频、无障碍与翻译字符串仍待验证。
- 应用 SAF URI 校验：`SafUrisTest`（3 个测试）覆盖合法 content authority，并拒绝非 content、空与格式错误的 scheme/authority；`SafUris.openInput`/`openOutput`/`openAssetFileDescriptor` 在打开提供方流前拒绝空路径与规范化后以 `/data` 开头的文档路径，GitHub CodeQL 的 content URI 解析告警已修复。文档选择器导入/导出流程已在 API 37.2 模拟器上验证；罕见自定义提供方仍待验证。
- 应用硬件能力检查：`CapabilityCheckTest`（36 个测试）覆盖首次启动提示/跳过记忆、权限拒绝分类、每个音源预设的成功/回退/失败、每个采样率拒绝、原生 FFT 可用性/初始化失败、存储目标/可用空间结果、通知/亮屏/显示行、仅模拟器分类、报告顺序与下一步而不修改设置；设备探针与真实界面已在 API 37.2 模拟器上验证（仅模拟器分类、权限拒绝与授权状态、跳过与重跑）；真机音频探针与翻译字符串仍待验证。
- 应用校准向导：`CalibrationWizardTest`（43 个测试）覆盖严格 CSV 校验（空文件、超大、非法 UTF-8、表头列数、未知列、不支持的单位、解析失败与频率范围）、预览点、覆盖范围、SHA-256 与曲线构造、一次性应用与取消；声校准器/声级计参考边界、计权规则、测量门槛（时长不足、无计权电平、削波、余量不足、过低、不稳定与偏移越界）与偏移计算；以及不修改设置的向导状态流。设备选择器/界面、实时麦克风测量、权限、旋转与翻译字符串仍待验证。
- 应用 1.7.3 新增：`ThemeModeTest`（7 个测试）覆盖四档主题在系统夜间模式下的解析、`forcedNight`、编解码与纯黑颜色映射；`PeakTrackerTest`（1.7.5 手动目标选择后为 20 个测试，最初 18 个）覆盖 ±max(3.5%·f, 15 Hz) 锁定窗口、邻峰更强时仍留在原峰、最多 12 帧/600 ms 的 `HOLDING` 与随后 `LOST`、Hz/s 变化率、轨迹保留/缺口与离开可见范围，以及目标仅能由点选指定；`PeakTrackTextTest`（6 个测试）覆盖按 A4 基准的音名与 Hz/s 格式；`PeakTrackOverlayTest`（5 个测试）覆盖 2×–5× 谐波次数与叠加层几何；`WaterfallJitterFillTest`（6 个测试）覆盖不超过 1.5× 基础间隔时复制上一行、更长缺口保留空行；`LoudnessSplOffsetTest`（5 个测试）覆盖偏移关闭、钳制与平移；`DialogButtonRulesTest`（3 个测试）覆盖正/负/中性角色映射。`SettingsModeTest`（16 个测试）现计数 60 个设置 id（新增主题），`QuickParamsTest`（23 个测试）覆盖随模式变化的行与仅界面开关，`MonitorOverlayTest`（24 个测试）覆盖默认折叠、记住的退出状态、窄主机行内边距/滚动上限与记住的拖动宽度，`SpectrumGridCacheTest`（9 个测试）覆盖 CQT 频率小字，`AutoDbRangeTest`（40 个测试）覆盖阻尼与调整提示，`LoudnessReadoutTest`（6 个测试）覆盖偏移后的响度读数，`FrequencyResponseWizardTest`（47 个测试）覆盖逗号/点号小数解析。
- 后台 CSV 统计：`SegmentCsvAsyncTest`（7 个测试）覆盖 CSV 写入器卡住时 `SegmentWriter.afterHop` 不阻塞采集线程、队列中的行保持格式顺序与采集时间戳、64 行队列满时丢弃新行而不阻塞采集、`close()` 等待在途与排队行写完再关闭、工作线程写/关闭失败不传播到采集线程，以及关闭后释放 CSV 句柄并结束工作线程。
- 应用声学工具与 1.7.4 观察项修复：`AcousticCsvTest`（5 个测试）覆盖四个导出的元数据、表头与数字格式；`AcousticInputTest`（8 个测试）覆盖基频/RPM/发动机阶次解析、逗号小数与范围检查；`AcousticReadoutTest`（5 个测试）覆盖占位符与精度格式化；`AutoRangeRestartPolicyTest`（4 个测试）覆盖录音起停、暂停/继续、权限授予、视图重建与网格变化下的 KEEP/HOLD_RANGE_RESET_STATS/RESET 决策；`WaterfallHistoryCacheTest`（7 个测试）覆盖两项上限下的暂存、替换、丢弃最旧与清空；`SpectrumHoldPolicyTest`（16 个测试）覆盖分析模式/频率网格的保持键与快照归属；`PeakLabelLayoutTest`（15 个测试）覆盖 110 dp 标签预算、至少两个标签与引线决策/钳制；`MonitorOverlayTest`（24 个测试）覆盖窄主机行内边距、90 % 窄主机滚动比例、160 dp/宿主−16 dp 钳制与记住的拖动宽度；`LoudnessReadoutTest`（6 个测试）覆盖 L10/L50/L90 共享的 dBFS/dB SPL 单位，`Rt60ReadoutTest`（6 个测试）覆盖 R² 展示阈值、低置信度频段列表以及 CSV 导出保持不变。四个 Activity 及其实时麦克风/SAF 流程仍待真机验证。
- 1.7.5 房间激励与手动峰值追踪：`RoomExcitationTest`（7 个测试）覆盖 20–300 Hz 粉红噪声渲染器（非静音、有界、确定性、限带）、对数乒乓扫频（频率变化、连续性、边界）、30 秒默认 WAV 时长、`writeWav`（48 kHz/16-bit 单声道 PCM 及长度）与 `wavFileName`；`RoomExcitationHintTest`（4 个测试）覆盖至多 1 个模式且 20–120 Hz 中位电平比 120–300 Hz 低 6 dB 以上的阈值、不可用测量被拒绝与非有限频点被忽略；`PeakTrackerTest`（20 个测试）覆盖不自动锁定/重捕的 `SEARCHING`/`LOST` 状态、点选吸附到 ±max(5 %, 25 Hz) 内局部峰（以及回落到最近频点）、重定位、无效输入拒绝、±max(3.5 %, 15 Hz) 锁定窗口、12 帧/600 ms 保持超时、可见范围缩放/平移丢失、时间戳缺口、轨迹保留与重置；`PeakTrackOverlayTest`（5 个测试）覆盖瀑布时间跨度映射与轨迹投影；`PeakTrackTextTest`（6 个测试）覆盖音名、带符号变化率格式化、2–5 次可见谐波阶次与谐波频率；`AcousticStringsTest`（3 个测试）检查十个 locale 的纯说明串在零参数格式化路径下不会崩溃（XML 仅 LF、无未转义字面 `%`、纯文本与格式化结果一致），验证带参数的 R² 占位符会被替换，并要求 THD 说明串转义字面百分号。设备播放、SAF 导出与点选交互仍待真机验证。
- 应用引导式频响校准：`FrequencyResponseWizardTest`（47 个测试）覆盖 250–8000 Hz 的 1/3 倍频程计划与采样率限制、摆位确认、逐频段参考读数与参考 CSV 覆盖、参考边界与极差、测试音时间线与频段帧采集、削波/余量/电平/信噪比/稳定性/帧数门槛、相对响应与校正数学、生成 CSV/SHA-256、点号/逗号小数参考解析以及应用/取消状态流。设置页向导界面、AudioTrack 播放时序/锚定、麦克风权限、旋转、真实声学测量与翻译字符串仍待验证。
- 应用显示帧合并：`DisplayFrameCoalescerTest`（4 个测试）覆盖首次提交调度、最新值接管、清除/重新调度，以及 60/120 Hz 刷新配 10/25 ms 交付的共享时钟模拟；`MainActivity` 保留逐帧分析来源、触发/CSV/原始 PCM、瀑布历史与实时检查交付时序，仅将自动量程、频谱、辅助线与基线差值等显示工作按刷新周期消费最新帧，示波器波形单独合并。真实 60/120 Hz 面板的交互延迟、最长停顿、分配、单跳瀑布桶最大值/最大保持及示波器 Hold/后台/配置变更路径仍待验证。
- 应用瀑布图光标：`WaterfallCursorGeometryTest`（8 个测试）覆盖选中频率两侧的对称细线、显示边界夹取、0 与宽度边界、窄视图，以及无效宽度、中心或间隔的回退。`WaterfallGestureOverlay` 围绕选中频率绘制两条细线与顶部小圆点手柄，中间保持可见；辅助线、手势与无障碍不变。设备渲染、对比度与翻译字符串仍待验证。
- 应用设置默认值与自动 dB 范围：`DisplayDefaultsTest`（4 个测试）覆盖新安装默认值、旧安装一次性迁移、无历史键的新安装以及之后手动修改不被覆盖；`AutoDbRangeTest`（40 个测试）覆盖 floor 钳位频点排除、p20 底噪与全 floor 回退、单帧/单频点异常值、最近 5 帧中位数聚合、持续变化、30–120 dB 跨度与余量分配、0 dB 顶部与 −120 dBFS 底部限制、预热/重置时序、无效/空窗口、自定义跨度上限、10 秒阻尼窗口（每次更新 ≤2 dB、1 dB 迟滞、窗口结束后直接应用目标）、`AutoRangeHint.shouldShow`，以及 resetStatsKeepingRange 在收集到 5 个新帧前保持当前显示范围。新帧统计、预热时序与 30 dB 最小跨度的真实设备观感仍待验证。
- 应用主界面快捷调参：`QuickParamsTest`（23 个测试）覆盖按设置模式与分析模式的字段可见性、可用性与录制/回放阻止（仅界面峰值追踪开关仍可用）、新增的每倍频程频点数/峰值追踪/追踪谐波行、FFT 大小/窗函数/间隔与分析模式/采样率变化的保留决策以及设置应用结果；`WaterfallHistoryIntervalTest`（7 个测试）覆盖更改间隔时保留历史行并重排桶索引；`MainHeaderLayoutTest`（5 个测试）覆盖窄/宽标题决策、单行标题独占一行的回退以及 200% 字号下的长德语标签；`HeaderActionLayoutTest`（10 个测试）覆盖 411 dp 下贪心装入最多两行（英文与短中文保持一行，长俄文与法文把工具折到第二行）、极窄窗口把所有操作留在最后一行、单个操作宽于整行时独占一行、极端字号下第二行溢出以横向滚动兜底、顺序保持与单行上限回退；`RecordControlLayoutTest`（5 个测试）覆盖按最宽状态标签计算固定宽度预算（与标签顺序无关）、较短的计时帧不会缩小控件、回退到 48 dp 最小宽度、空标签，以及内边距/指示点/间距/余量的宽度算术；`MonitorOverlayTest`（24 个测试）覆盖统计窗折叠状态（新安装默认折叠，界面状态优先于记住的上次退出状态）、行与暂停图标可见性、浮窗高度上限、窄主机行内边距与滚动上限、宽度钳制与记住的拖动宽度；`CalibrationEntryTest` 验证校准深链会停止普通实时监听，同时保留录制与回放的停止提示保护。设备上的 TalkBack 标签/焦点顺序、48 dp 触达目标、嵌套对话框动画与实时采集重启抖动仍待验证。峰值标签由 `PeakLabelLayout` 避让，并已在 API 37.2 模拟器的 320 dp/200% 字号下验证。

- 应用调音器指针、预设与参考音：`TunerNeedleMathTest`（10 个测试）覆盖 ±50 音分钳制、±5 音分准音区、偏低/偏高/中性方向、低置信度处理、平滑、刻度与几何；`TunerTargetsTest`（16 个测试）覆盖 Chromatic 与吉他/贝斯/尤克里里/小提琴/中提琴/大提琴预设、空弦频率、自动最近目标与手动目标、真实音分与钳制指针偏转、`tunerPreset`/`tunerTarget` 持久化及旧偏好迁移；`TunerToneTest`（9 个测试）覆盖相位连续 PCM16 生成、参考目标解析与播放器生命周期/快速重启安全；`TunerReadoutFormatterTest` 覆盖可选的置信度显示，`PitchDetectorTest` 覆盖禁用置信度时的 `ESTIMATE` 路径。API 37.2 模拟器上 50.6 Hz 单音显示 G#1 偏低 43 音分、指针向左且低置信度，1 kHz 测试信号显示 B5 偏高 21 音分、清晰度 100% 且指针向右，小提琴 Auto 选中 E5（659.26 Hz）、手动 G 选中 G3（196.00 Hz），选择可持久化。居中准音指针（缺少 987.77 Hz 信号源）、TalkBack 指针朗读与非英语调音器字符串仍待验证。
- 应用内语言选择器：`AppLanguageTest`（5 个测试）覆盖十种明确语言与其本名、代码/标签/Locale 映射、下划线/脚本/地区变体以及回退到系统默认；`AppLanguage`/`AppLanguages` 为纯 JVM，`AppLocales` 在 Android 13+ 通过 `LocaleManager`、更低版本通过保存的偏好应用选择，并覆盖 `LocalizedActivity`、`LocalizedComponentActivity`、`SpectraLogApplication` 与 `CaptureService`。设备上的运行时重建、API 33 `LocaleManager` 流程、对话框/提示与语言选择器翻译字符串仍待验证。
- 应用文件列表加载：`FileListLoaderTest`（8 个测试）覆盖空目录与目录缺失、扩展名过滤、按最新优先排序并捕获元数据与文件身份、同名不同后缀、取消以及过期/被取代请求的拒绝、请求代次，以及文件正在写入时操作顺序与启用/禁用策略。设备上的 ListView 行复用、滚动、TalkBack 焦点恢复与滚动后删除仍待验证。
- 应用仅采集分析：`RecordOnlyAnalysisTest`（3 个测试）覆盖仅 SPLG 时无操作、CSV 模式滤波/分析仪推进，以及与完整分析参考的 CSV/PCM 等价性；`RecordOnlyDataEquivalenceTest`（3 个测试）覆盖原始/Deflate、触发与分段的解码 PCM/时间戳/元数据等价及无 CSV 工作的轮转。端到端 AudioRecord 采集、全部滤波/平均组合与设备性能仍待验证。
- 设备侧：调试 APK 已在模拟器上验证麦克风/测试信号采集、回放、WAV 与压缩音频导入、响度、真峰值、频谱平均、示波器、首次启动手势引导、LeakCanary、应用内语言选择、仅记录模式、黑屏遮罩、性能基准与过载警告（包括人为高负载场景）；后续新增功能（自适应范围、基线、计权、SPL 偏移、麦克风校正、触发/分段录制、归档导出、实时显示检查、共享性能建议、会话状态/通知/输出报告、瀑布图频率轴历史失效、活动输出文件保护、初始化音源身份/回退、录制容量估算、可恢复文件导入导出、基线来源兼容性、成对实时实测比较、采集分析元数据与只读对比、按需完整性检查、保存恢复副本、键盘/TalkBack 无障碍替代操作、异步文件列表加载与行复用、仅录制分析优化、瀑布图调色板缓冲复用、EGL 上下文重建与原始电平瀑布调色板、复制读数选择器/剪贴板、文件分析回放暂停/继续、确认后的频段功率、配置槽位、校准向导、引导式频响校准、通用调音器预设/参考音播放/读数置信度选项、显示帧合并、组合式首次引导、四档主题（含纯黑）、共享 UI 样式/组件与对话框按钮角色、峰值追踪及谐波与瀑布轨迹、阻尼自动范围及调整提示、默认折叠并可记住的统计窗、瀑布黑条填充、响度 SPL 偏移范围、CQT 频率小字、随模式变化的快捷参数以及频响向导数字键盘）尚未在设备上手动验证，v1.4.1 的自适应范围、瀑布图背景、可关闭警告与选择器滚动修复已在模拟器上做了初步检查。随后一次 API 37.2 模拟器验证覆盖了调音器模式、触发阈值预检、硬件能力检查（仅模拟器分类）、SAF 文档选择器导入/导出流程、上下文次级监看控件（长按复制读数、仅选区显示的频段功率、触发启用时显示的预检悬浮控件、设置中的实时显示与基线入口）以及紧凑的 Files 操作按钮；该次验证发现的 CSV/向导应用后校准开关未同步、Files 操作行过窄与提示重叠问题已修复。再一次 API 37.2 模拟器验证覆盖了调音器指针仪表（G#1 偏低与 B5 偏高读数及清晰度）、小提琴目标（自动 E5 与手动 G3）及选择持久化，以及 API 30+ 全屏黑屏（隐藏系统栏、首次进入出现一次性系统确认、单击唤醒并继续采集）；调音器居中音准指针（缺少 987.77 Hz 信号源）、API 26–29 旧版沉浸路径、TalkBack 指针朗读与非英语调音器字符串仍待验证。应用内语言选择器、主界面快捷调参/视图保留尚未在设备上验证，瀑布图两侧细线渲染仍待验证。签名的 release APK 已在本地独立验证（较早版本为 v2/v3 签名；v1.3.0、v1.4.0、v1.4.1 与 v1.4.4 为 v2、v3、v3.1 与 v3.2，K0 证书 SHA-256 `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`），其中 v1.1.0 x86_64 拆分 APK 已安装在 Android 15 / API 37 模拟器上，启动与实时监看正常。v1.2.1、v1.3.0、v1.4.0、v1.4.1、v1.4.3 与 v1.4.4 universal release APK 已在本地验证，并已在 API 37 模拟器上安装以进行界面与性能检查；v3.1/v3.2 混合开发版 APK 已从 K0 release 覆盖安装并在 API 37 模拟器上启动；`armeabi-v7a` 运行时行为仍未验证。已验证的构建检查为 `:core:test`、`:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:lintDebug`（0 errors）、`:app:assembleRelease` 与 `:app:signReleaseV31V32`；CI 在 push/PR/手动触发时运行 `:core:test`、`:app:testDebugUnitTest` 与 `:app:lintDebug`，不发布调试 APK（GitHub Actions artifacts 数量为 0）。

## 7. 已知限制与未决事项

尚未实现或尚未验证的工作以明确清单记录在 [TODO.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/TODO.md)。

- 麦克风电平是相对于数字满刻度的 dBFS，不是校准声压级；若将来需要 dB SPL，需要加入外部校准系数。
- SPLG 写入器当前固定单声道 16 位（读取器允许文件头声明 1–8 声道，但仅支持 16 位样本）。
- SPLG 的 `PCM16_DEFLATE` 每个块使用独立的 zlib（RFC 1950）压缩流，由 Java `Deflater` 默认格式生成；压缩无收益时写入器自动退回原始块（`flags` 置 RAW 位）。
- 此前本地/CI 构建的 debug 签名 APK 无法直接覆盖升级到 release 签名（请先卸载，必要时先导出采集文件）。
- 由于麦克风采集及导入/回放输入均为单声道，应用中的响度显示为单声道；核心 `LoudnessMeter` 已支持 1–8 声道加权计量，供未来多声道输入使用。真峰值采用 4 倍过采样。底噪指标仅出现在统计 CSV（`noise_floor_dbfs`）中，页脚与设置界面不显示；统计 CSV 没有标签/来源列。
- 可选的近似 dB SPL 行仅用于显示：启用后，用户输入的偏移（限制在 ±200 dB 内）会加到页脚的 RMS、峰值与检查频点 dBFS 值上，并明确标注未校准。同一偏移通过 `LoudnessSplOffset` 平移响度计中以 dBFS 为参考的读数（RMS、真峰值、计权 Leq、L10/L50/L90、历史曲线与轴）；计算出的 LUFS/LU 响度、LRA、峰值因数、原始 dBFS、SPLG 音频和统计 CSV 保持不变。采集时，偏移会作为 `calibration_offset_db` 连同声源、采样率、单声道/16 位布局、编码、块大小、开始时间和应用版本写入 SPLG 可选文件头元数据；该功能关闭时不写入偏移。
- 声学测量工具（Beta）未校准，仅作参考：RT60 需要短促大声后保持安静，且频带需在噪声底之上有至少 10 dB 的衰减才会返回拟合；房间驻波需要约一秒的完整 FFT 帧与宽带或扫频激励，更窄的带宽只作为分辨率受限报告，并使用第 10 百分位噪声底；THD/THD+N 需要稳定外接单音且至少 8 个周期，THD+N 包含噪声与更高次谐波；阶次分析没有转速传感器，每个 4096 点帧使用一个静态 RPM（手动输入或由 20–500 Hz 最强峰估计），到 600 帧自动停止，转速变化或阶次密集时会拖影。细节与公式见 [ALGORITHMS.md](https://github.com/nkh0472/SpectraLog/blob/main/docs/zh-CN/ALGORITHMS.md) §10；麦克风采集、权限与 SAF 导出仍待真机验证。
- 实时工作线程计时包含采集后的同步块写入；周期性 `fsync` 在写入器自己的同步线程上执行，最后一次 `fsync` 在录制关闭时进行，因此采集期间工作线程不必等待按间隔触发的 `fsync`。合成基准不计文件 I/O。两者都不测量端到端渲染或常驻内存；警告阈值仅在模拟器上验证过。
- 全屏黑屏在 API 30+ 隐藏系统栏（API 26–29 使用旧版沉浸标志），但每台设备首次进入可能出现一次性系统“全屏显示”确认（第一次点击关闭提示而不唤醒，随后点击才会唤醒），并且它不是屏幕锁。API 26–29 旧版路径、居中准音指针、TalkBack 指针朗读与非英语调音器字符串仍待验证。
