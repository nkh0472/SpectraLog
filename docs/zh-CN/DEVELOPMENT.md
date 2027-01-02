# SpectraLog 开发指南

简体中文 | [English](../DEVELOPMENT.md)

[性能规程](#1-复现交互与性能问题) · [工具链](#2-工具链) · [命令](#3-常用命令) · [测试](#7-测试) · [常见问题](#11-常见问题)

面向本地开发与 CI 维护者：工具链需求、常用命令、环境变量、镜像开关和发布签名配置。历史发布验证记录对应 **v1.4.4**（2026-12-25）；`:core:test`、`:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:lintDebug`（0 errors）、`:app:assembleRelease` 与 `:app:signReleaseV31V32` 当前均在本地通过（273 个核心测试、61 个应用测试）。调试 APK 已在模拟器上验证采集、回放、导入、响度/真峰值、频谱平均、示波器、首次手势引导、LeakCanary 与 Android 13+ 应用内语言选择；API 37.2 的 release 构建会注册前台内存预算。签名的 v1.4.4 release APK 已在本地与 GitHub 上验证（包名 `dev.spectralog`、版本 1.4.4、versionCode 104040、APK Signature Scheme v2/v3/v3.1/v3.2）；上次模拟器验证之后新增的功能尚未在设备上手动验证。早期 v1.3.0 的 v3.1/v3.2 混合签名 APK 也已在本地验证，并在 API 37 模拟器上从 K0 基线覆盖升级后启动成功。GitHub Actions 的 “Test core” 任务（run 51777340321）与 `v1.4.4` 标签的 release 任务（run 51777367603）均已成功。详见 [README](../../README.zh-CN.md)；尚未实现或尚未验证的工作见 [TODO.md](TODO.md)。

## 1. 复现交互与性能问题

上方为历史发布记录。新测量应关联具体提交和设备。[工作计划](TODO.md) 使用下列规程。采用合成输入或获授权的样本，公开跟踪记录前检查并移除敏感的文件名、路径和音频。

1. **成对构建。** 固定工具链、发布优化、签名方式、ABI 集合、设备、刷新率、电源模式和输入。记录 Android 版本、原生或 JVM 后端、可用空间和温度状态。调试构建用于定位，LeakCanary 和调试器可能干扰比较。
2. **固定负载。** 先用[参考信号](VALIDATION.md)，48 kHz、4096 点 Hann、25 ms、默认瀑布图，关闭可选叠加。预热 30 s，每个版本各测三轮，每轮 120 s，交替运行并留出冷却时间。按相同节奏重复目标操作。再用真实输入检查路由和读写。保留各轮数据。
3. **区分耗时。** `Benchmark.run` 衡量代表性分析循环，未涵盖设备读取、文件写入和绘制。用[系统跟踪](https://developer.android.com/topic/performance/tracing)检查调度与阻塞，用[帧时间](https://developer.android.com/topic/performance/vitals/render)检查界面，另开一轮采集内存分配。GL 工作与 View 帧耗时分开检查。无法取得的指标标为未测。
4. **报告慢帧。** 各轮分别记录输入就绪后工作耗时的 p50/p95/p99、有效跳步、错过绘制截止时间的帧数、每秒交付帧数、分配速率、预热后内存趋势、校验通过的 PCM 时长与异常。60 Hz 帧周期为 16.67 ms，120 Hz 为 8.33 ms，均与分析跳步独立。比较三轮摘要的中位数并保留异常轮次。差异落在轮次波动范围内时暂不下结论。
5. **核对包体。** 使用 [APK Analyzer](https://developer.android.com/tools/apkanalyzer) 的 `apkanalyzer apk file-size <apk>` 和 `apkanalyzer apk compare <before.apk> <after.apk>`。报告签名通用包字节数，并按 DEX、各 ABI 原生库、资源和资产拆分差值。实际对照应使用相同条件重新构建的父提交。

| 修改类型 | 除第 7 节对应测试外的最低验证材料 |
| --- | --- |
| 显示或手势 | 屏幕尺寸、字号、主题、语言、改前改后操作、TalkBack 焦点顺序、复位与取消。核对 [Android View 无障碍指南](https://developer.android.com/guide/topics/ui/accessibility/views/apps-views)中的 48 dp 触控目标等要求。 |
| 录音或导出 | 输入长度、输出帧数、严格校验、配套 CSV 边界、停止重启与失败路径。对[系统文档提供方](https://developer.android.com/training/data-storage/shared/documents-files)测试取消与授权失效。 |
| DSP | 输入样本、参考公式、单位、容差依据、可用时的两种 FFT 后端以及对现有 CSV 使用方的影响。 |

仅修改文档时检查相对链接和锚点、双语对应页、表格与变更差异。历史测试结果注明所属版本。

## 2. 工具链

| 项目 | 版本 / 说明 |
| --- | --- |
| JDK | 17 及以上；本地开发当前使用 JDK 25，GitHub Actions 使用 Temurin JDK 21 |
| Gradle | 9.9.4，通过 Wrapper 使用（无需本地安装） |
| Android Gradle Plugin | 9.5.3 |
| Kotlin | 2.4.21（`:core` 使用 `kotlin.jvm` 插件；`:app` 使用 AGP 内置 Kotlin） |
| compileSdk / targetSdk / minSdk | 37.2（`compileSdk = 37` + `compileSdkMinor = 2`）/ 36 / 26 |
| Build-Tools | 37.0.0（`app/build.gradle.kts` 的 `buildToolsVersion`） |
| JVM target | 17（`:core` 与 `:app` 一致） |
| NDK | 30.0.16248370（`app/build.gradle.kts` 的 `ndkVersion`） |
| CMake | 4.4.5（`app/build.gradle.kts` 的 `externalNativeBuild.cmake.version`） |
| ABI | `arm64-v8a`、`armeabi-v7a`、`x86_64` |

AGP 9.x 要求 JDK 17 或更高；如果本地 `JAVA_HOME` 指向旧 JDK，构建会在配置阶段失败。CI 与本地使用的 JDK 版本可以不同，但都应 ≥ 17。

### 2.1 Android SDK 组件

用 `sdkmanager` 安装（新版 `cmdline-tools` 使用斜杠路径，旧版需要分号）：

```bash
sdkmanager --install "platforms/android-37.2" "build-tools/37.0.0" "ndk/30.0.16248370" "cmake/4.4.5"
```

`platforms/android-37.2`、Build-Tools 37.0.0、NDK 与 CMake 是 CI 中显式安装的组件；AGP 还会按需使用 platform-tools。新版 `cmdline-tools` 使用斜杠分隔的包路径，工作流会从 SDK 包列表中检测旧版分号写法并自动转换。

### 2.2 `local.properties`

`local.properties` 已被 `.gitignore` 忽略，不要提交。内容示例（Windows 路径需转义反斜杠与冒号）：

```properties
sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
```

未设置 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 且没有 `local.properties` 时，Gradle 会报找不到 Android SDK。

### 2.3 Android CLI（可选）

Google 的 `android` CLI 是 `adb` 的可选补充；Gradle 构建和 CI 都不依赖它。常用命令：

```bash
android layout --pretty                                  # 当前屏幕的 JSON UI 树
android screen capture -o screen.png                     # 设备截图
android analyze --analysis=optimization app/build/outputs/apk/debug/app-debug.apk
android profiler leakcanary                              # 对可调试构建做泄漏检测
android profiler heapdump                                # JVM 堆快照
android docs search "AudioRecord"
```

`android analyze` 首次使用需要下载优化包；profiler 命令需要连接的设备，且可能仅支持特定 API 级别。对应的 agent 技能名为 `android-cli`。

### 2.4 本地构建步骤

1. 安装 JDK 17 或更高版本并设置 `JAVA_HOME`。
2. 用 Android Studio 或 `sdkmanager` 安装上文列出的 Android SDK 组件。
3. 在仓库根目录创建 `local.properties`（已被 Git 忽略，见上文），用 `sdk.dir` 指向 SDK。
4. 在仓库根目录运行 `./gradlew :core:test :app:testDebugUnitTest` 与 `./gradlew :app:assembleDebug`（其他命令见第 3 节）。

## 3. 常用命令

在仓库根目录执行（Windows 用 `gradlew.bat` 替代 `./gradlew`）：

```bash
# :core 与 :app 的 JVM 单元测试（JUnit 4）
./gradlew :core:test :app:testDebugUnitTest

# 调试 APK（仅供本地开发；debug 签名，不发布）
./gradlew :app:assembleDebug

# 发布 APK（release 开启 R8/资源收缩）
./gradlew :app:assembleRelease

# 对调试变体运行 Android lint（本地通过，0 errors）
./gradlew :app:lintDebug

# 与 CI “Test core” 任务相同的检查序列
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug

# 清理
./gradlew clean
```

`gradle.properties` 已开启 `org.gradle.caching=true` 和 `org.gradle.configuration-cache=true`；如果修改了构建脚本后遇到配置缓存问题，可先尝试 `./gradlew --stop` 或临时加 `--no-configuration-cache` 排查（不要把 `--no-configuration-cache` 提交到脚本中）。

`:core` 测试输出配置为只打印 `failed` / `skipped` 事件，失败时带完整异常栈。

## 4. Gradle Wrapper 与镜像

- `gradle/wrapper/gradle-wrapper.properties` 中的 `distributionUrl` 指向腾讯镜像的 Gradle 9.9.4，并带有 `distributionSha256Sum`（`b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`）与 `networkTimeout=60000`。校验值固定，因此下载源被替换时仍会验证同一分发包。
- GitHub Actions 在 runner 内把 `distributionUrl` 的 `mirrors.cloud.tencent.com/gradle` 替换为 `services.gradle.org/distributions`（见 `.github/workflows/android.yml`），以减少海外 runner 访问国内镜像的不确定性；本地开发不改写，直接使用镜像。如需在本地使用官方源，手动修改 `distributionUrl` 即可，注意保持 `distributionSha256Sum` 一致。

### 4.1 依赖仓库镜像（`-PuseChinaMirrors=true`）

`settings.gradle.kts` 读取 Gradle 属性 `useChinaMirrors`（默认 `false`）：

| 位置 | 默认（false） | 开启（true）时**优先**追加 |
| --- | --- | --- |
| `pluginManagement.repositories` | `google()`、`mavenCentral()`、`gradlePluginPortal()` | 阿里云 `gradle-plugin`、`google`、`public`（之后仍保留官方仓库） |
| `dependencyResolutionManagement.repositories` | `google()`、`mavenCentral()` | 阿里云 `google`、`public`（之后仍保留官方仓库） |

用法：

```bash
./gradlew :core:test -PuseChinaMirrors=true
./gradlew :app:assembleDebug -PuseChinaMirrors=true
```

也可以在 `~/.gradle/gradle.properties` 中写 `useChinaMirrors=true` 作为本机默认值（这是个人环境配置，不要改仓库里的 `gradle.properties`）。

- `RepositoriesMode.FAIL_ON_PROJECT_REPOS`：任何子模块都不能自己声明仓库；新增依赖时请加到 `gradle/libs.versions.toml` 并在模块中使用 `libs.*`。
- CI 不开启中国镜像（不传该属性），使用官方仓库。

## 5. 依赖与环境变量

依赖版本集中在 `gradle/libs.versions.toml`：`agp 9.5.3`、`kotlin 2.4.21`、`jtransforms 3.1`、`leakcanary 2.14`、`junit 4.13.2`、`coroutines 1.11.0`、`activity 1.13.1`、`lifecycle 2.11.1` 与 `insights-lint 0.1.5`。`:core` 依赖 `com.github.wendykierp:JTransforms:3.1`（会传递引入 Apache Commons Math 3.5 与 JLargeArrays 1.5）与测试依赖 JUnit 4。`:app` 使用 JUnit 4 运行 JVM 测试，在 debug 构建中使用 `debugImplementation(libs.leakcanary.android)` 做泄漏检测，并引入协程、`activity-ktx`/`lifecycle-viewmodel-ktx`/`lifecycle-runtime-ktx` 及 `lintChecks(libs.play.policy.insights.lint)`。insights-lint 的 `LoginCredentials` 检测器在 0.1.5 中于模块分析阶段调用 `Context.getMainProject()`，在 AGP 9.5.3 下会崩溃，而且应用没有登录功能，因此 `app/build.gradle.kts` 禁用了该检测器；其余政策检查保持启用。

### 5.1 release 签名环境变量

`app/build.gradle.kts` 从环境变量读取 release 签名信息，或在本地构建时读取仓库根目录下被忽略的 `keystore.properties`。对每个值，环境变量优先于对应属性：

| 环境变量 | 说明 |
| --- | --- |
| `SPECTRALOG_KEYSTORE` | keystore 文件路径（`keystore.properties` 属性 `storeFile`） |
| `SPECTRALOG_KEYSTORE_PASSWORD` | keystore 密码（`storePassword`） |
| `SPECTRALOG_KEY_ALIAS` | 密钥别名（`keyAlias`） |
| `SPECTRALOG_KEY_PASSWORD` | 密钥密码（`keyPassword`） |

行为细节：

- 若四个值**全部**未配置（没有 `SPECTRALOG_*` 环境变量，也没有 `keystore.properties`），release APK 会以**未签名**方式构建：不存在 debug 签名回退，`signingConfig` 保持未设置。
- 若四个值中**任一**已配置但配置不完整或无效（缺少密码、别名或密钥密码；keystore 文件不存在），Gradle 构建会**失败**并报告 `Incomplete release signing configuration: provide all four SPECTRALOG_* environment variables or a keystore.properties file with storeFile, storePassword, keyAlias and keyPassword, and make sure storeFile exists.`
- 四个值可以混用环境变量和 `keystore.properties`；环境变量会覆盖对应的属性。
- debug 构建的 `applicationIdSuffix` 为 `.debug`、`versionNameSuffix` 为 `-debug`。debug 签名的 APK 仅供本地开发，任何调试 APK 都不发布；debug 签名的 APK 无法直接覆盖升级到 release 签名（请先卸载，必要时先导出采集文件）。
- `versionName` 与 `versionCode` 在配置阶段从 git tag 推导（通过 `providers.exec` 调用 `git describe`，兼容配置缓存）：精确匹配 `vX.Y.Z` tag 时 `versionName = X.Y.Z`、`versionCode = major*100000 + minor*1000 + patch*10`；tag 之后的提交为 `<tag>-dev.<distance>+g<sha7>`，版本码为 `base + min(distance, 9)`（1–9 预留给未打 tag 的构建，下一个补丁 tag 增加 10）；没有任何可达 tag 时为 `0.0.0-dev` / `1`。CI 会检出完整历史与 tag（`fetch-depth: 0`）。本地如需覆盖，同时传入 `-PspectralogVersionName=...` 与 `-PspectralogVersionCode=...`（例如在缺少 `.git` 的导出目录中）。
- AGP 的 release 签名配置用现有 K0 密钥启用 APK Signature Scheme v2 与 v3。`:app:signReleaseV31V32`（5.1.1 节）生成 `app-release-v31-v32.apk`：K0 负责 v2/v3，C1 负责 v3.1，C2 + PQC1 负责 v3.2。
- `defaultConfig` 中的 `ndk.abiFilters` 为 `arm64-v8a`、`armeabi-v7a` 与 `x86_64` 构建原生库，debug 与 release 各生成一个 universal APK：`app-debug.apk` / `app-release.apk`（没有 release 签名配置时为 `app-release-unsigned.apk`）；可选的混合签名任务另外写出 `app-release-v31-v32.apk`。不再配置 ABI 拆分，因此没有按 ABI 拆分的 APK 产物。`armeabi-v7a` 构建使用 NDK 默认的 NEON 目标，不做 VFPv4 运行时 dispatch。不要再同时配置 `splits.abi`；它与 `ndk.abiFilters` 冲突。
- `compileSdk = 37` 配合 `compileSdkMinor = 2` 面向 Android 17 QPR2，`buildToolsVersion = "37.0.0"` 固定构建所用的 Build-Tools。`defaultConfig.resourceConfigurations` 列出应用的十个语言区域，`androidResources.generateLocaleConfig = true`（配合包含 `unqualifiedResLocale=en` 的 `app/src/main/res/resources.properties`）生成 Android 13+ 的 `locales_config.xml`。debug 构建通过 `debugImplementation` 引入 LeakCanary 2.14；应用 JVM 测试使用 JUnit 4。
- 仅 release 使用的 `app/src/release/AndroidManifest.xml` 声明 `<memory-budget>` 限制：前台 / 可感知 / 后台分别为 256 / 192 / 128 MiB。`SpectraLogApplication` 只在非 debug 构建安装 `MemoryBudgetCompat`；它检查 API 37.2（`Build.VERSION.SDK_INT_FULL >= CINNAMON_BUN_2`），在主线程 Looper 注册包级超预算监听，并在收到通知时于后台线程清理回放缓存。debug 构建不声明也不注册内存预算。

使用环境变量的本地 release 构建示例（PowerShell）：

```powershell
$env:SPECTRALOG_KEYSTORE = 'C:\keys\spectralog-release.jks'
$env:SPECTRALOG_KEYSTORE_PASSWORD = '...'
$env:SPECTRALOG_KEY_ALIAS = 'spectralog'
$env:SPECTRALOG_KEY_PASSWORD = '...'
.\gradlew.bat :app:assembleRelease
```

（bash 用 `export SPECTRALOG_KEYSTORE=...`。也可以创建仓库根目录的 `keystore.properties`，包含 `storeFile`、`storePassword`、`keyAlias` 与 `keyPassword`；该文件已被 gitignore，`*.jks`、`*.keystore`、`*.p12`、`*.b64` 同样被忽略。不要把真实密钥/密码写进受版本控制的仓库文件。）

#### 5.1.1 v3.1 与 v3.2 混合 release 签名（Android 17+）

APK Signature Scheme v3.1（API 33+）通过 lineage 轮换到新的经典签名密钥。v3.2（Android 17 / API 37+）在此基础上增加经典密钥与 ML-DSA（PQC）密钥的混合签名对。AGP 9.5.3 无法直接输出这两种方案，因此 `:app:signReleaseV31V32` 会对 AGP 已用 K0 签名的输出再运行 Build-Tools 37.0.0 的 `apksigner`。原始 K0 继续作为 API 32 及以下版本的 v2/v3 签名者以及所有既有 release 的升级路径。新增密钥不要复用于其他角色。

混合签名密钥包保存在仓库之外、不被 git 跟踪的目录中（例如 `C:\keys\spectralog-hybrid-bundle`）：

| 文件 | 作用 |
| --- | --- |
| `c1.p12` | EC P-256，别名 `c1`；API 33–36 的 v3.1 签名者，lineage K0 → C1 |
| `c2.p12` | EC P-256，别名 `c2`；v3.2 混合签名中的经典签名者，lineage K0 → C1 → C2 |
| `pqc1.p12` | ML-DSA-65，别名 `pqc1`；v3.2 混合签名中的 PQC 签名者，lineage K0 → C1 → PQC1 |
| `lineage-k0-c1.bin` | K0 → C1 |
| `lineage-k0-c1-c2.bin` | K0 → C1 → C2 |
| `lineage-k0-c1-pqc1.bin` | K0 → C1 → PQC1 |
| `hybrid-signing.properties` | 密钥包密码及文件/别名；**包含 secret**，不要提交 |

扩展 lineage 中 K0 与 C1 具备 ROLLBACK 能力。证书 SHA-256 指纹：

| 密钥 | SHA-256 |
| --- | --- |
| K0（现有，RSA 4096，别名 `spectralog`） | `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0` |
| C1（v3.1） | `12b83668cb87ccb11320a02f849b9140e1583c99188e9cffdc6c74ba22c96bef` |
| C2（v3.2 混合经典） | `c12c31b3144a10c07584034af2ade9319b0884c343b880795c527ba0c0d6909e` |
| PQC1（v3.2 混合 PQC） | `c1faa651fec44b13eac2ad3b7d5313f2b6cb0f1e39466a94ea0d3591d1e24d20` |

本地构建（PowerShell）：四个 K0 值仍然必须提供；另外用环境变量或被忽略的 `keystore.properties` 属性指向密钥包：

```powershell
$env:SPECTRALOG_HYBRID_BUNDLE_DIR = 'C:\keys\spectralog-hybrid-bundle'
.\gradlew.bat :app:assembleRelease :app:signReleaseV31V32
```

```
# 被忽略的根目录 keystore.properties；环境变量优先
hybridBundleDir=C:/keys/spectralog-hybrid-bundle
```

只有 K0 release 签名配置完整时该任务才启用；普通 `:app:assembleRelease` 不变，仍生成 `app-release.apk`。任务需要 Build-Tools 37.0.0（依次从 `ANDROID_HOME`、`ANDROID_SDK_ROOT` 或 `local.properties` 的 `sdk.dir` 解析），输出 `app-release-v31-v32.apk`。验证：

```powershell
& "$env:ANDROID_HOME\build-tools\37.0.0\apksigner.bat" verify --verbose --print-certs app-release-v31-v32.apk
```

预期：v2、v3、v3.1、v3.2 均为 true，v1/v4 为 false，`Number of signers: 1`。V3.0 的 K0 为 maxSdkVersion 32；V3.1 的 C1 为 minSdkVersion 33；两个 V3.2 混合签名者均为 minSdkVersion 36 (dev release=true)、maxSdkVersion 2147483647。其中的 `36 (dev release=true)` 是 apksigner 对 Android 17 / API 37 的表示。任务故意不传 `--max-sdk-version`，以便未来版本继续被覆盖。Android 17+ 使用 v3.2，Android 13–16 使用 v3.1，更旧平台使用 K0 的 v2/v3 签名。混合 APK 已在本地验证，并在 API 37 模拟器上从 K0 基线覆盖升级后启动成功。

已发布的 v1.4.4 release APK：包名 `dev.spectralog`、versionCode 104040、versionName 1.4.4、minSdk 26、targetSdk 36，为单个 universal APK（`SpectraLog-v1.4.4.apk`，963,440 字节），已以 APK Signature Scheme v2、v3、v3.1 与 v3.2 验证；v1.1.0 与 v1.2.0 曾按 ABI 拆分发布，旧的 v1.0.0 单 APK 仅使用 v2，v1.2.1 是首个 universal 版本。K0 release 签名证书 SHA-256：`c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`。维护者本地的 release 密钥以 PKCS12 keystore 形式保存在仓库之外（别名 `spectralog`，RSA 4096），仓库内只有被忽略的 `keystore.properties` 指向它。

### 5.2 GitHub Actions secrets

仓库 Settings → Secrets and variables → Actions 中配置：

| Secret | 工作流中的用途 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | release keystore 的 Base64（**单行**，无换行） |
| `ANDROID_HYBRID_BUNDLE_BASE64` | 混合签名密钥包 zip 的 Base64（**单行**，无换行）；包含 C1/C2/PQC1 keystore、lineage 与密码属性，tag 构建必需 |
| `KEYSTORE_PASSWORD` | → `SPECTRALOG_KEYSTORE_PASSWORD` |
| `KEY_ALIAS` | → `SPECTRALOG_KEY_ALIAS` |
| `KEY_PASSWORD` | → `SPECTRALOG_KEY_PASSWORD` |

生成 Base64（跨平台）：

```bash
# Linux / macOS
base64 -w0 release.keystore > release.keystore.b64
# Windows PowerShell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('C:\keys\release.keystore')) | Set-Content release.keystore.b64 -NoNewline
```

混合签名密钥包（zip 根目录必须包含 `hybrid-signing.properties`）：

```powershell
Compress-Archive -Path 'C:\keys\spectralog-hybrid-bundle\*' -DestinationPath 'spectralog-hybrid-bundle.zip' -Force
[Convert]::ToBase64String([IO.File]::ReadAllBytes('spectralog-hybrid-bundle.zip')) | Set-Content spectralog-hybrid-bundle.zip.b64 -NoNewline
```

```bash
(cd spectralog-hybrid-bundle && zip -qr ../spectralog-hybrid-bundle.zip .)
base64 -w0 spectralog-hybrid-bundle.zip > spectralog-hybrid-bundle.zip.b64
```

密钥包 zip 及其 Base64 同样属于签名 secret，不要提交；现有 gitignore 已覆盖 `*.b64`。

## 6. CI 工作流（`.github/workflows/android.yml`）

触发条件：任意分支 push、`v*` 标签 push、pull_request、`workflow_dispatch`。并发组为 `${{ github.workflow }}-${{ github.ref }}`，pull_request 运行会取消同组旧运行。

| Job | 条件 | 步骤概要 | 产物 |
| --- | --- | --- | --- |
| `build`（显示名称 **Test core**） | 非 tag 的 push / PR / 手动 | checkout → JDK 21 → `gradle/actions/setup-gradle@v4` → 安装 `platforms/android-37.2`、`build-tools/37.0.0`、`ndk/30.0.16248370`、`cmake/4.4.5`（旧版工具自动回退分号/斜杠写法）→ 切换 wrapper 分发源为官方 → `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug --stacktrace` | 不构建、不上传任何 APK 或 artifact（GitHub Actions artifacts 数量为 0） |
| `release`（显示名称 **Sign and publish release APK**） | 仅 `v*` 标签 | 同上环境准备 → 校验 5 个 secret（缺失即失败并输出 `::error::` 说明，**不构建、不发布**）→ 解码 K0 keystore 到 `$RUNNER_TEMP/spectralog-release.keystore` 并把 `SPECTRALOG_*` 变量写入 `$GITHUB_ENV` → 解码混合签名密钥包 zip 到 `$RUNNER_TEMP/spectralog-hybrid-bundle` 并导出 `SPECTRALOG_HYBRID_BUNDLE_DIR` → `./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:signReleaseV31V32 --stacktrace` → 把 `app/build/outputs/apk/release/app-release-v31-v32.apk` 复制为 `dist/SpectraLog-<tag>.apk`，确认其中包含 `arm64-v8a`、`armeabi-v7a` 与 `x86_64` 的 `lib/<abi>/libspectralog_fft.so` → 用 `apksigner 37.0.0 verify --verbose --print-certs` 验证，要求 v2、v3、v3.1、v3.2 均为 true，两个混合签名者与 V3.1 签名者存在，且 K0 证书 SHA-256 正确 → `softprops/action-gh-release@v2` 发布（`contents: write`，`GITHUB_TOKEN`；标签名含 `-` 时标为 prerelease）→ 删除临时 keystore 与混合密钥包 | GitHub Release 仅附件 `SpectraLog-<tag>.apk`（`LICENSE`/`NOTICE` 打包在 APK 内并在关于对话框中显示） |

注意：

- 工作流只读取仓库 secrets，不向任何镜像或 Registry 推送；也没有配置任何外部发布凭证。`LICENSE` 与 `NOTICE` 打包为 APK 内 assets，并在关于对话框中显示；release job 不再把它们作为单独的 GitHub Release 附件发布。push/PR 任务运行 `:core:test`、`:app:testDebugUnitTest` 与 `:app:lintDebug`，但不构建任何调试 APK。
- 两个 job 都会检出完整历史与 tag（`fetch-depth: 0`），以便从被构建的标签推导应用版本。
- 在 push、pull_request 与手动触发时，工作流不构建也不上传任何 APK 或 artifact（GitHub Actions artifact 数量为 0；两个旧的调试 artifact 已删除）。
- 工作流显式安装的平台与工具是 `platforms/android-37.2`、`build-tools/37.0.0`、`ndk/30.0.16248370`、`cmake/4.4.5`；如果未来 Android SDK 仓库中不可用，需要在工作流与本文档中同步更新。
- `:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:assembleRelease`（通过 `SPECTRALOG_*` 环境变量或 `keystore.properties` 签名；完全无签名配置时未签名）、`:app:signReleaseV31V32` 与 `:app:lintDebug`（0 errors）已在本地验证通过。“Test core” 任务已在 GitHub Actions 上通过（run 51777340321）；release 任务已在 `v1.4.4` 标签上端到端通过（run 51777367603），发布了经 `apksigner` 验证（v2、v3、v3.1 与 v3.2）的单个签名 universal APK。v1.4.4 发布（2026-12-25）仅包含 `SpectraLog-v1.4.4.apk`（963,440 字节）；`LICENSE` 与 `NOTICE` 已随应用打包。较早的 v1.4.0 发布曾将二者作为发布资源。非 prerelease。
- 本地 CI：`scripts/local-ci.ps1`（PowerShell 7）用 `git archive` 导出选定的 Git 树，在独立的工作目录中运行 `:core:test`、`:app:testDebugUnitTest`、`:app:assembleDebug` 与 `:app:lintDebug`，因此不会在检出目录内产生构建产物（`-Release` 追加发布构建，并在已设置签名变量与混合 bundle 时运行 `:app:signReleaseV31V32`）。它从 `local-ci.properties`（已 gitignore）或 `SPECTRALOG_CI_CONFIG` 指定的文件读取 `javaHome`、`androidHome`、`gradleUserHome` 与 `workRoot`；`-Index` 对暂存树运行同样的检查（由 pre-commit 钩子使用），`-Ref` 选择提交、标签或分支。
- 剩余的未实现与未验证工作见 [TODO.md](TODO.md)。

## 7. 测试

```bash
./gradlew :core:test :app:testDebugUnitTest
```

截至当前树，本地 JVM 套件包含 414 个核心测试（36 个核心测试套件）与 1231 个应用测试（112 个应用测试套件），全部通过；`:app:lintDebug` 报告 0 个错误。下方段落的计数已按该树更新。

测试文件：

- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BandSpectrumAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/ContainerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SignalFilterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/LoudnessMeterTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/signal/TestSignalSpectrumTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/signal/SignalToneGeneratorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/ScopeMathTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectrumAveragerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/TruePeakTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgStrictTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/WavRobustTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgMetadataTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgAnalysisComparisonTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/ExtendedStatsCsvTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PeakConfidenceTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/SpectralNoiseFloorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BandPowerIntegratorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/RobustNoiseFloorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PitchDetectorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/TunerPitchAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/AcousticWeightingTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/EnvelopeSpectrumTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/HarmonicFamilyDetectorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PeakTrackerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PeakDriftTrialTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/EventDetectorTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/MicCorrectionTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/BaselineCompatibilityTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/dsp/PartialSpectrumTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SessionArchiveTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/format/SplgWriterSyncTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/Rt60AnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/RoomModesTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/ThdAnalyzerTest.kt`
- `core/src/test/kotlin/dev/spectralog/core/acoustics/OrderAnalysisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SegmentCsvAsyncTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/NumericInputRulesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ScopeFormatTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SpectrumViewTransformTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SessionUiStateStoreTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SessionReportingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WorkerStopWaiterTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AutoDbRangeTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/GestureAxisLockTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerReadoutFormatterTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ArchiveScreenshotNamesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TriggeredCaptureGateTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SegmentRotationTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReplayPacingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReplayPauseTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/LiveDisplayCheckTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallAlignmentTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallPaletteTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/QuickParamsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/MainHeaderLayoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/HeaderActionLayoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecordControlLayoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CalibrationEntryTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallHistoryIntervalTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PerformanceActionTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ActiveFilePolicyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AudioSourceIdentityTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/StorageEstimateTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FileOperationsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReplayCacheTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PairedTrialTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CaptureMetadataTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/IntegrityCheckTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecoveryOperationsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AccessibilityStepsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FileListLoaderTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecordOnlyAnalysisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RecordOnlyDataEquivalenceTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/BaselineContextTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ReadingCopyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/BandPowerReadingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ConfigSlotTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SafUrisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TriggerPreviewTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CapabilityCheckTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/OnboardingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CalibrationWizardTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FrequencyResponseWizardTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/DisplayFrameCoalescerTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallCursorGeometryTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/DisplayDefaultsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/MonitorHudTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/MonitorOverlayTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SettingsModeTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerModeStateTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerNeedleMathTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerTargetsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/TunerToneTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AppLanguageTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/LearningCenterTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/InputSelectionTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CaptureInputResolverTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/StereoChannelReaderTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/CurveExportTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/FrameRateCapTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallTimeAxisTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SignalWindowSizingTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/SpectrumHoldPolicyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/BackNavigationTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/HarmonicSelectionRulesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/DialogButtonRulesTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/ThemeModeTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PeakTrackerTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PeakTrackTextTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/PeakTrackOverlayTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RoomExcitationTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/RoomExcitationHintTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticStringsTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallJitterFillTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/LoudnessSplOffsetTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticCsvTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticInputTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AcousticReadoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/Rt60ReadoutTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/AutoRangeRestartPolicyTest.kt`
- `app/src/test/kotlin/dev/spectralog/app/WaterfallHistoryCacheTest.kt`

`SpectrumAnalyzerTest` 覆盖窗函数、频谱校准、显示映射、峰值检测与电平统计。`BandSpectrumAnalyzerTest` 覆盖 1/3 倍频程频带电平、Constant-Q 校准，以及非均匀帧的频率查找、峰值与底噪行为。`LoudnessMeterTest` 覆盖单声道与加权多声道响度及真峰值；`SpectrumAveragerTest` 覆盖功率平均与指数模式；`ScopeMathTest` 覆盖触发选择、测量与时间基准可用性；`TruePeakTest` 覆盖 4× 过采样真峰值检测。`SignalFilterTest` 与 `TestSignalSpectrumTest` 覆盖滤波器与内置测试信号；`SignalToneGeneratorTest` 覆盖正弦谐波、谐波分布与偶次谐波支持。`ContainerTest` 覆盖 SPLG 写入/读取、截断与 CRC 损坏恢复、WAV/RF64 导入导出、统计 CSV 等容器行为。`SplgStrictTest` 覆盖标志、严格校验、修复与严格帧计数；`WavRobustTest` 覆盖 EXTENSIBLE GUID 校验、RF64 ds64 处理、严格截断与 LIST/INFO 导出；`SplgMetadataTest` 覆盖可选元数据、书签、校验与兼容性。`PeakConfidenceTest` 覆盖峰值置信度与可分辨性标签；`SpectralNoiseFloorTest`、`BandPowerIntegratorTest` 与 `RobustNoiseFloorTest` 覆盖 PSD/ENBW 底噪、频带功率积分与稳健统计；`PitchDetectorTest` 覆盖 YIN 音高检测、音名/音分输出与低置信度处理；`TunerPitchAnalyzerTest` 覆盖轻量调音器参数范围、抽取到 8–16 kHz、5–10 Hz 检测周期、静音处理、滤波状态安全与阈值分级；`TunerModeStateTest`（应用）覆盖调音器模式选项独立性、工作线程重启条件与面板/界面可见性推导；`AcousticWeightingTest` 覆盖 A/C/Z 频率响应、计权百分位与峰值因子统计；`EnvelopeSpectrumTest` 覆盖调幅/拍频调制峰、选带隔离、边带选择与抗混叠；`HarmonicFamilyDetectorTest` 覆盖缺失基频、奇偶次族、漂移容差与候选排序；`PeakTrackerTest` 覆盖扫频/漂移单音关联、漂移、峰宽/Q 与轨迹结束；`EventDetectorTest` 覆盖咔嗒/继电器检测、默认抑制、触发选择、合并、保持延长与校验；`ExtendedStatsCsvTest` 覆盖带版本的单行汇总、Lp 窗口、稳健/PSD 列、校验与空字段。`ScopeFormatTest` 与 `SpectrumViewTransformTest` 覆盖应用的示波器格式化与频谱变换数学（含极端双指缩放与无效缩放参数边界）。`SessionUiStateStoreTest` 覆盖会话 UI 状态推导与 `StateFlow` 更新；`WorkerStopWaiterTest` 覆盖非阻塞工作线程等待与超时回调；`AutoDbRangeTest` 覆盖自适应 dB 范围的钳位频点排除、可见窗口 p20 底噪与最强峰值、最近 5 帧中位数聚合、预热/重置与跨度限制；`GestureAxisLockTest` 覆盖单轴手势锁定；`TunerReadoutFormatterTest` 覆盖调音器在 OK、低置信度与不适用状态下的读数格式化；`ArchiveScreenshotNamesTest` 覆盖归档截图安全命名与扩展名回退；`TriggeredCaptureGateTest` 覆盖电平触发预卷缓冲、后卷计时、重触发延长与 PCM RMS 计算；`SegmentRotationTest` 覆盖分段采集的时长/字节轮转、保留数量清理与 CSV 伴随文件删除，以及分段边界写入顺序、仅保留一段和下一段打开失败；`ReplayPacingTest` 覆盖绝对样本时钟回放截止时间、假时钟下的处理延迟与取消、44.1 kHz 舍入、尾部不足一跳以及独立的抖动/节奏误差指标。

设置中的性能基准现已由 JVM 测试覆盖设置快照、用例去重与顺序、有效时长和后端标注（`BenchmarkTest`）；实时过载警告目前只在模拟器上验证过。回放节奏已有绝对截止时间、假时钟延迟、取消、舍入与尾部不足一跳的 JVM 测试（`ReplayPacingTest`）；真实设备的回放时序尚未测量。实时显示检查已有启动条件、阶段时长、首个有效帧超时、预热/迟到排除、重复绘制去重、窗口首尾间隔、处理 p95/超时、写入计时、定长缓冲截断、失效与重启的 JVM 覆盖（`LiveDisplayCheckTest`）；其界面、刷新率跟踪与结果对话框尚未在设备上验证。会话状态与输出报告已有派生阶段/通知、输出计划、校验、权限处理、触发转换与熄屏配置保持的 JVM 测试（`SessionReportingTest`、`SessionUiStateStoreTest`）；通知文本、权限弹窗以及回放/停止后的界面尚未在设备上验证。瀑布历史对齐已有横轴变化、dB/配色/时间跨度保留、空历史、Log/线性切换、复位、手势取消/合并及新行与光标列一致的 JVM 覆盖（`WaterfallAlignmentTest`）；Canvas/GL 渲染、提示时机与设备手势仍待验证。曲线 CSV 导出、帧率上限映射与瀑布图时间轴刻度已有 JVM 覆盖（`CurveExportTest`、`FrameRateCapTest`、`WaterfallTimeAxisTest`）。信号发生器面板尺寸、视图/最大保持保留、系统返回顺序与谐波选择规则已有 JVM 覆盖（`SignalWindowSizingTest`、`SpectrumHoldPolicyTest`、`BackNavigationTest`、`HarmonicSelectionRulesTest`）；SAF 返回交接与墙钟 `# frame_time:` 导出元数据由 `SpectrumHoldPolicyTest` 与 `CurveExportTest` 覆盖。

后台录音工作已有 JVM 覆盖：`SegmentCsvAsyncTest`（7 个测试）覆盖 CSV 写入器卡住时 `SegmentWriter.afterHop` 不阻塞采集线程、入队行保持格式顺序与采集时间戳、64 行队列满时丢弃新行而不阻塞采集、`close()` 等待在途与已入队行写完并 flush、工作线程写入与关闭失败不传到采集线程，以及 `close()` 释放 CSV 句柄并结束 `segment-csv-writer` 线程；`NumericInputRulesTest`（2 个测试）覆盖数值输入框共用的逗号小数归一化。设备存储卡顿与采集循环时序仍待验证。性能建议已有可见目标上限、刷新率未知处理、阈值边界、判断顺序、FFT 间隔选择、警告滞回、绘制间隔跟踪与实时检查证据映射的 JVM 覆盖（`PerformanceActionTest`）；设备上的界面与阈值仍待验证。音频源解析已有首选/回退选择、`start()` 失败不重试、句柄释放、测试信号/未知音源与状态/元数据一致的 JVM 覆盖（`AudioSourceIdentityTest`）；真实设备上的 AudioRecord 预设接受与回退仍待验证。活动输出文件保护已有规范化身份、活动集合、缺失/过期/替换文件、工作线程快照合并与删除/导出拦截顺序的 JVM 覆盖（`ActiveFilePolicyTest`、`SegmentRotationTest`）；设备界面、SAF 与文件系统元数据路径仍待验证。录制容量估算已有十进制/MiB 运算、按大小轮转的块级超量、Deflate/触发/仅 CSV/无输出行、保留数量含当前段、可用空间查询失败与内部回退的 JVM 覆盖（`StorageEstimateTest`）；设置界面布局、语言小数分隔符与设备 `StatFs` 路径仍待验证。
核心声学分析器已有 JVM 覆盖：`Rt60AnalyzerTest`（13 个测试）覆盖倍频程带滤波、Schroeder 反向积分、尾噪扣除、EDT/T20/T30 与 R² 拟合、10 s 分析上限、SNR 门槛与自动衰减起点检测；`RoomModesTest`（13 个测试）覆盖 Welch 分段平均（16384 点 von Hann、50 % 重叠）、20–300 Hz 极大值、突出度与噪声底过滤、抛物线插值、−3 dB 带宽/Q 以及分辨率受限标记；`ThdAnalyzerTest`（15 个测试）覆盖时域最小二乘基频、残差复解调 2–10 次谐波、平顶窗、THD/THD+N 百分比与 dB、8 周期门槛与扫频点；`OrderAnalysisTest`（12 个测试）覆盖阶次/频率换算、峰值/插值/频带功率模式、主峰 RPM 估计、均匀 FFT 与完整频谱校验以及 CSV 输出。设备麦克风采集、真实房间与实体机械仍待验证。

应用声学工具与 1.7.4 观察项修复已有 JVM 覆盖：`AcousticCsvTest`（5 个测试）覆盖四种 CSV 的元数据、列名、空单元格与数值格式；`AcousticInputTest`（8 个测试）覆盖基频、转速与整数阶次的解析和范围校验；`AcousticReadoutTest`（5 个测试）覆盖占位符与各格式；`AutoRangeRestartPolicyTest`（4 个测试）覆盖录音控件间自动范围保留/仅重置统计/重置的判定；`WaterfallHistoryCacheTest`（7 个测试）覆盖按网格暂存、替换、淘汰与取回；`SpectrumHoldPolicyTest`（16 个测试）覆盖模式与频率网格归属及重置/保留；`PeakLabelLayoutTest`（15 个测试）覆盖标签预算与引线判定；`MonitorOverlayTest`（24 个测试）覆盖窄主机行内边距、滚动上限、宽度钳位与记住的拖动宽度；`LoudnessReadoutTest`（6 个测试）覆盖 L10/L50/L90 的 dBFS/dB SPL 单位；`Rt60ReadoutTest`（6 个测试）覆盖 R² 展示阈值（缺失、非有限、边界与低于阈值）、低置信度频段列表以及原始数值保持不变。房间激励由 `RoomExcitationTest`（7 个测试：确定性的带限粉红噪声、连续来回对数扫频、默认 30 秒时长、48 kHz/16 位单声道 WAV 写入与时间戳文件名）与 `RoomExcitationHintTest`（4 个测试：弱低频提示阈值、非有限频点与空测量）覆盖；1.7.5 应用层 `PeakTrackerTest` 增加到 20 个测试以覆盖手动目标选择；`AcousticStringsTest`（3 个测试）保护十个 locale 的纯说明串（XML 仅 LF、无未转义字面 `%`、零参数格式化结果与纯文本一致）、带参数的 R² 占位符替换以及 THD 说明串的百分号转义；`AcousticMeasurementActivity.descriptionView` 对无参说明串使用 `getString(resId).replace("%%", "%")`，仅在提供参数时格式化。四个声学 Activity 及其实时麦克风/SAF 流程仍待验证。

文件分析回放暂停/继续已有跳步边界等待、保留帧与时间戳、计时起点平移以及取消/释放路径的 JVM 覆盖（`ReplayPauseTest` 14 个测试），以及回放暂停 UI 状态推导（`SessionUiStateStoreTest` 10 个测试）；设备界面、真实回放时序与暂停工作线程行为仍待验证。

瀑布调色板路径已有 JVM 覆盖：调色板表等价性、可复用 GL 调色板缓冲与 RGB 缓存、仅在实际配色或 dB 范围变化时标脏、上下文重建重传与历史行暂存复用（`WaterfallPaletteTest` 6 个测试）；GL/Canvas 渲染、EGL 上下文丢失与设备帧时序仍待验证。

`MicCorrectionTest` 覆盖修正曲线 CSV 解析、SHA-256 标识、对数频率插值、钳位与写时复制式频谱修正；`SessionArchiveTest` 覆盖固定顺序本地 ZIP 布局、原样条目、确定性时间戳、无效输入拒绝与报告生成。

异步 SPLG 同步已有 JVM 覆盖：同步线程为守护线程（命名并在关闭时停止）、仅在已有新块时周期性 `fsync`、各次同步互不重叠、多个写入器不泄漏线程、阻塞的 `fsync` 不阻塞块写入、同步失败被吞掉并在下一周期重试、`close()` 等待进行中的同步结束后在结束标记之后落盘、`flush(sync = true)` 只在要求时同步，以及较长的同步间隔在关闭时仍恰好同步一次（`SplgWriterSyncTest`，9 个测试）；设备存储卡顿、断电与界面采集路径仍待验证。

基线兼容性已有产生帧的会话来源与实际频率网格、过期/无来源帧、FFT 与频带模式比较规则、回放采样率不同于麦克风设置、滤波/有效跳步/平均/麦克风校正标识、仅显示设置变化、恢复兼容与自减为零的 JVM 覆盖（`BaselineContextTest` 13 个测试、`BaselineCompatibilityTest` 6 个测试）；设备界面、真实回放/麦克风接线与回放期间的实时麦克风校正变化仍待验证。

文件操作已有文件身份与失败分类、暂存导入/导出校验、不覆盖已有文件的发布、孤立零字节目标清理，以及回放缓存校验与重建的 JVM 覆盖（`FileOperationsTest` 9 个测试、`ReplayCacheTest` 6 个测试）；设备上的 SAF 提供方、授权过期与进程终止行为仍待验证。
成对实时实测已有仅改单个选项（有效间隔、FFT 大小或显示层）、改前与改后的更新率/间隔/超时以及分辨率与更新节奏摘要、刷新率容差、FFT 间隔上限、恢复上一取值、零绘制、一次长停顿、6% 占用率时的显示层建议、复用共享决策函数，以及首次检查、未改选项、多项修改、条件不匹配或中断时展示独立结果的 JVM 覆盖（`PairedTrialTest` 20 个测试）；设备上的对话框、恢复/确认/重启流程与翻译字符串仍待验证。

采集分析元数据已有模式/跳步/FFT/滤波/平均生成、省略不适用字段、旧文件处理和只读“录制时/当前”对比的 JVM 覆盖（`CaptureMetadataTest` 10 个测试；`SplgAnalysisComparisonTest` 8 个测试）；文件对话框与 SAF 行为仍待验证。

按需 SPLG 完整性检查已有完整/可验证前缀/没有可用音频/读取失败分类、有效帧数/时长、结束标记匹配/不匹配/缺少/未知、失败偏移、读取失败与内容损坏区分、合法空文件、活动/缺失/过期行资格与 256 块流式且原字节不变的 JVM 覆盖（`IntegrityCheckTest` 7 个测试、`SplgStrictTest` 18 个测试）；文件对话框、SAF 与权限丢失路径仍待验证。

恢复副本已有可验证前缀资格、保留/舍弃说明、副本严格校验与解码帧数、不冲突发布、源文件变化/活动输出/失败清理以及保持原文件不变的 JVM 覆盖（`RecoveryOperationsTest` 17 个测试）；文件对话框与 SAF 路径仍待验证。

无障碍辅助逻辑已有 JVM 覆盖：框选动作、对数/线性频率步进与钳位、缩放上下限与单调性、选择钳制、光标比例、5–3600 s 时间跨度翻倍/减半、瀑布高度 20–70%、最近的 2 ms 示波器时间基准及频率/电平格式化（`AccessibilityStepsTest` 10 个测试）；真实视图的焦点顺序、TalkBack 朗读、320 dp/200% 字号、横竖屏、主题及翻译字符串仍待验证。

文件列表加载已有 JVM 覆盖：空目录与目录缺失、扩展名过滤、按最新优先排序并捕获元数据与文件身份、同名不同后缀、已取消或过期/被取代扫描的拒绝、请求代次，以及文件正在写入时的操作顺序与启用策略（`FileListLoaderTest` 8 个测试）；设备上的 ListView 行复用、滚动、TalkBack 焦点恢复与滚动后删除仍待验证。

仅采集分析已有 JVM 覆盖：仅 SPLG 时的无操作、CSV 模式的滤波/分析仪推进与 CSV/PCM 等价性，以及原始/Deflate、触发与分段的 PCM/时间戳/元数据等价（`RecordOnlyAnalysisTest` 3 个测试、`RecordOnlyDataEquivalenceTest` 3 个测试）；端到端 AudioRecord 采集、全部滤波/平均组合与设备性能仍待验证。

复制读数已有 JVM 覆盖：光标与最近插值峰值读数、绝对与基线差值变体、不兼容基线、无效/无来源/过期/超出范围帧、频带模式、快照与令牌检查，以及页脚/峰值数字格式（`ReadingCopyTest` 11 个测试）；设备上的按钮与对话框布局、剪贴板、TalkBack 与语言切换仍待验证。

频段功率已有 JVM 覆盖：内部频点选择、参考积分结果、包含端点的频点中心与实际边界、非有限电平、窗函数/ENBW 处理、DC/奈奎斯特/非法范围/频带帧/过期/无来源拒绝、NO_LEVEL 处理与 RMS 格式化（`BandPowerReadingTest`，23 个测试）；设备上的选区、确认/结果对话框与 TalkBack 行为仍待验证。

配置槽位已有 JVM 覆盖：带版本的容错序列化、重名与重复 ID、保存/应用/重命名/删除结果、脏状态、默认值与缺失键（缺失的显示布尔键采用新的 true 默认值，显式 false 保留）、校准引用、录制/回放切换策略、响度关闭/Save CSV 开启默认与缺键/显式覆盖，输入路由/声道槽位持久化与旧版槽位默认值、旧瀑布图背景槽位被忽略且不重写键，以及恢复默认的录制/回放保护（`ConfigSlotTest`，35 个测试）；设置页/页脚界面、设备槽位对话框与重启流程仍待验证。设置模式与默认值同样有 JVM 覆盖：`SettingsModeTest`（16 个测试）覆盖基础/高级层级目录（含新增的主题行，共 60 个设置 id）、显示类控件保持基础、默认简单模式、最大保持/平均规则，以及已移除的瀑布图背景设置不再存在；上方槽位测试覆盖响度关闭/Save CSV 开启默认、缺键与显式覆盖、输入路由/声道槽位持久化与旧版槽位默认值，以及恢复默认的录制/回放保护。设置布局、折叠分区、对话框与翻译仍待设备验证。

监听 HUD、录制控件与暂停监听已有 JVM 覆盖：行可见性（实时监听隐藏 Slot/Preset 与输出参数；录制/错误保留状态与详情；回放保留输出；错误在所有状态始终可见）、录制时长格式化、最强/其他峰值分组、无序号的分隔条峰标签格式，以及暂停状态/控件/自动启动/帧门控（`MonitorHudTest`，25 个测试）。设备渲染、1 Hz 闪烁时序、录制/回放/调音器/黑屏间的暂停切换与窄屏/横屏/200% 字号布局仍待验证。悬浮统计窗与紧凑标题栏已有 JVM 覆盖：折叠状态（新安装默认折叠，界面状态优先于记住的上次退出状态）、行与暂停图标可见性及浮窗高度上限、窄主机（<480 dp）下的紧凑行内边距与滚动上限、默认 260 dp 宽度与 160 dp 至主机宽度减 16 dp 的拖动宽度钳位、记住的拖动宽度（`MonitorOverlayTest`，24 个测试）；设备渲染、触达委托命中区、浮窗透明度/高度与 TalkBack 仍待验证。

输入路由与声道选择已有 JVM 覆盖：路由 id 与重名标签规范化、立体声能力、声道选项与回退单声道（`InputSelectionTest`，10 个测试）；跨逻辑声道、输入路由与音源预设的尝试顺序、仅初始化失败时重试、`start()` 失败终止、句柄释放与请求/观察路由的确认和回退（`CaptureInputResolverTest`，15 个测试）；左/右声道提取、跨读取暂存、部分/零/负读取与单声道转换（`StereoChannelReaderTest`，11 个测试）；以及身份/状态/元数据与旧版兼容（`AudioSourceIdentityTest`，18 个测试）。平台路由报告、不同厂商的立体声行为、实际麦克风到声道的映射以及选择左/右声道的设备采集仍待验证。

触发阈值预检已有 JVM 覆盖：安静背景、单次脉冲、持续单音与阈值附近波动，相同 PCM 下与触发门控判定一致，包含阈值的相等比较，预录/后录假想音频与片段合并，跳步时长依赖，自动停止，重叠提示，空/非法输入的防御处理以及设置跳步公式（`TriggerPreviewTest`，14 个测试）；设备界面与预检流程已在 API 37.2 模拟器上验证（安静与超阈值结果、自动停止、不创建文件且不改设置）；真机音频、无障碍与翻译字符串仍待验证。SAF URI 校验已有 JVM 覆盖：合法 content authority，以及拒绝非 content、空与格式错误的 scheme/authority（`SafUrisTest`，3 个测试）；resolver-open helper 还会在打开提供方流前拒绝空路径与规范化后以 `/data` 开头的文档路径，GitHub CodeQL 的 content URI 解析告警已修复。文档选择器导入/导出流程已在 API 37.2 模拟器上验证；罕见自定义提供方仍待验证。硬件能力检查已有 JVM 覆盖：首次启动提示与跳过记忆、权限拒绝分类、每个音源预设的成功/回退/失败、每个采样率拒绝、原生 FFT 可用性/初始化失败、存储目标/可用空间结果、通知/亮屏/显示行、仅模拟器分类、报告顺序与下一步而不修改设置（`CapabilityCheckTest`，36 个测试）；设备探针与真实界面已在 API 37.2 模拟器上验证（仅模拟器分类、拒绝/授权状态、跳过与重跑）；真机音频探针、翻译字符串与真机矩阵仍待验证。首次引导已有 JVM 覆盖：步骤顺序与动作映射、流程导航、提示门控（已看过、调音器模式、全屏黑屏、对话框与权限请求）、重播门控、旧版手势/能力提示标记迁移与偏好存储（`OnboardingTest`，25 个测试）；`CalibrationEntryTest`（1 个测试）覆盖校准深链会停止普通实时监听，同时保留录制与回放的停止提示保护。一次短时 API 37 模拟器验证检查了校准深链以及 320 dp/200% 字号下的单行标题；横屏、TalkBack、插画、首次展示、重播入口与翻译字符串仍待设备验证。校准向导已有 JVM 覆盖：严格 CSV 校验（空文件、超大、非法 UTF-8、表头列数、未知或不支持的单位、解析失败与频率范围）、预览点、覆盖范围、SHA-256 与曲线构造、一次性应用与取消；参考电平边界、计权规则、测量门槛（时长不足、无计权电平、削波、余量不足、过低、不稳定、偏移越界）与偏移计算；以及不修改设置的向导状态流（`CalibrationWizardTest`，43 个测试）；设备选择器/界面、实时麦克风测量、权限、旋转与翻译字符串仍待验证。显示帧合并已有 JVM 覆盖：首次提交调度、最新值接管、清除/重新调度，以及 60/120 Hz 刷新配 10/25 ms 交付的共享时钟模拟（`DisplayFrameCoalescerTest`，4 个测试）；`MainActivity` 保留逐帧分析来源、触发/CSV/原始 PCM、瀑布历史与实时检查交付时序，将显示工作合并为最新帧，示波器单独合并；真实 60/120 Hz 面板延迟、最长停顿、分配、单跳瀑布桶最大值/最大保持及示波器 Hold/后台/配置变更路径仍待验证。

引导式频响校准已有 JVM 覆盖：250–8000 Hz 的 1/3 倍频程计划与采样率限制（8、16、44.1 与 48 kHz 可用，4 kHz 拒绝）、摆位确认、逐频段参考读数与参考 CSV 覆盖、参考边界与极差、测试音时间线与频段帧采集、削波/余量/电平/信噪比/稳定性/帧数门槛、相对响应与校正数学、生成 CSV/SHA-256、`parseFrReferenceNumber` 的点号/逗号小数解析以及应用/取消状态流（`FrequencyResponseWizardTest`，47 个测试）。设置页向导界面、AudioTrack 播放时序与锚定、麦克风权限、旋转、真实声学测量与翻译字符串仍待设备验证。

瀑布图光标几何已有 JVM 覆盖：围绕选中频率的对称左右细线、显示边界夹取、0 与宽度边界、窄视图，以及无效宽度、中心或间隔的回退（`WaterfallCursorGeometryTest`，8 个测试）；`WaterfallGestureOverlay` 绘制两条细线与顶部小圆点手柄，中间保持可见；设备渲染、对比度与翻译字符串仍待验证。

设置默认值与自动 dB 范围已有 JVM 覆盖：`DisplayDefaultsTest`（4 个测试）覆盖新安装默认值、旧安装一次性迁移、无历史键的新安装以及之后手动修改不被覆盖；`AutoDbRangeTest`（40 个测试）覆盖 floor 钳位频点排除、p20 底噪与全 floor 回退、单帧/单频点异常值、最近 5 帧中位数聚合、持续变化、30–120 dB 跨度与余量分配、0 dB 顶部与 −120 dBFS 底部限制、预热/重置时序、无效/空窗口、自定义跨度上限、10 秒阻尼窗口（每次更新最多移动 2 dB、1 dB 迟滞、窗口结束后直接应用目标）、`AutoRangeHint.shouldShow`，以及 resetStatsKeepingRange 在收集到 5 个新帧前保持当前显示范围。新帧统计、预热时序与 30 dB 最小跨度的真实设备观感仍待验证。
主界面快捷调参已有 JVM 覆盖：随模式变化的字段可见性（行镜像设置层级映射，每倍频程频点数仅 Constant-Q）、录制/回放阻止（仅界面的峰值追踪开关仍可用）、保留决策以及设置应用结果（`QuickParamsTest`，23 个测试）；`WaterfallHistoryIntervalTest`（7 个测试）覆盖更改间隔时保留历史行并重排时间桶；`WaterfallJitterFillTest`（6 个测试）覆盖不超过 1.5× 基础桶间隔的缺口复制上一行、更长缺口保留空行；`MainHeaderLayoutTest`（5 个测试）覆盖窄/宽标题选择、单行标题独占一行的回退以及 200% 字号下的长德语标签。`HeaderActionLayoutTest`（10 个测试）覆盖 411 dp 下贪心装入最多两行（英文与短中文保持一行，长俄文与法文把工具折到第二行）、极窄窗口把所有操作留在最后一行、单个操作宽于整行时独占一行、极端字号下第二行溢出以横向滚动兜底、顺序保持与单行上限回退。`RecordControlLayoutTest`（5 个测试）覆盖按最宽状态标签计算固定宽度预算（与标签顺序无关）、较短的计时帧不会缩小控件、回退到 48 dp 最小宽度、空标签，以及内边距/指示点/间距/余量的宽度算术。设备上的 TalkBack 标签/焦点顺序、48 dp 触达目标、嵌套对话框动画、实时采集重启抖动与可滚动操作行行为仍待验证。峰值标签由 `PeakLabelLayout` 避让，并已在 API 37.2 模拟器的 320 dp/200% 字号下验证。

调音器指针仪表与目标已有 JVM 覆盖：±50 音分钳制、±5 音分准音区、偏低/偏高/中性方向、低置信度处理、平滑、刻度以及数值到角度/位置的几何（`TunerNeedleMathTest`，10 个测试），以及 Chromatic 与吉他/贝斯/尤克里里/小提琴/中提琴/大提琴预设、空弦目标（G3 196.00 Hz、D4 293.66 Hz、A4 440.00 Hz、E5 659.26 Hz）、自动最近目标与手动目标、真实音分与钳制指针偏转、`tunerPreset`/`tunerTarget` 持久化及旧偏好迁移（`TunerTargetsTest`，16 个测试）。`TunerToneTest`（9 个测试）覆盖相位连续 PCM16 生成、参考目标解析与播放器生命周期；可选的 `tunerReadoutConfidence` 会持久化到槽位，`PitchDetector` 覆盖禁用置信度时的 `ESTIMATE` 路径（`SettingsModeTest` 16 个测试、`ConfigSlotTest` 35 个测试、core `PitchDetectorTest` +1）。API 37.2 模拟器上 50.6 Hz 单音显示 G#1 偏低 43 音分、指针向左且低置信度，1 kHz 测试信号显示 B5 偏高 21 音分、清晰度 100% 且指针向右，小提琴 Auto 选中 E5（659.26 Hz）、手动 G 选中 G3（196.00 Hz），选择可持久化；该模拟器还验证了 API 30+ 全屏黑屏（隐藏系统栏、首次进入一次性系统确认、单次点击唤醒且采集继续）。居中准音指针（缺少 987.77 Hz 信号源）、TalkBack 指针朗读、API 26–29 旧版沉浸路径与非英语调音器字符串仍待验证。应用内语言选择器已有 JVM 覆盖：十种明确语言与本名、代码/标签/Locale 映射、下划线/脚本/地区变体、回退到系统默认与选择索引往返（`AppLanguageTest`，5 个测试）；`AppLocales` 持久化、Android 13+ 的 `LocaleManager` 及 `LocalizedActivity`/`LocalizedComponentActivity` 的语言包裹尚未在设备上测试，运行时重建、对话框/提示与语言选择器翻译字符串也仍待验证。

A3 单谱线漂移试验已有 JVM 覆盖：40/20/10 dB SNR 静止单音、5–200 Hz/s 已知扫频、快速与慢速交叉峰、短时峰值列表缺口与数字静音、样本时间驱动的漂移以及关联耗时（`PeakDriftTrialTest`，7 个测试）；试验仅保留结论；核心 `PeakTracker` 在慢速交叉后可能无提示跟随另一分支，因此 1.7.3 的应用层 `PeakTracker` 加入了显式 `HOLDING`/`LOST` 状态与有界搜索窗口。全部证据均来自 JVM 合成信号测试（无设备/ART 时序）。应用层跟踪器已有 JVM 覆盖：手动目标选择与取消自动种子/自动重捕（平坦或含噪声频谱即使存在可见峰也保持 `SEARCHING` 直到点选）、±max(5%·f, 25 Hz) 点选吸附窗口及回退到最近 bin、±max(3.5%·f, 15 Hz) 锁定窗口、邻峰更强时仍留在同一峰、`HOLDING` 最多 12 帧或 600 ms 后 `LOST`、缩放/平移使目标离开可见范围时失锁、Hz/s 变化率、轨迹保留/缺口（`PeakTrackerTest`，20 个测试）；`PeakTrackTextTest`（6 个测试）覆盖按 A4 基准的音名与 Hz/s 格式，`PeakTrackOverlayTest`（5 个测试）覆盖 2×–5× 谐波次数与叠加层几何。

离线学习中心已有 JVM 覆盖：确定性标题锚点（CJK、重复标题后缀、去除标点/符号但保留 `-` 与 `_`、代码围栏内的 `#` 行）、Markdown 块级与行内解析（标题、段落、嵌套与编号列表、引用块、分隔线、围栏代码、代码跨度内含竖线的表格、HTML 换行与内联图片标签的安全处理及原始 HTML 剥离）、两种语言的文档目录覆盖、语言选择与英文回退、相对/站内/外部/不安全链接解析、`LICENSE`/`NOTICE` 文本资源、真实文档的全部标题与链接可解析、每个设置 id 对应有效的中英文锚点，以及十个语言目录的 `learning_*` 字符串键集合一致（`LearningCenterTest`，23 个测试）。设备渲染、320 dp/200% 字号布局、浅色/深色配色、TalkBack 焦点与行内链接目标、图片解码与替代文本、外部浏览器与 API 33+ 返回行为、语言切换重建与长文档滚动仍待验证。

vNext 的 FFT 频率范围与帧率工作已有 JVM 覆盖：`SpectrumRangePolicyTest` 覆盖 FFT 奈奎斯特与频带模式上限，`SpectrumGridCacheTest` 覆盖 48 kHz 与 96 kHz 刻度网格，`SpectrumAnalyzerTest`/`PartialSpectrumTest` 覆盖 96 kHz 下到 47 kHz 的 FFT 帧以及封顶 20 kHz 的频带中心，`FrameRateGateTest`/`PerformanceActionTest` 覆盖 vsync 抽帧、投递/绘制 fps 分离与过载原因。24 kHz 以上的运行时行为、真实屏幕上的帧节拍与基准矩阵仍需设备验证。

渲染热路径、峰值标签布局与局部频谱策略已有 JVM 覆盖：`PeakLabelLayoutTest`（15 个测试）、`PeakLabelFormatTest`（4）、`SpectrumGridCacheTest`（9）、`SpectrumColumnSamplerTest`（5）、`FixedNumberTextTest`（2）、`PartialSpectrumTest`（8，核心）、`LiveSpectrumComputePolicyTest`（11）、`AutoDbRangeTest`（40）与 `CaptureWaterfallPolicyTest`（10）。保留历史在暂停/恢复及同配置重启后保持连续，由 `WaterfallResumeContinuityTest`（4 个测试）覆盖。自定义滤波由 `SignalFilterTest`（11，核心）、`CustomFilterConfigTest`（8）与 `ConfigSlotTest`（35）覆盖；回放传输由 `ReplayTransportTest`（9）、`ReplayCursorTest`（10）、`ReplayPacerSpeedTest`（10）与 `ReplayPauseSeekTest`（8）覆盖；HUD 与设置新增项由 `RealtimeAdvancedStatsTest`（8）、`MonitorOverlayTest`（24）、`TimeSpanControlTest`（5）与 `SettingsModeTest`（16）覆盖；工具由 `SignalToneGeneratorTest`（13，核心）、`TunerTargetCenteringTest`（6）、`LoudnessSessionTest`（5）、`LoudnessReadoutTest`（6，含偏移平移 dBFS 读数）与 `TunerToneTest`（9）覆盖；首次引导与校准由 `AudioSourceAvailabilityTest`（16）、`CalibrationGuideTest`（3）、`MicCorrectionEditorTest`（25）、`OnboardingTest`（25）与 `FrequencyResponseWizardTest`（47）覆盖。1.7.3 新增测试包括 `ThemeModeTest`（7 个测试：四档主题对系统夜间模式的解析、`forcedNight`、编解码与纯黑颜色映射）、`LoudnessSplOffsetTest`（5 个测试：关闭/钳制/非有限偏移与平移）、`DialogButtonRulesTest`（3 个测试：正/负/中性角色映射）、`WaterfallJitterFillTest`（6）、`PeakTrackerTest`（18）、`PeakTrackTextTest`（6）与 `PeakTrackOverlayTest`（5）；核心试验的 `PeakTrackerTest` 仍为 15 个测试。

调试 APK 已在模拟器上验证（麦克风权限与自动监看、测试信号采集、录制控件、SPLG 与 CSV 输出分离、回放、WAV 与压缩音频导入、响度、真峰值显示、频谱平均、显示平滑、仅采集模式、黑屏遮罩、示波器、首次手势引导、LeakCanary 与应用内语言切换）。上次验证之后新增的功能（自适应范围、基线、计权、SPL 偏移、麦克风校正、触发/分段录制、归档导出、实时显示检查、共享性能建议、会话状态/通知/输出报告、瀑布图频率轴历史失效、活动输出文件保护、初始化音源身份/回退、录制容量估算、可恢复文件导入导出、基线来源兼容性、成对实时实测、采集分析元数据与只读对比、按需完整性检查、保存恢复副本、键盘/TalkBack 无障碍替代操作、异步文件列表加载与行复用、仅录制分析优化、瀑布图调色板缓冲复用、EGL 上下文重建与原始电平瀑布调色板、复制读数选择器/剪贴板、文件分析回放暂停/继续、监听 HUD/录制控件/暂停监听、紧凑标题栏/悬浮统计窗/图标暂停控件、确认后的频段功率、配置槽位、校准向导、引导式频响校准、输入路由/声道选择、通用调音器预设/参考音播放/读数置信度选项、显示帧合并、主界面快捷调参与视图保留、组合式首次引导、移入标题操作行的快捷参数按钮、自适应标题布局与峰值标签避让、四档主题与纯黑、共享 UI 样式/组件与对话框按钮角色、峰值追踪及谐波与瀑布轨迹、阻尼自动 dB 范围与调整提示、默认折叠并可记住的统计窗、瀑布黑条填充、响度 SPL 偏移范围、CQT 频率小字、随模式变化的快捷参数、频响向导数字键盘、1.7.4 声学分析工具、按网格暂存的瀑布历史、最大保持网格归属、录音控件间的自动范围保留、窄主机统计窗与峰值标签引线）尚未在设备上手动验证。随后一次 API 37.2 模拟器验证覆盖了调音器模式、触发阈值预检、硬件能力检查（仅模拟器分类）、SAF 文档选择器导入/导出流程、上下文次级监看控件（长按复制读数、仅选区显示的频段功率、触发启用时显示的预检悬浮控件、设置中的实时显示与基线入口）以及紧凑的 Files 操作按钮；该次验证发现的 CSV/向导应用后校准开关未同步、Files 操作行过窄与提示重叠问题已修复。再一次 API 37.2 模拟器验证覆盖了调音器指针仪表（G#1 偏低与 B5 偏高读数及清晰度）、小提琴目标（自动 E5 与手动 G3）及选择持久化，以及 API 30+ 全屏黑屏（隐藏系统栏、首次进入出现一次性系统确认、单击唤醒并继续采集）；调音器居中音准指针（缺少 987.77 Hz 信号源）、API 26–29 旧版沉浸路径、TalkBack 指针朗读与非英语调音器字符串仍待验证。应用内语言选择器与简单/专业设置布局尚未在设备上验证，瀑布图两侧细线渲染仍待验证。签名的 release APK 已在本地独立验证（较早版本为 v2/v3 签名；v1.3.0、v1.4.0、v1.4.1 与 v1.4.4 为 v2、v3、v3.1 与 v3.2，K0 证书 SHA-256 `c5714ba64954347fca88463b9a61fa6892d47c87bc76be45503db6d9c3a307d0`）；v1.1.0 的 x86_64 拆分 APK 已安装在 Android 15 / API 37 模拟器上，启动与实时监看正常。v1.2.1、v1.3.0、v1.4.0、v1.4.1、v1.4.3 与 v1.4.4 universal release APK 已在本地验证，并已在 API 37 模拟器上安装以进行界面与性能检查；真实麦克风输入与 `armeabi-v7a` 的运行时行为仍未验证。v3.1/v3.2 混合开发版 APK（从 K0 基线覆盖升级为混合 APK）已在 API 37 模拟器上安装并启动，并会注册 256 MiB 前台内存预算。`:core` 有 328 个测试、`:app` 有 973 个 JVM 测试，全部通过。`:app:lintDebug` 通过且 0 errors，`:core:test`、`:app:testDebugUnitTest`、`:app:assembleDebug`、`:app:assembleRelease` 与 `:app:signReleaseV31V32` 均在本地通过。CI 在 push/PR/手动触发时运行 `:core:test`、`:app:testDebugUnitTest` 与 `:app:lintDebug`，不发布调试 APK。一次短时 API 37 模拟器 UX 验证覆盖了明暗主题主界面与设置、320 dp/200% 字号标题布局、录制、暂停监听、调音器预设/参考音、学习中心、首次引导重播、中英文语言切换与文件回放；`767cdc2` 之后还验证了首次引导校准入口、中文简单模式说明与自适应标题行。TalkBack 遍历、全部十种语言、真机输入/声道与声学校准路径仍待验证。

## 8. 架构概览

```
┌──────────────────────────── :app (Android) ────────────────────────────┐
│  AudioRecord ──► 环形缓冲 ──► 分析管线 ──► SpectrumFrame ──► 频谱视图   │
│  (或 WAV/SPLG/MP3/M4A/AAC/FLAC)  │                     └──► 瀑布图     │
│                                  ├──► SPLG 写入 (捕获)                  │
│                                  └──► 每秒统计 CSV                     │
│  前台服务（熄屏采集） · SAF 导入导出 · OpenGL ES 2.0 / Canvas 渲染     │
│  JNI ──► libpffft (arm64-v8a, armeabi-v7a, x86_64)                      │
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
- `:core` 组件：9 种 FFT 窗函数（`WindowFunction`）、`FftEngine` / `JTransformsFft`、`SpectrumAnalyzer`（FFT、1/3 倍频程与 Constant-Q 分析模式）、`SpectrumAverager`、`TruePeakDetector`、`ScopeMath`、`DisplayMap`、`PeakDetector`、`SpectralNoiseFloor`、`BandPowerIntegrator`、`RobustNoiseFloor`、`PitchDetector`、`LevelStats`、`LoudnessMeter`、`SignalFilter` / `FilterPreset`、`TestSignalGenerator`、`SplgFormat` / `SplgWriter`（周期 `fsync` 由专用守护线程执行） / `SplgReader` / `SplgMetadata`、`SplgAnalysisComparison`、`WavCodec`、`StatsCsvWriter`、`FrameProvenance` 与 `BaselineCompatibility`，以及 `core.acoustics` 分析器（`Rt60Analyzer`、`RoomModes` / `RoomModeAccumulator`、`ThdAnalyzer` / `ThdSweepResult`、`OrderAnalysis` / `OrderSpectrumAccumulator` / `OrderAnalyzer`）。
- `:app` 组件：`AnalysisSession`（监看/录制与回放工作线程，`onFrame` / `onWaveform` / `onLoudness` / `onStatus`，8192 点示波器波形环形缓冲，仅采集分支）、`PcmHopReader`（整跳 PCM 累积）、`SegmentWriter`（分段生命周期、电平快照与后台 CSV 行任务）、`RecordOnlyAnalysis`（仅采集分析：SPLG-only 跳过分析与 CSV 模式的滤波/环形缓冲/稀疏 FFT 路径）、`ActiveFilePolicy`（文件身份与活动输出操作检查）、`FileFailures` / `ImportNames` / `AtomicFiles` / `SplgFiles` / `FileTaskRunner`（文件失败分类、命名、原子发布、完整 SPLG 校验与后台任务）、`Exports`（暂存导入/导出与清理）、`AudioSourceIdentity` / `AudioSourceResolver`（请求/实际初始化音源身份与回退解析）、`StorageEstimate` / `StorageEstimateUi`（录制容量参考、可用空间快照与设置缓存）、`ReplayPacer`（绝对样本时钟回放节奏与抖动/节奏误差指标）、`ReplayPauseControl` / `ReplayPauseOwner`（跳步边界暂停门控、锁/条件等待与回放归属）、`MainViewModel`（会话 `StateFlow`，主界面会话 UI 状态的单一来源）、`SessionUiStateStore`（`MainViewModel` 使用的不依赖 Android 的状态推导/存储）、`Benchmark`、`LiveDisplayCheck`（实时显示检查状态机）、`PairedTrialTracker`（成对实时实测比较与恢复）、`CaptureMetadata`（录制分析元数据生成与只读对比）、`ReadingCopy` / `ReadingSnapshot` / `ReadingCopyFormat`（单帧读数快照、复制资格与格式化）、`AccessibilitySteps` / `AccessibilityUi`（无障碍步进/导航辅助、状态标签与朗读）、`IntegrityCheck`（按需 SPLG 完整性报告与结果行）、`RecoveryPlan` / `RecoveredCopies`（恢复副本资格、说明、校验与发布）、`PerformanceAction`（共享性能建议决策、告警滞回与绘制窗口跟踪）、`SessionReporting`（会话阶段、通知、输出计划与权限推导）、`SessionStatusUi`（资源化的会话/通知/输出文本）、`CaptureService`、`SpectraLogApplication`、`MemoryBudgetCompat`、`MainActivity`、`SettingsActivity`、`FilesActivity`、`FileListScanner` / `FileListRequestGate` / `FileListEntry` / `FileRowPolicy`（后台列表扫描、请求令牌、行元数据与操作策略）、`SpectrumView`、`ScopeFormat`、`ScopeView`、`Waterfall`（`WaterfallGlView` / `WaterfallCanvasView`，有界 12 级 × 512 行 × 512 列时间金字塔，时间跨度 5 s–1 h 可调，仅渲染原始电平）、`WaterfallGlPaletteState`（可复用 GL 调色板状态、调色板直接缓冲与标脏）、`WaterfallOverlay`、`PreviewViews`、`AudioDecode`、`ReplayCache`、`Playback`、`AppPrefs`、`ColormapData`、`Palettes`、`Ui`、`UiLabels`、`fft/NativeFft`、`fft/PffftNative`、`AnalysisContext`（会话来源与有效跳步）、`BaselineSnapshot`（内存基线帧、身份与网格），`BandPowerQuery` / `BandPowerPlan` / `BandPowerResult` / `BandPowerFormat`（频段选择校验、确认计划、积分结果与格式化），`ConfigSlot` / `ConfigSlotLibrary` / `ConfigSlotCodec` / `ConfigSlotStore` / `SlotSwitchPolicy`（具名本地配置槽位、版本化编码/存储、切换策略与脏状态），`CalibrationWizard` / `MicCorrectionCsvValidator` / `MicCorrectionWizardState` / `ReferenceLevelRecorder` / `SplOffsetWizardState`（校准 CSV 校验与预览、SPL 参考测量门槛、偏移计算与向导状态流），`DisplayFrameCoalescer`（用于显示帧工作的最新值单飞调度、待处理查询与清除），`TunerNeedleMath` / `TunerTargets` / `TunerToneGenerator` / `TunerTonePlayer` / `TunerNeedleView`（指针仪表几何与平滑、Chromatic 与乐器预设、参考音合成与播放及自定义仪表视图），`AppLanguage` / `AppLanguages` / `AppLocales` / `LocalizedActivity` / `LocalizedComponentActivity`（显示语言目录、持久化、Locale 绑定与语言感知 Activity 基类）。
- 1.7.3 组件：`ThemeMode.kt`（`AppTheme`、`ResolvedTheme`、`ThemeResolution`、`BlackThemeColors`）、`UiTheme`（解析主题、`color`、`wrap`、`applyActivityTheme`）、`LocalizedActivity` 中的 `AppearanceBinding`/`ThemeBinding`、`UiStyle`（设计令牌与辅助函数）、`UiComponents`（`numericField`/`textField`/`makeImeFriendly`、统一样式的按钮与对话框）、`DialogButtonRules`（按钮槽位 → 角色）、`AutoRangeHint`、`LoudnessSplOffset`、`WaterfallHistory` 黑条填充，以及应用层 `PeakTracker` / `PeakTrackText` / `PeakTrackHarmonics` / `TrackOverlayGeometry`。
- 1.7.4 组件：核心 `dev.spectralog.core.acoustics`（`Rt60Analyzer` / `Rt60Options` / `Rt60Result`、`RoomModes` / `RoomModeAccumulator` / `RoomModeResult`、`ThdAnalyzer` / `ThdOptions` / `ThdResult` / `ThdSweepResult`、`OrderAnalysisConfig` / `OrderSpectrumAccumulator` / `OrderAnalyzer`）；应用 `AcousticMeasurementActivity`、`AcousticInput`、`AcousticCsv`、`AcousticReadout`、`Rt60Readout`（`MIN_R_SQUARED = 0.5`）、`Rt60Activity`、`RoomModesActivity`、`ThdActivity`、`OrderActivity`、`OrderSpectrumChart`、`AutoRangeRestartPolicy`（`KEEP` / `HOLD_RANGE_RESET_STATS` / `RESET`）、`SpectrumHoldPolicy` 中的 `SpectrumHoldKey` / `FrequencyGrid` 归属、`WaterfallHistoryCache`（`DEFAULT_MAX_ENTRIES = 2`）、`PeakLabelLayout.labelLimit` / `needsLeader`、`MonitorOverlay` 的窄主机辅助与 `statsWindowWidthPx`，以及共享的 `LoudnessReadout.weightedPercentiles` 单位。
- 1.7.5 组件：`RoomExcitation`（`RoomExcitationSignal`、`PinkNoiseRenderer`、`LogSweepRenderer`、`writeWav`、`wavFileName`）、`RoomExcitationHint`（`shouldHint`）、`RoomModesActivity` 中的激励控件（播放/停止、信号切换、导出、引导面板）与 `WavCodec.writePcm16Mono`；应用层 `PeakTracker` 现在仅通过 `selectFrequency`（频谱点选）接收目标，不再自动种子。共享的 `AcousticMeasurementActivity.descriptionView` 对无参说明串使用 `getString` 并还原 `%%`→`%`，不再走 `String.format`（1.7.5 THD 崩溃修复）；`MainActivity` 的峰值追踪读数在窄屏上允许等待/失锁提示换行（可见时预留两行、最多显示三行）。`HeaderActionLayout.rows`（`MAX_ROWS = 2`）把可见的主界面操作贪心装入最多两行，保持录制、快捷参数、设置、文件与工具的顺序，`MainActivity.updateActionRows` 在行宽变化时以及 `applyConfig` 改变可见性后把视图在首选行与次行之间移动（宽屏保持单行右对齐；极端溢出仍由外层横向滚动显示）。`RecordControlLayout.requiredWidthPx` 用最宽状态标签（空闲、回放与 `00:00:00` 加内边距/指示点/余量，下限 48 dp）计算标题栏录制控件宽度，`MainActivity` 把控件及其触达目标外层固定为该宽度，因此状态切换不会移动右对齐的其它操作。
- 学习中心（离线文档）：`LearningCenterActivity`（平台 View，`LocalizedActivity`）通过 `MarkdownParser`/`MarkdownInline` 与 `LearningDocs` 列出并渲染五份打包文档（README、USAGE、ALGORITHMS、ARCHITECTURE、FORMAT），并提供**在线仓库**卡片，用于仅保留在仓库中的 VALIDATION、DEVELOPMENT 与 TODO；`SettingsHelpLinks` 为**查看章节**动作把设置 id 映射到文档锚点。`SyncLearningDocsTask`（`app/build.gradle.kts` 中的 `syncLearningDocs`）在每次构建时把仓库中的 `README.md`、`README.zh-CN.md`、`LICENSE`、`NOTICE`、`docs/**/*.md`（排除 VALIDATION、DEVELOPMENT、TODO 的中英文六份文件）与 `docs/images/**` 复制到生成资源 `learning/` 下，并通过 `androidComponents.onVariants` 注册；生成的副本只保留在构建目录中。
- 采集、服务生命周期、线程模型与渲染管线细节见 [ARCHITECTURE.md](ARCHITECTURE.md)；算法细节见 [ALGORITHMS.md](ALGORITHMS.md)。

## 9. 文件格式与数据

- **SPLG v1**：小端的只追加采集容器。32 字节文件头（`"SPLG"`、版本、编码、采样率、声道数、位深、每块帧数、起始时间、CRC32）+ 若干数据块（`"BLK1"`、payload 长度、帧数、flags、块时间戳、payload CRC32）+ 正常关闭时写入的 12 字节结束标记（`"END1"` + 总帧数）。payload 为 PCM16 原始字节；在 `PCM16_DEFLATE` 模式下若 zlib（RFC 1950）压缩能严格缩小体积，则该块改用压缩 payload（否则仍写原始 payload）。完整字段偏移与恢复规则见 [FORMAT.md](FORMAT.md)。
- **WAV / RF64**：导出为 PCM16 单声道 WAV；数据或 RIFF 长度超过4 GiB（`0xffffffff`）时写 RF64（含 `ds64` 块）。导入支持 PCM 8/16/24/32 位与 32 位 float、1–8 声道，多声道取均值下混为单声道 PCM16。
- **统计 CSV**：UTF-8，表头为 `timestamp_ms,rms_dbfs,peak_dbfs,noise_floor_dbfs,peak_hz,peak_db`，数值使用 `Locale.US` 格式化并逐行 flush。
- 字段级格式、CRC32、编码与崩溃恢复详见 [FORMAT.md](FORMAT.md)。

## 10. 文档与许可证约定

- 文档：`README.md`（默认英文，顶部含指向本中文版的链接）、`README.zh-CN.md`（简体中文）、`docs/ARCHITECTURE.md`、`docs/ALGORITHMS.md`、`docs/FORMAT.md`、`docs/DEVELOPMENT.md`（默认英文）、`docs/TODO.md`；中文版位于 `docs/zh-CN/`（`ARCHITECTURE.md`、`ALGORITHMS.md`、`FORMAT.md`、`DEVELOPMENT.md`、`TODO.md`）。
- 架构与模块概览：见第 8 节与 [ARCHITECTURE.md](ARCHITECTURE.md)。
- 许可证：原项目代码采用 MIT + NO CLAUDE License（MITNC-1.0，`LICENSE`，版权 “nkh0472”，2026；SPDX 自定义标识符 `LicenseRef-MITNC-1.0`）；第三方组件保留各自许可证并归入 `NOTICE`。新增第三方代码或依赖时，请同时更新 `NOTICE`，并把许可证原文放在对应目录（如 `vendor/pffft/LICENSE.txt`）。
- 色图：可用配色为 Viridis、Magma、Inferno、Plasma、Roseus、Roseus（reversed）、Grayscale；默认深色主题使用 Roseus，浅色主题使用 Roseus（reversed）。色图数据表位于 `app/src/main/kotlin/dev/spectralog/app/ColormapData.kt`，配色入口为 `Palettes`；第三方色图的许可（mpl-colormaps 为 CC0，Roseus 为 MIT，Copyright (c) 2021 Myungchul Keum）记录在 `NOTICE`，新增或替换色图数据时请同步维护。
- 描述功能时请区分已实现的功能与 [TODO.md](TODO.md) 中列出的事项，不要把待办事项写成现有能力。

## 11. 常见问题

| 现象 | 排查方向 |
| --- | --- |
| Gradle Wrapper 下载慢或超时 | 检查 `gradle/wrapper/gradle-wrapper.properties` 是否被改动；确认网络可访问腾讯镜像。CI 上以 `grep '^distributionUrl='` 输出确认已切到官方源 |
| 依赖解析失败（国内网络） | 加 `-PuseChinaMirrors=true`；首次启用后需重新解析依赖 |
| `SDK location not found` | 设置 `ANDROID_HOME` 或创建 `local.properties` |
| 找不到平台 37.2 / Build-Tools 37.0.0 / NDK / CMake | 用 `sdkmanager --install "platforms/android-37.2" "build-tools/37.0.0" "ndk/30.0.16248370" "cmake/4.4.5"` 安装（旧版工具用分号），并确认 `ANDROID_HOME` 指向同一 SDK |
| tag 构建在 “Validate release signing secrets” 步骤失败 | 按第 5.2 节配置全部 5 个 secret；Base64 必须是单行；混合密钥包必须是根目录包含 `hybrid-signing.properties` 的 zip |
| `:app:signReleaseV31V32` 提示混合密钥包目录不存在 | 设置 `SPECTRALOG_HYBRID_BUNDLE_DIR`，或在被忽略的根目录 `keystore.properties` 中添加 `hybridBundleDir=...`（见 5.1.1 节） |
| `:app:signReleaseV31V32` 提示找不到 apksigner | 安装 Android SDK Build-Tools 37.0.0，并设置 `ANDROID_HOME`、`ANDROID_SDK_ROOT` 或 `local.properties` 的 `sdk.dir` |
| 运行 `:app:assembleRelease` 报 `Incomplete release signing configuration` | 四个签名值必须全部提供且 keystore 文件存在；请提供四个 `SPECTRALOG_*` 环境变量或完整的 `keystore.properties` |
| release APK 未签名 | 当完全没有签名配置时属预期行为；release 构建没有 debug 密钥回退。提供全部四个签名值（或 `keystore.properties`）即可签名 |
| 旧的 debug 签名 APK 无法覆盖安装 release APK | 两者签名不同；请先卸载调试版本（必要时先导出采集文件），再安装 release APK |
| 配置缓存导致异常 | 临时加 `--no-configuration-cache` 确认是否相关；修好后再不加该参数运行 |
