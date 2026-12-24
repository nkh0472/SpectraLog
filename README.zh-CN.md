# SpectraLog

[English](README.md) | 简体中文

[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

> **English:** SpectraLog is a real-time microphone spectrum and waterfall analyzer for Android, built with native platform Views and a pure-Kotlin DSP core.

SpectraLog 是一款面向 Android 的实时麦克风频谱 + 瀑布图分析仪：原生 Kotlin、平台 View（不使用 Compose / AppCompat），`AudioRecord` 采集，FFT 频谱与瀑布图绘制，并把采集数据保存为抗崩溃的 SPLG 容器。DSP 与文件格式逻辑集中在纯 JVM 的 `:core` 模块中，可在普通 JVM 上测试。

> **项目状态：v1.0.0 已发布（2026-12-24）。**
>
> - `:core` 模块（DSP、SPLG / WAV / CSV 格式）及其 JUnit 4 单元测试已经就绪。
> - `:core:test`、`:app:assembleDebug`、`:app:lintDebug`（0 errors）与 `:app:assembleRelease` 当前均在本地通过；调试 APK 已在模拟器上验证采集、回放、WAV 与压缩音频导入、响度、仅记录模式与黑屏遮罩。
> - **v1.0.0 已发布**（2026-12-24）：[GitHub Release](https://github.com/nkh0472/SpectraLog/releases/tag/v1.0.0) 附带签名的 release APK、`LICENSE` 与 `NOTICE`。该 APK 已在本地验证（包名 `dev.spectralog`、版本 1.0.0、APK Signature Scheme v2），并安装在 Android 15 / API 37 模拟器上，实时采集正常且 `libspectralog_fft.so` 从 release APK 加载成功。`v1.0.0` 标签的 release 工作流（[run 51494959375](https://github.com/nkh0472/SpectraLog/actions/runs/51494959375)）与 main 的“Test core”工作流（[run 51494763460](https://github.com/nkh0472/SpectraLog/actions/runs/51494763460)）均已成功。
> - 仅发布签名的 release APK：不发布调试 APK；此前本地/CI 构建的 debug 签名 APK 无法直接覆盖升级到新的 release 签名（请先卸载，必要时先导出采集文件）。尚未实现或尚未验证的工作以明确清单记录在 [docs/zh-CN/TODO.md](docs/zh-CN/TODO.md)。

## 功能特性

### 已实现（`:core`，纯 JVM Kotlin）

- **9 种 FFT 窗函数**：Von Hann、Hamming、Blackman、Blackman–Harris、Flat Top、Rectangular、Triangular、Welch、Cosine；系数对称（分母 `N-1`），并提供相干增益计算。
- **频谱分析** `SpectrumAnalyzer`：实数 FFT 得到幅度谱（dBFS）；按窗函数相干增益补偿，满幅度正弦在任意窗下读取 0 dBFS；DC 与 Nyquist bin 不乘 2；默认去除直流分量，底噪下限 -140 dBFS。
- **分析模式**：线性 **FFT** 幅度谱、**1/3 倍频程**频带电平（20 Hz 至 20 kHz 的 31 个标称频带，并限制在奈奎斯特频率以下），以及每倍频程 24 个对数间隔频带的 **Constant-Q（beta）**。频带帧携带显式的频带中心频率，因此显示映射、峰值检测、底噪统计和瀑布图列同样适用于均匀 FFT 与非均匀频带数据。
- **FFT 引擎抽象** `FftEngine`：JVM 侧实现为 `JTransformsFft`（JTransforms 3.1）。
- **显示映射** `DisplayMap`：对数 / 线性频率轴与 dB 轴的屏幕坐标互转（默认对数 20 Hz–24 kHz、0 至 -120 dB），以及把一帧频谱按屏幕列取区间最大值降采样，用于频谱曲线与瀑布图列。
- **峰值与统计**：`PeakDetector.findPeaks`（dB 阈值、最多若干峰值）、`refineFrequency`（对数幅度抛物线插值）、`harmonicFrequencies`（谐波频率）；`SpectrumStatistics.noiseFloorDb` 取带内 bin 的 20 百分位作为底噪估计。
- **电平统计** `LevelStats`：按采样块累计 RMS 与峰值（dBFS），可取按秒快照，不逐块分配对象。
- **响度计量** `LoudnessMeter`：单声道 ITU-R BS.1770-4 响度（K 加权、400 ms 瞬时 / 3 s 短时窗口、100 ms 跳步、绝对 -70 LUFS 与相对 -10 LU 门限计算整体响度），并为 RMS 模式在同一窗口上报告未加权 RMS。
- **分析滤波器** `SignalFilter` / `FilterPreset`：可选的双二阶滤波器链（如陷波、高通、低通），仅作用于分析路径；采集保存的 PCM 不受滤波影响。
- **测试信号** `TestSignalGenerator`：供单元测试使用的信号生成器。
- **SPLG v1 采集容器**：32 字节文件头 + 若干数据块 + 12 字节结束标记，CRC32 校验，块级 `fsync`，可选 zlib deflate；文件尾部损坏时读取器停在最后一个完整有效块。格式细节见 [docs/zh-CN/FORMAT.md](docs/zh-CN/FORMAT.md)。
- **WAV / RF64**：解析 RIFF / RF64（PCM 8/16/24/32 位与 32 位 IEEE float，1–8 声道，支持 `WAVE_FORMAT_EXTENSIBLE`）；把 SPLG 流式导出为 PCM16 WAV（数据超过 4 GiB 时写 RF64）；把 WAV 导入为单声道 PCM16 SPLG（多声道取均值下混）。
- **统计 CSV**：每秒一行的电平/峰值/底噪 CSV，逐行 flush，崩溃最多损失当前一秒。

### 应用层（`:app`）

以下能力已在 `app/src` 中实现。`:app:assembleDebug` 用于生成本地调试 APK（仅开发用，不发布），发布的 release APK 已签名。尚未实现或尚未验证的工作以明确清单记录在 [docs/zh-CN/TODO.md](docs/zh-CN/TODO.md)。

- 基于 `AudioRecord` 的实时麦克风采集，以及用于熄屏采集的前台服务。
- 频谱与瀑布图视图：OpenGL ES 2.0 着色器渲染路径，并保留 Canvas 回退路径。
- 设置中的分析模式选择器：FFT、1/3 倍频程或 Constant-Q（beta）；切换模式会重启当前采集。
- 瀑布图历史时间跨度可在 5 s 至 1 h 之间调整（在瀑布图上垂直双指捏合、拖动分隔条或在设置中滑动），历史保存在与可见高度无关的有界 12 级、512 行时间金字塔中。
- 瀑布图配色：Viridis、Magma、Inferno、Plasma、Roseus、Roseus（反向）、灰度（Grayscale）。默认深色主题使用 Roseus，浅色主题使用 Roseus（反向）；可在设置中更改。
- 浅色 / 深色主题，以及设置中每个选项旁的“?”帮助弹窗。
- 页脚响度计：LUFS（ITU-R BS.1770-4）或未加权 RMS，基于滤波后的分析信号计算；可选触发式时域波形条。
- 仅采集（record-only）模式：跳过频谱、瀑布图、波形条与逐帧界面刷新，仍写入 SPLG 采集文件和每秒一行统计 CSV。
- 黑屏按钮：以亮度为 0 的遮罩覆盖界面；任意点击、返回键或暂停/停止都会唤醒，采集继续进行（不使用沉浸模式）。
- 实时过载警告：每个分析跳步都会与间隔预算比较耗时，并统计实际送达界面的帧数。当分析耗时达到跳步预算的 85 %，或送达帧率低于期望值的 70 %（期望帧率上限为 60 fps）时，会显示可点击的警告并打开设置，建议增大变换间隔、降低 FFT 大小（或在 Constant-Q 模式下改用 FFT），或使用仅采集后离线分析。
- 设置中的性能基准：在合成音频上测量八组代表性的 48 kHz FFT 与频带分析配置，报告每跳平均分析耗时与预算、负载百分比以及当前原生或 JVM FFT 后端。采集或回放进行中时拒绝运行；只测分析，不含渲染与文件 I/O。
- 设置中提供窗函数形状预览（含相干增益与 ENBW 指标）和配色预览；电平统计显示在页脚，电平 / 底噪统计写入 CSV。
- 通过 Storage Access Framework（SAF）导入 WAV、导出 WAV 与 SPLG 捕获文件。
- 通过同一分析管线回放 WAV / SPLG，以及经由平台 `MediaExtractor` / `MediaCodec` 解码的 MP3 / M4A / AAC / FLAC，并复用回放解码缓存（转为 SPLG，按来源路径、大小与修改时间复用；缓存文件数 1 / 2 / 4 / 8 可配置，优先使用外部缓存目录，启动与恢复时清理）。
- 原生 JNI FFT：内置 PFFFT v1.3.2，面向 `arm64-v8a` 与 `x86_64`（NDK 30.0.16248370 / CMake 4.4.5）；原生库不可用时回退到 JTransforms。
- 界面文案提供英语及 9 种翻译：简体中文、繁体中文、日语、韩语、西班牙语、法语、德语、俄语、巴西葡萄牙语。

> 注：电平数值以数字满刻度（dBFS）为参考，不是经过校准的声压级（dB SPL）。

## 架构概览

```
┌──────────────────────────── :app (Android) ────────────────────────────┐
│  AudioRecord ──► 环形缓冲 ──► 分析管线 ──► SpectrumFrame ──► 频谱视图   │
│  (或 WAV/SPLG/MP3/M4A/AAC/FLAC)  │                     └──► 瀑布图     │
│                                  ├──► SPLG 写入 (捕获)                  │
│                                  └──► 每秒统计 CSV                     │
│  前台服务（熄屏采集） · SAF 导入导出 · OpenGL ES 2.0 / Canvas 渲染     │
│  JNI ──► libpffft (arm64-v8a, x86_64)                                   │
└─────────────────────────────────────────────────────────────────────────┘
                                  │ 依赖
┌──────────────────────────── :core (纯 JVM) ────────────────────────────┐
│  dsp: FftEngine / JTransformsFft · WindowFunction · SpectrumAnalyzer    │
│       DisplayMap · PeakDetector · LevelStats · TestSignal               │
│  format: SplgFormat / SplgWriter / SplgReader · WavCodec · StatsCsvWriter│
└─────────────────────────────────────────────────────────────────────────┘
```

- `:core` 是纯 JVM Kotlin 库，不依赖 Android API；`:app` 依赖 `:core`。
- Android 侧的原生 FFT 通过 JNI 调用内置的 PFFFT；JVM 测试与原生不可用时使用 JTransforms。
- 数据采集、服务生命周期、线程模型与渲染管线的详细说明见 [docs/zh-CN/ARCHITECTURE.md](docs/zh-CN/ARCHITECTURE.md)；算法细节见 [docs/zh-CN/ALGORITHMS.md](docs/zh-CN/ALGORITHMS.md)。

## 构建

### 环境要求

| 项目 | 版本 |
| --- | --- |
| JDK | 17 及以上（本地开发使用 JDK 25；CI 使用 JDK 21） |
| Gradle | 9.9.4（通过 Wrapper） |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.4.21（`:core` 使用 `kotlin.jvm` 插件；`:app` 使用 AGP 内置 Kotlin） |
| compileSdk / targetSdk / minSdk | 37 / 36 / 26 |
| JVM target | 17 |
| NDK / CMake | 30.0.16248370 / 4.4.5（仅 `:app` 原生库需要） |
| ABI | `arm64-v8a`、`x86_64` |

需安装的 Android SDK 组件：`platforms/android-37.0`、`ndk/30.0.16248370`、`cmake/4.4.5`（以及 AGP 需要的 build-tools / platform-tools）。新版 `cmdline-tools` 使用斜杠分隔的包路径，旧版则使用分号分隔的 ID。

### 本地构建步骤

1. 安装 JDK 17+ 并设置 `JAVA_HOME`。
2. 用 Android Studio 或 `sdkmanager` 安装上表的 SDK 组件。
3. 在仓库根目录创建 `local.properties`（已被 `.gitignore` 忽略），写入 SDK 路径，例如：

   ```properties
   sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
   ```

4. 运行：

   ```bash
   # 运行 :core 单元测试（JUnit 4）
   ./gradlew :core:test

   # 构建调试 APK（仅本地开发用，不发布）
   ./gradlew :app:assembleDebug

   # 构建发布 APK（配置签名后签名；否则未签名，见下）
   ./gradlew :app:assembleRelease
   ```

Windows 下请使用 `gradlew.bat`，或把示例中的 `./gradlew` 换成 `gradlew.bat`。

> Gradle Wrapper 在 `gradle/wrapper/gradle-wrapper.properties` 中固定从腾讯镜像下载 Gradle 9.9.4，并带有 SHA-256 校验；CI 在 runner 内把下载地址改为官方地址（同一分发包、同一校验值），本地则直接使用镜像。Gradle 仓库默认使用 Google / Maven Central；传入 `-PuseChinaMirrors=true` 时会**优先**使用阿里云镜像（`settings.gradle.kts`）。

### 中国网络 / 镜像

```bash
./gradlew :core:test -PuseChinaMirrors=true
./gradlew :app:assembleDebug -PuseChinaMirrors=true
```

开启后 `pluginManagement` 优先查询阿里云的 gradle-plugin / google / public 仓库，`dependencyResolutionManagement` 优先查询阿里云的 google / public 仓库，官方仓库仍保留作为兜底。更多环境变量与发布签名说明见 [docs/zh-CN/DEVELOPMENT.md](docs/zh-CN/DEVELOPMENT.md)。

### 发布签名

`app/build.gradle.kts` 从以下环境变量或本地构建用的仓库根目录 `keystore.properties`（已被 `.gitignore` 忽略，键为 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`）中按值非空读取 release 签名配置（环境变量优先）：

| 环境变量 | 含义 |
| --- | --- |
| `SPECTRALOG_KEYSTORE` | keystore 文件路径 |
| `SPECTRALOG_KEYSTORE_PASSWORD` | keystore 密码 |
| `SPECTRALOG_KEY_ALIAS` | 密钥别名 |
| `SPECTRALOG_KEY_PASSWORD` | 密钥密码 |

完全没有任何签名配置时，`assembleRelease` 生成**未签名** APK（不会回退到 debug 签名）。配置不完整或无效（四个值中任一已设置而其余缺失，或 keystore 文件不存在）会使 Gradle 构建失败。GitHub Actions 的 tag 构建会先校验四个仓库 secret，任一缺失即失败且不构建、不发布；release 任务在发布前还会用 `apksigner` 校验 APK 签名。维护者本地的 release 密钥以 PKCS12 keystore 形式保存在仓库之外（别名 `spectralog`，RSA 4096），仓库内只有被忽略的 `keystore.properties` 指向它。

已发布的 v1.0.0 release APK：包名 `dev.spectralog`、versionCode 1、versionName 1.0.0、minSdk 26、targetSdk 36、原生 ABI `arm64-v8a` 与 `x86_64`，使用 APK Signature Scheme v2 签名。release 证书 SHA-256：`c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`。

## 测试

- `:core` 使用 JUnit 4。测试位于 `core/src/test/kotlin/dev/spectralog/core/`，覆盖：
  - `dsp/SpectrumAnalyzerTest.kt`：窗函数、频谱分析仪、显示映射、峰值检测、电平统计等；
  - `dsp/BandSpectrumAnalyzerTest.kt`：1/3 倍频程频带电平、Constant-Q 校准，以及非均匀帧的频率查找、峰值与底噪行为；
  - `dsp/LoudnessMeterTest.kt`、`dsp/SignalFilterTest.kt`、`signal/TestSignalSpectrumTest.kt`：响度、滤波器与内置测试信号；
  - `format/ContainerTest.kt`：SPLG 写入/读取/损坏恢复、WAV/RF64 导入导出、CSV 统计。
- 运行方式：

  ```bash
  ./gradlew :core:test
  ```

- `:app` 目前没有自动化测试用例。`./gradlew :app:assembleDebug` 生成仅用于本地开发的调试 APK（含 `arm64-v8a` / `x86_64` 的 `libspectralog_fft.so`），不会发布；`./gradlew :app:assembleRelease` 生成发布 APK。CI 只运行 `:core:test`，不构建也不上传调试 APK；`:app:lintDebug` 不在 CI 中。
- 设置中的性能基准与实时过载警告目前只在模拟器上验证过，尚无自动化测试。

## 持续集成与发布（GitHub Actions）

工作流位于 [.github/workflows/android.yml](.github/workflows/android.yml)：

- **push / pull_request / 手动触发**：任务 `Test core`。使用 JDK 21、安装 Android SDK 平台 37、NDK 30.0.16248370、CMake 4.4.5，运行

  ```bash
  ./gradlew :core:test
  ```

  不构建也不上传任何 APK：工作流不发布调试产物（GitHub Actions artifacts 数量为 0；两个旧的调试 artifact 已删除）。同一工作流/分支的并发运行按 concurrency 组取消旧的 PR 运行。
- **推送 `v*` 标签**：要求仓库预先配置 4 个 secret：

  | Secret | 用途 |
  | --- | --- |
  | `ANDROID_KEYSTORE_BASE64` | release keystore 文件的 Base64（单行） |
  | `KEYSTORE_PASSWORD` | keystore 密码 |
  | `KEY_ALIAS` | 密钥别名 |
  | `KEY_PASSWORD` | 密钥密码 |

  任务 `Sign and publish release APK`。工作流先校验四个 secret，把 keystore 解码到临时文件，并导出 `SPECTRALOG_KEYSTORE`、`SPECTRALOG_KEYSTORE_PASSWORD`、`SPECTRALOG_KEY_ALIAS`、`SPECTRALOG_KEY_PASSWORD` 供 Gradle 使用；运行 `./gradlew :core:test :app:assembleRelease`，收集 `dist/SpectraLog-<tag>.apk`，用 `apksigner` 校验 APK 签名，随后通过 `softprops/action-gh-release@v2` 把 APK 连同 `LICENSE`、`NOTICE` 发布到对应 GitHub Release（标签名含 `-` 时标为 prerelease），并删除临时 keystore。**任何 secret 缺失时该 job 会明确报错并终止，不会构建也不会发布**；工作流不会向任何镜像推送。

当前工作流已端到端验证通过：main 上的 `Test core`（[run 51494763460](https://github.com/nkh0472/SpectraLog/actions/runs/51494763460)）与 `v1.0.0` 标签的 release（[run 51494959375](https://github.com/nkh0472/SpectraLog/actions/runs/51494959375)）均成功（secret 校验、keystore 生成、`:core:test` + `:app:assembleRelease`、APK 签名校验、发布）。[Release v1.0.0](https://github.com/nkh0472/SpectraLog/releases/tag/v1.0.0)（2026-12-24）包含 `SpectraLog-v1.0.0.apk`（459,937 字节）、`LICENSE` 与 `NOTICE`，不是 prerelease。

## 文件格式概览

- **SPLG v1**：小端的只追加采集容器。32 字节文件头（`"SPLG"`、版本、编码、采样率、声道数、位深、每块帧数、起始时间、CRC32）+ 若干数据块（`"BLK1"`、payload 长度、帧数、flags、块时间戳、payload CRC32）+ 正常关闭时写入的 12 字节结束标记（`"END1"` + 总帧数）。payload 为 PCM16 原始字节；在 `PCM16_DEFLATE` 模式下若 zlib（RFC 1950）压缩能严格缩小体积，则该块改用压缩 payload（否则仍写原始 payload）。完整字段偏移与恢复规则见 [docs/zh-CN/FORMAT.md](docs/zh-CN/FORMAT.md)。
- **WAV / RF64**：导出为 PCM16 单声道 WAV；数据量超过 4 GiB（`0xffffffff`）时写 RF64（含 `ds64` 块）。导入支持 PCM 8/16/24/32 位与 32 位 float、1–8 声道，多声道取均值下混为单声道 PCM16。
- **统计 CSV**：UTF-8，表头为 `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`，数值使用 `Locale.US` 格式化并逐行 flush。

## 剩余工作

尚未实现或尚未验证的事项以明确清单记录在 [docs/zh-CN/TODO.md](docs/zh-CN/TODO.md)。

## 文档

- [docs/zh-CN/ARCHITECTURE.md](docs/zh-CN/ARCHITECTURE.md) —— 模块划分、DSP 管线、应用层结构与数据流。
- [docs/zh-CN/ALGORITHMS.md](docs/zh-CN/ALGORITHMS.md) —— DSP 算法细节。
- [docs/zh-CN/FORMAT.md](docs/zh-CN/FORMAT.md) —— SPLG v1 字段级格式、CRC32、编码与崩溃恢复，以及 WAV/RF64、CSV 格式。
- [docs/zh-CN/DEVELOPMENT.md](docs/zh-CN/DEVELOPMENT.md) —— 开发环境、环境变量、镜像选项与 CI secret 配置。
- [docs/zh-CN/TODO.md](docs/zh-CN/TODO.md) —— 尚未实现或尚未验证的事项（明确的待办清单）。

## 许可证

原始项目代码采用 **MIT + NO CLAUDE License (MITNC-1.0)**，SPDX 标识符 `LicenseRef-MITNC-1.0`，版权归 nkh0472（2026）。该许可源自 MIT，对除 Anthropic, PBC 及其关联方以外的任何人授予 MIT 风格的宽松权利，并明确保留文本与数据挖掘（含欧盟 DSM 指令第 4(3) 条）权利；它属于 source-available 许可，**不是 OSI 认可的开源许可证**。完整条款见 [LICENSE](LICENSE)。

第三方组件与数据（PFFFT v1.3.2、sse2neon、JTransforms 3.1 及其依赖、色图数据等）遵循各自的许可证，不受 MITNC-1.0 影响，详见 [NOTICE](NOTICE)。其中 Viridis、Magma、Inferno、Plasma 来自 mpl-colormaps（CC0，Nathaniel J. Smith、Stefan van der Walt，Viridis 另含 Eric Firing）；Roseus 为 MIT，Copyright (c) 2021 Myungchul Keum。
