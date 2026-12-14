param(
    [string]$ApkDirectory = 'android\app\build\outputs\apk\release',
    [string]$AndroidSdk = $env:ANDROID_HOME
)

$ErrorActionPreference = 'Stop'
$resolvedDirectory = (Resolve-Path -LiteralPath $ApkDirectory).Path
$apks = @(Get-Item -LiteralPath (Join-Path $resolvedDirectory "app-release.apk") -ErrorAction SilentlyContinue)
if ($apks.Count -ne 1) {
    throw "未找到 app-release.apk，请先完成正式签名构建。未签名包不能发布。"
}

$ndk = Join-Path $AndroidSdk "ndk"
$readelf = if (Test-Path -LiteralPath $ndk -PathType Container) {
    $tool = if ($env:OS -eq "Windows_NT") { "llvm-readelf.exe" } else { "llvm-readelf" }
    Get-ChildItem -LiteralPath $ndk -Recurse -File -Filter $tool | Sort-Object FullName -Descending | Select-Object -First 1
}
if (-not $readelf) { Write-Warning "未找到 llvm-readelf，跳过 ELF 调试符号检查。" }

foreach ($apk in $apks) {
    Write-Host "正在验证 $($apk.Name)"
    & (Join-Path $PSScriptRoot "verify_upgrade.ps1") -Apk $apk.FullName -AndroidSdk $AndroidSdk -CheckBuildOutput

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($apk.FullName)
    $tempRoot = Join-Path ([IO.Path]::GetTempPath()) ('flule34-release-verify-' + [Guid]::NewGuid().ToString('N'))
    try {
        $nativeEntries = @($zip.Entries | Where-Object { $_.FullName -match '^lib/([^/]+)/[^/]+\.so$' })
        if (-not $nativeEntries) {
            throw "APK 中未找到原生库：$($apk.Name)"
        }
        if ($readelf) {
            New-Item -ItemType Directory -Force -Path $tempRoot | Out-Null
            $index = 0
            foreach ($entry in $nativeEntries) {
                $index += 1
                $tempFile = Join-Path $tempRoot ("$index-" + [IO.Path]::GetFileName($entry.FullName))
                $input = $entry.Open()
                $output = [IO.File]::Create($tempFile)
                try {
                    $input.CopyTo($output)
                }
                finally {
                    $output.Dispose()
                    $input.Dispose()
                }
                $sections = & $readelf.FullName -SW $tempFile 2>&1
                if ($LASTEXITCODE -ne 0) {
                    throw "无法检查 ELF：$($entry.FullName)"
                }
                if ($sections -match '\.(?:debug_|zdebug_)|\.symtab\b|\.strtab\b') {
                    throw "APK 包含调试符号 section：$($entry.FullName)"
                }
            }
            Write-Host 'ELF 调试 section：未发现'
        }
    }
    finally {
        $zip.Dispose()
        if (Test-Path -LiteralPath $tempRoot) {
            $resolvedTemp = [IO.Path]::GetFullPath($tempRoot)
            $systemTemp = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
            if (-not $resolvedTemp.StartsWith($systemTemp, [StringComparison]::OrdinalIgnoreCase)) {
                throw "拒绝清理系统临时目录之外的路径：$resolvedTemp"
            }
            Remove-Item -LiteralPath $resolvedTemp -Recurse -Force
        }
    }
}

$apks | Get-FileHash -Algorithm SHA256 |
    Sort-Object Path |
    Format-Table Algorithm, Hash, Path -AutoSize
