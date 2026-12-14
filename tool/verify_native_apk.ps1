param(
    [Parameter(Mandatory)][string]$Apk,
    [string]$AndroidSdk = $env:ANDROID_HOME
)

$ErrorActionPreference = "Stop"
$file = (Resolve-Path -LiteralPath $Apk).Path
$tools = Get-ChildItem -LiteralPath (Join-Path $AndroidSdk "build-tools") -Directory |
    Where-Object { $_.Name -match '^[0-9]+[.][0-9]+[.][0-9]+$' } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $tools) { throw "Android build-tools not found" }
$aapt = if ($env:OS -eq "Windows_NT") { "aapt.exe" } else { "aapt" }
$manifest = & (Join-Path $tools.FullName $aapt) dump xmltree $file AndroidManifest.xml
if ($LASTEXITCODE -ne 0) { throw "Cannot inspect APK manifest" }
if ($manifest -match 'UpgradeProbeActivity|[.]upgradecheck') { throw 'Upgrade rehearsal APK is not distributable' }
foreach ($component in @("HaruApp", "MainActivity", "player.PlaybackService")) {
    $name = [regex]::Escape("com.hanestl.flule34.$component")
    if (-not ($manifest -cmatch ('android:name(?:\([^)]*\))?="' + $name + '"'))) {
        throw "Missing native component: $component"
    }
}

. (Join-Path $PSScriptRoot "upgrade_policy.ps1")
$pathId = Get-HaruDownloadPathId -Manifest $manifest
# Release builds may shorten the compiled XML filename. Resolve it from the provider reference.
$pathFiles = @(& (Join-Path $tools.FullName $aapt) dump --values resources $file |
    Select-String -CaseSensitive -Pattern "^\s*resource $pathId \S+:xml/download_paths:" -Context 0,1 |
    ForEach-Object { $_.Context.PostContext })
if ($LASTEXITCODE -ne 0 -or $pathFiles.Count -ne 1 -or
    $pathFiles[0] -cnotmatch '^\s*\(string(?:8|16)?\) "(res/[^"\s]+[.]xml)"') {
    throw "Cannot resolve download paths resource"
}
$paths = & (Join-Path $tools.FullName $aapt) dump xmltree $file $Matches[1]
if ($LASTEXITCODE -ne 0) { throw "Cannot read download paths XML" }
Assert-HaruDownloadPaths -Paths $paths

$zip = [IO.Compression.ZipFile]::OpenRead($file)
try {
    $flutter = $zip.Entries.FullName -match '^(assets/flutter_assets/|lib/[^/]+/lib(flutter|app)[.]so$)'
    if ($flutter) { throw "Flutter runtime or assets found: $($flutter[0])" }
    $abis = @($zip.Entries.FullName -cmatch '^lib/[^/]+/[^/]+[.]so$' |
        ForEach-Object { $_.Split('/')[1] } | Sort-Object -CaseSensitive -Unique)
    Assert-HaruAbis -Abis $abis
    foreach ($asset in @(
        "support/LICENSE", "support/PRIVACY.md", "support/THIRD_PARTY_NOTICES.md",
        "curated_libraries/v1.json", "translations/rule34video_tags_zh.json",
        "translations/rule34video_categories_zh.json"
    )) {
        $entry = $zip.GetEntry("assets/$asset")
        if (-not $entry -or $entry.Length -eq 0) { throw "Missing or empty asset: $asset" }
    }
} finally {
    $zip.Dispose()
}
Write-Host "Native APK content verified: $([IO.Path]::GetFileName($file))"
