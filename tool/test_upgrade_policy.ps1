$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot "upgrade_policy.ps1")

function Assert-Rejected([scriptblock]$Check, [string]$Reason) {
    try {
        & $Check | Out-Null
    } catch {
        if ($_.Exception.Message -notlike "*$Reason*") { throw }
        return
    }
    throw "Expected rejection: $Reason"
}

# Synthetic metadata only. No signing material or APK is needed.
$header = "package: name='com.hanestl.flule34' versionCode='20053' versionName='2.7.1'"
$sdk = "sdkVersion:'24'"
$abi = "native-code: 'arm64-v8a' 'x86_64'"
$target = "targetSdkVersion:'36'"
$good = @($header, $sdk, $abi, $target)
$info = Test-HaruPackage $good "2.7.1"
if ($info.Code -ne 20053 -or $info.Name -ne "2.7.1") { throw "Wrong version parsed" }
foreach ($v in @("2.8.0-alpha.1", "2.8.0-beta.3", "2.8.0-rc.12")) {
    Test-HaruPackage ($good -replace "2[.]7[.]1", $v) $v | Out-Null
}
foreach ($v in @("2.8.0-rc.0", "2.8.0-rc.01", "2.8.0-debug", "2.8.0-rc", "02.8.0")) {
    Assert-Rejected { Test-HaruPackage ($good -replace "2[.]7[.]1", $v) } "Unexpected package"
}
Assert-Rejected { Test-HaruPackage ($good -replace "2[.]7[.]1", "2.8.0-rc.1") "2.8.0" } "release tag"
Assert-Rejected { Test-HaruPackage ($good -creplace "hanestl", "Hanestl") } "Unexpected package"
Assert-Rejected { Test-HaruPackage ($good -replace "flule34", "flule34.nativedebug") } "Unexpected package"
Assert-Rejected { Test-HaruPackage ($good + "application-debuggable") } "debuggable"
Assert-Rejected { Test-HaruPackage $good "2.8.0" } "release tag"
Assert-Rejected { Test-HaruPackage ($good -replace "20053", "2052") } "Not an upgrade"
Assert-Rejected { Test-HaruPackage ($good -replace "2[.]7[.]1", "2.7.0") } "Not an upgrade"
Assert-Rejected { Test-HaruPackage @($header, "sdkVersion:'25'", $abi) } "minSdk"
Test-HaruPackage @($header, $sdk, "native-code: 'x86_64' 'arm64-v8a'", $target) | Out-Null
Assert-Rejected { Test-HaruPackage @($header, $sdk, "native-code: 'arm64-v8a'", $target) } "native-code"
Assert-Rejected { Test-HaruPackage @($header, $sdk, "native-code: 'x86_64'", $target) } "native-code"
Assert-Rejected { Test-HaruPackage @($header, $sdk, "$abi 'x86'", $target) } "native-code"
Assert-Rejected { Test-HaruPackage ($good + $abi) } "native-code"
Assert-Rejected { Test-HaruPackage ($good -replace "x86_64", "armeabi-v7a") } "arm64-v8a and x86_64"

Assert-Rejected { Test-HaruPackage @($header, $sdk, $abi) } "targetSdk"
Assert-Rejected { Test-HaruPackage ($good -replace "'36'", "'35'") } "targetSdk"
Assert-Rejected { Test-HaruPackage ($good + $target) } "targetSdk"
$cap = "  A: android:maxSdkVersion(0x01010271)=(type 0x10)0x1c"
$only = "  A: android:testOnly(0x01010272)=(type 0x12)0xffffffff"
Assert-HaruInstallable @("E: uses-sdk", "E: uses-permission", $cap, "E: application", $only.Replace("0xffffffff", "0x0"))
Assert-Rejected { Assert-HaruInstallable @("E: uses-sdk", $cap, "E: application") } "maxSdkVersion"
Assert-Rejected { Assert-HaruInstallable @("E: uses-sdk", "E: application", $only) } "testOnly"
Assert-Rejected { Assert-HaruInstallable @("E: uses-sdk") } "Incomplete release manifest"
Assert-Rejected { Assert-HaruInstallable @("E: application") } "Incomplete release manifest"

$signer = "Signer #1 certificate SHA-256 digest: dcaa6ff2d850d6353a32fe77d7f826155a47c368f070d06fff2df171c02283e6"
$v2Signer = $signer.Replace("Signer #1", "V2 Signer:")
Assert-HaruSigner @($signer)
Assert-HaruSigner @("V2 Signer: certificate DN: example", $v2Signer, "V2 Signer: certificate SHA-1 digest: example")
Assert-Rejected { Assert-HaruSigner @("Signer #1 certificate DN: example") } "certificate"
Assert-Rejected { Assert-HaruSigner @($signer.Replace("dcaa", "0000")) } "certificate"
Assert-Rejected { Assert-HaruSigner @($signer, $signer.Replace("#1", "#2")) } "certificate"
Assert-Rejected { Assert-HaruSigner @($v2Signer.Replace("dcaa", "0000")) } "certificate"
Assert-Rejected { Assert-HaruSigner @($v2Signer, $v2Signer) } "certificate"
Assert-Rejected { Assert-HaruSigner @($signer, $v2Signer) } "certificate"
Assert-Rejected { Assert-HaruSigner @($v2Signer, $signer.Replace("#1", "#2")) } "certificate"
Assert-Rejected { Assert-HaruSigner @($signer.Replace("#1", "#2")) } "certificate"
Assert-Rejected { Assert-HaruSigner @($v2Signer.Replace("V2", "Unknown")) } "certificate"
Assert-Rejected { Assert-HaruSigner @($v2Signer.Substring(0, $v2Signer.Length - 1)) } "certificate"
Assert-Rejected { Assert-HaruSigner @($v2Signer.Replace("certificate", "public key")) } "certificate"

$entry = @{ type = "SINGLE"; outputFile = "app-release.apk"; versionName = "2.7.1"; versionCode = 20053 }
$metadata = @{ artifactType = @{ type = "APK" }; applicationId = "com.hanestl.flule34"; variantName = "release"; elements = @($entry) }
Assert-HaruBuildOutput $metadata $info "app-release.apk"
Assert-Rejected { Assert-HaruBuildOutput $metadata $info "old-release.apk" } "current signed build"
$entry.outputFile = "app-release-unsigned.apk"
Assert-Rejected { Assert-HaruBuildOutput $metadata $info "app-release.apk" } "current signed build"
$entry.outputFile = "app-release.apk"
$entry.versionCode = 20054
Assert-Rejected { Assert-HaruBuildOutput $metadata $info "app-release.apk" } "Gradle output"
$entry.versionCode = 20053
$entry.versionName = "2.7.2"
Assert-Rejected { Assert-HaruBuildOutput $metadata $info "app-release.apk" } "Gradle output"
$entry.versionName = "2.7.1"
$metadata.elements = @($entry, $entry)
Assert-Rejected { Assert-HaruBuildOutput $metadata $info "app-release.apk" } "one Gradle release"
$metadata.elements = @($entry)
$metadata.variantName = "debug"
Assert-Rejected { Assert-HaruBuildOutput $metadata $info "app-release.apk" } "one Gradle release"

$provider = @(
    '    A: package="com.hanestl.flule34"',
    '      E: provider (line=58)',
    '        A: android:name(0x01010003)="com.hanestl.flule34.downloads.DownloadFileProvider"',
    '        A: android:authorities="com.hanestl.flule34.downloads"',
    '        A: android:exported=(type 0x12)0x0',
    '        A: android:grantUriPermissions=(type 0x12)0xffffffff',
    '        E: meta-data',
    '          A: android:name="android.support.FILE_PROVIDER_PATHS"',
    '          A: android:resource=@0x7f100002'
)
if ((Get-HaruDownloadPathId $provider) -cne "0x7f100002") { throw "Wrong paths ID" }
Assert-Rejected { Get-HaruDownloadPathId ($provider -creplace "DownloadFileProvider", "OtherProvider") } "one download provider"
Assert-Rejected { Get-HaruDownloadPathId ($provider -creplace 'downloads"', 'wrong"') } "authority"
Assert-Rejected { Get-HaruDownloadPathId ($provider -creplace "0x0$", "0xffffffff") } "permissions"
Assert-Rejected { Get-HaruDownloadPathId ($provider -creplace "0xffffffff", "0x0") } "permissions"
Assert-Rejected { Get-HaruDownloadPathId ($provider[0..7] + "      E: provider" + $provider[8]) } "paths reference"
$paths = @("E: paths", "  E: external-path", '    A: path="Download/Flule34/"')
Assert-HaruDownloadPaths $paths
Assert-Rejected { Assert-HaruDownloadPaths ($paths -creplace "Download/Flule34/", "Download/") } "shared download directory"
Assert-Rejected { Assert-HaruDownloadPaths ($paths + "  E: root-path") } "shared download directory"
Assert-Rejected { Assert-HaruDownloadPaths ($paths -creplace "external-path", "files-path") } "shared download directory"
Write-Host "Upgrade policy passed: 11 accepted and 50 rejected cases"
