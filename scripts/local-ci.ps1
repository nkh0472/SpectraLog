#requires -Version 7.0
<#
.SYNOPSIS
  Local CI for SpectraLog: builds and tests a committed or staged tree in a separate work directory.
.DESCRIPTION
  Exports the selected Git tree with git archive, runs core tests, builds the debug
  APK and runs lint in a clean work directory. Nothing is built inside the source
  checkout. Returns a non-zero exit code when any step fails.
.PARAMETER Config
  Path to the properties file. Defaults to local-ci.properties in the repository root.
  This file is gitignored and provides javaHome, androidHome, gradleUserHome and workRoot.
.PARAMETER Ref
  Commit, tag or branch to test. Defaults to HEAD.
.PARAMETER Index
  Test the current index (staged tree) instead of Ref. Used by the pre-commit hook.
.PARAMETER Release
  Also build the release variant (unsigned when no signing configuration exists).
  When the four SPECTRALOG_* signing variables and SPECTRALOG_HYBRID_BUNDLE_DIR
  are set, also run :app:signReleaseV31V32 and require the v3.1/v3.2 APK.
.PARAMETER UseChinaMirrors
  Pass -PuseChinaMirrors=true to Gradle.
#>
[CmdletBinding()]
param(
    [string]$Repo = '',
    [string]$Config = '',
    [string]$Ref = 'HEAD',
    [switch]$Index,
    [switch]$Release,
    [switch]$UseChinaMirrors,
    [string]$WorkRoot = '',
    [string]$JavaHome = '',
    [string]$AndroidHome = '',
    [string]$GradleUserHome = ''
)

$ErrorActionPreference = 'Stop'

function Read-LocalCiConfig([string]$Path) {
    $values = @{}
    foreach ($line in Get-Content -LiteralPath $Path -Encoding utf8) {
        $text = $line.Trim()
        if (-not $text -or $text.StartsWith('#')) { continue }
        $separator = $text.IndexOf('=')
        if ($separator -lt 1) { continue }
        $key = $text.Substring(0, $separator).Trim()
        $value = $text.Substring($separator + 1).Trim()
        if ($value.Length -ge 2 -and $value.StartsWith('"') -and $value.EndsWith('"')) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        $values[$key] = $value
    }
    return $values
}

if (-not $Repo) { $Repo = Split-Path -Parent $PSScriptRoot }
$Repo = (Resolve-Path -LiteralPath $Repo).Path
if (-not $Config) {
    $Config = if ($env:SPECTRALOG_CI_CONFIG) { $env:SPECTRALOG_CI_CONFIG }
    else { Join-Path $Repo 'local-ci.properties' }
}
if (-not (Test-Path -LiteralPath $Config)) {
    Write-Host "Local CI: configuration file not found: $Config" -ForegroundColor Red
    Write-Host 'Create local-ci.properties (gitignored) with javaHome, androidHome, gradleUserHome and workRoot.'
    exit 2
}
$configValues = Read-LocalCiConfig $Config

function Get-LocalCiSetting([string]$value, [string]$envName, [string]$key) {
    if ($value) { return $value }
    $environmentValue = [Environment]::GetEnvironmentVariable($envName)
    if ($environmentValue) { return $environmentValue }
    if ($configValues.ContainsKey($key)) { return [string]$configValues[$key] }
    return ''
}

$JavaHome = Get-LocalCiSetting $JavaHome 'SPECTRALOG_CI_JAVA_HOME' 'javaHome'
$AndroidHome = Get-LocalCiSetting $AndroidHome 'SPECTRALOG_CI_ANDROID_HOME' 'androidHome'
$GradleUserHome = Get-LocalCiSetting $GradleUserHome 'SPECTRALOG_CI_GRADLE_USER_HOME' 'gradleUserHome'
$WorkRoot = Get-LocalCiSetting $WorkRoot 'SPECTRALOG_CI_WORK_ROOT' 'workRoot'

$missing = @()
if (-not $JavaHome) { $missing += 'javaHome' }
if (-not $AndroidHome) { $missing += 'androidHome' }
if (-not $GradleUserHome) { $missing += 'gradleUserHome' }
if (-not $WorkRoot) { $missing += 'workRoot' }
if ($missing.Count -gt 0) {
    Write-Host ("Local CI: missing configuration: " + ($missing -join ', ')) -ForegroundColor Red
    exit 2
}

foreach ($path in @($JavaHome, $AndroidHome, $GradleUserHome)) {
    if (-not (Test-Path -LiteralPath $path)) {
        Write-Host "Local CI: required path not found: $path" -ForegroundColor Red
        exit 2
    }
}

$src = Join-Path $WorkRoot 'src'
$build = Join-Path $WorkRoot 'build'
$cache = Join-Path $WorkRoot 'project-cache'
$logs = Join-Path $WorkRoot 'logs'
$log = Join-Path $logs ("ci-" + (Get-Date -Format 'yyyyMMdd-HHmmss') + ".log")
New-Item -ItemType Directory -Force -Path $WorkRoot, $logs | Out-Null

if ($Index) {
    $revision = (& git -C $Repo write-tree).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($revision)) {
        Write-Host 'Local CI: git write-tree failed. Resolve conflicts and stage the changes.' -ForegroundColor Red
        exit 2
    }
    $label = "index $($revision.Substring(0, [Math]::Min(12, $revision.Length)))"
} else {
    $revision = $Ref
    $label = $Ref
    $short = (& git -C $Repo rev-parse --short=12 $revision 2>$null)
    if ($LASTEXITCODE -eq 0 -and $short) { $label = "$Ref ($short)" }
}

Write-Host "Local CI: $label"
Write-Host "  repo: $Repo"
Write-Host "  work: $WorkRoot"

foreach ($dir in @($src, $build, $cache)) {
    if (Test-Path -LiteralPath $dir) { Remove-Item -LiteralPath $dir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
}
$zip = Join-Path $WorkRoot 'source.zip'
if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }

& git -C $Repo archive --format=zip "--output=$zip" $revision
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $zip)) {
    Write-Host "Local CI: git archive failed for $revision" -ForegroundColor Red
    exit 2
}
Expand-Archive -LiteralPath $zip -DestinationPath $src -Force
Remove-Item -LiteralPath $zip -Force

$gradlew = Join-Path $src 'gradlew.bat'
if (-not (Test-Path -LiteralPath $gradlew)) {
    Write-Host "Local CI: gradlew.bat is missing from $revision" -ForegroundColor Red
    exit 2
}
$savedEnv = @{}
foreach ($name in @('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME')) {
    $savedEnv[$name] = [Environment]::GetEnvironmentVariable($name)
}
$savedErrorAction = $ErrorActionPreference

$tasks = @(':core:test', ':dsp-native:testDebugUnitTest', ':app:testDebugUnitTest', ':app:assembleDebug', ':app:lintDebug')
$k0Configured = ($env:SPECTRALOG_KEYSTORE -and $env:SPECTRALOG_KEYSTORE_PASSWORD -and
    $env:SPECTRALOG_KEY_ALIAS -and $env:SPECTRALOG_KEY_PASSWORD)
$hybridConfigured = $Release -and $k0Configured -and $env:SPECTRALOG_HYBRID_BUNDLE_DIR
if ($Release) {
    $tasks += ':app:assembleRelease'
    if ($hybridConfigured) { $tasks += ':app:signReleaseV31V32' }
}
$gradleArgs = @(
    '--console=plain',
    '--stacktrace',
    '--no-build-cache',
    # A single-use daemon stops when the build ends. A resident Gradle daemon
    # keeps inheriting the caller's stdout/stderr handles, so piping this
    # script's output (for example `| Select-Object -Last 20`) would wait for
    # the daemon instead of the build.
    '--no-daemon',
    '--project-cache-dir', $cache,
    "-PbuildRoot=$($build.Replace('\', '/'))"
)
if ($UseChinaMirrors) { $gradleArgs += '-PuseChinaMirrors=true' }
$gradleArgs += $tasks

try {
    $env:JAVA_HOME = $JavaHome
    $env:ANDROID_HOME = $AndroidHome
    $env:ANDROID_SDK_ROOT = $AndroidHome
    $env:GRADLE_USER_HOME = $GradleUserHome
    $ErrorActionPreference = 'Continue'
    Push-Location -LiteralPath $src
    try {
        & $gradlew @gradleArgs *> $log
        $exitCode = $LASTEXITCODE
    } finally {
        Pop-Location
    }
} finally {
    $ErrorActionPreference = $savedErrorAction
    foreach ($name in $savedEnv.Keys) {
        $value = $savedEnv[$name]
        if ($null -eq $value) { Remove-Item -Path "Env:$name" -ErrorAction SilentlyContinue }
        else { Set-Item -Path "Env:$name" -Value $value }
    }
}

$logTail = if (Test-Path -LiteralPath $log) {
    Get-Content -LiteralPath $log -Tail 20 -Encoding utf8
} else { @() }

if ($exitCode -ne 0) {
    Write-Host "Local CI FAILED: $label (exit $exitCode)" -ForegroundColor Red
    $logTail | ForEach-Object { Write-Host $_ }
    Write-Host "Full log: $log"
    exit $exitCode
}

$debugDir = Join-Path $build 'app\outputs\apk\debug'
$debugApk = Join-Path $debugDir 'app-debug.apk'
if (-not (Test-Path -LiteralPath $debugApk)) {
    Write-Host "Local CI FAILED: universal debug APK is missing: $debugApk" -ForegroundColor Red
    exit 3
}
if ($Release) {
    $releaseDir = Join-Path $build 'app\outputs\apk\release'
    if ($hybridConfigured) {
        $hybridApk = Join-Path $releaseDir 'app-release-v31-v32.apk'
        if (-not (Test-Path -LiteralPath $hybridApk)) {
            Write-Host "Local CI FAILED: v3.1/v3.2 release APK is missing: $hybridApk" -ForegroundColor Red
            exit 3
        }
        $releaseApks = @(Get-Item -LiteralPath $hybridApk)
    } else {
        $releaseApks = @(Get-ChildItem -LiteralPath $releaseDir -Filter 'app-release*.apk' -File -ErrorAction SilentlyContinue)
        if ($releaseApks.Count -eq 0) {
            Write-Host "Local CI FAILED: universal release APK is missing in $releaseDir" -ForegroundColor Red
            exit 3
        }
    }
}

Write-Host "LOCAL CI PASSED: $label"
Write-Host "  debug APK: $debugApk"
if ($Release) {
    $releaseApks | ForEach-Object { Write-Host "  release APK: $($_.FullName)" }
}
Write-Host "  log: $log"
exit 0
