param(
    [Parameter(Mandatory)][string]$Apk,
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$ExpectedVersion,
    [switch]$CheckBuildOutput
)

$ErrorActionPreference = "Stop"
$tools = Get-ChildItem -LiteralPath (Join-Path $AndroidSdk "build-tools") -Directory |
    Where-Object { $_.Name -match '^[0-9]+[.][0-9]+[.][0-9]+$' } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $tools) { throw "Android build-tools not found" }
$windowsHost = $env:OS -eq "Windows_NT"
$aaptName = if ($windowsHost) { "aapt.exe" } else { "aapt" }
$signerName = if ($windowsHost) { "apksigner.bat" } else { "apksigner" }
$file = (Resolve-Path -LiteralPath $Apk).Path
$badging = & (Join-Path $tools.FullName $aaptName) dump badging $file
if ($LASTEXITCODE -ne 0) { throw "Cannot inspect APK" }
. (Join-Path $PSScriptRoot "upgrade_policy.ps1")
$package = Test-HaruPackage -Badging $badging -ExpectedVersion $ExpectedVersion
$manifest = & (Join-Path $tools.FullName $aaptName) dump xmltree $file AndroidManifest.xml
if ($LASTEXITCODE -ne 0) { throw "Cannot inspect installation constraints" }
Assert-HaruInstallable -Manifest $manifest
if ($CheckBuildOutput) {
    $metadata = Join-Path (Split-Path -Parent $file) "output-metadata.json"
    $output = Get-Content -LiteralPath $metadata -Raw | ConvertFrom-Json
    Assert-HaruBuildOutput -Output $output -Package $package -FileName ([IO.Path]::GetFileName($file))
}
& (Join-Path $PSScriptRoot "verify_native_apk.ps1") -Apk $file -AndroidSdk $AndroidSdk

$certs = & (Join-Path $tools.FullName $signerName) verify --print-certs $file
if ($LASTEXITCODE -ne 0) { throw "Missing or invalid APK signature" }
Assert-HaruSigner -Certs $certs
Write-Host "Verified HaRu $($package.Name) ($($package.Code)), API 24, arm64-v8a + x86_64, release certificate matched"
