<#
.SYNOPSIS
    Verifies that packaged native libraries are aligned for Android 16 KB page sizes.

.DESCRIPTION
    Inspects ELF program headers (PT_LOAD p_align) of every native library found in
    the given APK files, .so files, or directories (recursively). 64-bit ABIs
    (arm64-v8a, x86_64) must have every LOAD segment aligned to at least 16 KB.
    The 32-bit armeabi-v7a ABI keeps the NDK default 4 KB alignment and is reported
    as exempt unless -RequireAllAbis is passed; 16 KB page-size devices run 64-bit
    native code.

    For APK inputs the script also runs zipalign -c -P 16 -v 4 when zipalign can be
    located (pass -ZipAlignExe or set ANDROID_HOME).

.EXAMPLE
    pwsh -NoProfile -File scripts/verify-native-16kb.ps1 -Path app/build/outputs/apk/debug/app-debug.apk
#>
param(
    [Parameter(Mandatory = $true)]
    [string[]]$Path,
    [switch]$RequireAllAbis,
    [string]$ZipAlignExe
)

$ErrorActionPreference = 'Stop'

try {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
} catch {
    # PowerShell 7 already has the assembly loaded.
}

function Get-U16([byte[]]$bytes, [int]$offset) {
    return [BitConverter]::ToUInt16($bytes, $offset)
}

function Get-U32([byte[]]$bytes, [int]$offset) {
    return [BitConverter]::ToUInt32($bytes, $offset)
}

function Get-U64([byte[]]$bytes, [int]$offset) {
    return [BitConverter]::ToUInt64($bytes, $offset)
}

function Get-ElfInfo([byte[]]$bytes, [string]$label) {
    if ($bytes.Length -lt 52 -or $bytes[0] -ne 0x7F -or $bytes[1] -ne [byte][char]'E' -or
        $bytes[2] -ne [byte][char]'L' -or $bytes[3] -ne [byte][char]'F') {
        throw "$label is not an ELF file"
    }
    $elfClass = $bytes[4]
    $littleEndian = $bytes[5] -eq 1
    if ($elfClass -ne 1 -and $elfClass -ne 2) {
        throw "$label has unknown ELF class $elfClass"
    }
    if (-not $littleEndian) {
        throw "$label is not little-endian"
    }
    $is64 = $elfClass -eq 2
    $phoff = if ($is64) { Get-U64 $bytes 32 } else { [uint64](Get-U32 $bytes 28) }
    $phentsize = [int](Get-U16 $bytes $(if ($is64) { 54 } else { 42 }))
    $phnum = [int](Get-U16 $bytes $(if ($is64) { 56 } else { 44 }))
    if ($phoff -eq 0 -or $phnum -eq 0) {
        throw "$label has no program headers"
    }
    $aligns = New-Object System.Collections.Generic.List[uint64]
    for ($i = 0; $i -lt $phnum; $i++) {
        $ph = [int]$phoff + $i * $phentsize
        if ($ph + $phentsize -gt $bytes.Length) {
            throw "$label has a truncated program header table"
        }
        $pType = Get-U32 $bytes $ph
        if ($pType -eq 1) { # PT_LOAD
            $pAlign = if ($is64) { Get-U64 $bytes ($ph + 48) } else { [uint64](Get-U32 $bytes ($ph + 28)) }
            $aligns.Add($pAlign)
        }
    }
    return [pscustomobject]@{
        Is64   = $is64
        Aligns = $aligns
    }
}

function Resolve-ZipAlign {
    param([string]$Explicit)
    if ($Explicit -and (Test-Path -LiteralPath $Explicit)) {
        return (Resolve-Path -LiteralPath $Explicit).Path
    }
    $roots = @()
    if ($env:ANDROID_HOME) { $roots += $env:ANDROID_HOME }
    if ($env:ANDROID_SDK_ROOT) { $roots += $env:ANDROID_SDK_ROOT }
    foreach ($root in $roots) {
        $buildTools = Join-Path $root 'build-tools'
        if (Test-Path -LiteralPath $buildTools) {
            $candidate = Get-ChildItem -LiteralPath $buildTools -Directory -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending |
                ForEach-Object { Join-Path $_.FullName 'zipalign.exe' } |
                Where-Object { Test-Path -LiteralPath $_ } |
                Select-Object -First 1
            if ($candidate) { return $candidate }
        }
    }
    return $null
}

$script:failures = 0
$script:checked = 0

function Test-NativeLibrary {
    param(
        [byte[]]$Bytes,
        [string]$Label,
        [string]$Abi
    )
    $info = Get-ElfInfo -bytes $Bytes -label $Label
    $is64Abi = $Abi -eq 'arm64-v8a' -or $Abi -eq 'x86_64'
    $needs16k = $info.Is64 -or $is64Abi -or $RequireAllAbis
    $required = if ($needs16k) { [uint64]16384 } else { [uint64]4096 }
    $exempt = (-not $needs16k)
    if ($info.Aligns.Count -eq 0) {
        Write-Host "FAIL $Label : no PT_LOAD segment"
        $script:failures++
        return
    }
    $minAlign = ($info.Aligns | Measure-Object -Minimum).Minimum
    $script:checked++
    $alignList = ($info.Aligns | ForEach-Object { ('0x{0:X}' -f $_) }) -join ','
    if ($minAlign -lt $required) {
        Write-Host "FAIL $Label : LOAD align $alignList < required 0x$('{0:X}' -f $required)"
        $script:failures++
    } elseif ($exempt) {
        Write-Host "OK   $Label : LOAD align $alignList (32-bit exempt, 4 KB minimum)"
    } else {
        Write-Host "OK   $Label : LOAD align $alignList (required 0x$('{0:X}' -f $required))"
    }
}

$zipalign = Resolve-ZipAlign -Explicit $ZipAlignExe

foreach ($inputPath in $Path) {
    if (-not (Test-Path -LiteralPath $inputPath)) {
        Write-Host "FAIL $inputPath : path not found"
        $script:failures++
        continue
    }
    $resolved = (Resolve-Path -LiteralPath $inputPath).Path
    $item = Get-Item -LiteralPath $resolved
    $files = @()
    if ($item.PSIsContainer) {
        $files = @(Get-ChildItem -LiteralPath $resolved -Recurse -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Extension -eq '.so' -or $_.Extension -eq '.apk' })
    } else {
        $files = @($item)
    }
    foreach ($file in $files) {
        if ($file.Extension -eq '.apk') {
            if (-not $zipalign) {
                Write-Warning "zipalign not found; skipping APK zip-alignment check for $($file.FullName)"
            } else {
                $zipOutput = & $zipalign -c -P 16 -v 4 $file.FullName 2>&1
                if ($LASTEXITCODE -ne 0) {
                    Write-Host "FAIL $($file.Name) : zipalign -c -P 16 -v 4 failed"
                    $zipOutput | Select-Object -Last 5 | ForEach-Object { Write-Host "  $_" }
                    $script:failures++
                } else {
                    Write-Host "OK   $($file.Name) : zipalign -P 16 check passed"
                }
            }
            $zip = [System.IO.Compression.ZipFile]::OpenRead($file.FullName)
            try {
                $soEntries = @($zip.Entries | Where-Object { $_.FullName -match '^lib/[^/]+/[^/]+\.so$' })
                if ($soEntries.Count -eq 0) {
                    Write-Warning "$($file.Name) contains no lib/<abi>/*.so entries"
                }
                foreach ($entry in $soEntries) {
                    $abi = ($entry.FullName -split '/')[1]
                    $stream = $entry.Open()
                    $ms = New-Object System.IO.MemoryStream
                    try {
                        $stream.CopyTo($ms)
                        $bytes = $ms.ToArray()
                    } finally {
                        $stream.Dispose()
                        $ms.Dispose()
                    }
                    Test-NativeLibrary -Bytes $bytes -Label "$($file.Name)!$($entry.FullName)" -Abi $abi
                }
            } finally {
                $zip.Dispose()
            }
        } else {
            $bytes = [System.IO.File]::ReadAllBytes($file.FullName)
            $abi = $null
            if ($file.Directory -and $file.Directory.Name -in @('arm64-v8a', 'armeabi-v7a', 'x86_64')) {
                $abi = $file.Directory.Name
            }
            Test-NativeLibrary -Bytes $bytes -Label $file.FullName -Abi $abi
        }
    }
}

Write-Host ("Checked {0} native libraries, {1} failure(s)." -f $script:checked, $script:failures)
if ($script:failures -gt 0) {
    exit 1
}
exit 0
