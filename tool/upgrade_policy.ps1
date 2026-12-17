# Shared checks for aapt badging and verified apksigner output.
function Assert-HaruAbis {
    param([string[]]$Abis)
    if ($Abis.Count -ne 2 -or $Abis -cnotcontains "arm64-v8a" -or $Abis -cnotcontains "x86_64") {
        throw "Expected only arm64-v8a and x86_64, found: $($Abis -join ', ')"
    }
}

function Test-HaruPackage {
    param([Parameter(Mandatory)][string[]]$Badging, [string]$ExpectedVersion)

    if ($badging[0] -cnotmatch "^package: name='com[.]hanestl[.]flule34' versionCode='([0-9]+)' versionName='((?:0|[1-9][0-9]*)[.](?:0|[1-9][0-9]*)[.](?:0|[1-9][0-9]*)(?:-(?:alpha|beta|rc)[.][1-9][0-9]*)?)'") {
        throw "Unexpected package or version format"
    }
    $code = [long]$Matches[1]
    $name = $Matches[2]
    if ($ExpectedVersion -and $name -cne $ExpectedVersion) { throw "APK version differs from release tag" }
    if ($Badging -cnotcontains "sdkVersion:'24'") { throw "Expected minSdk 24" }
    $native = @($Badging -cmatch "^native-code:")
    if ($native.Count -ne 1 -or $native[0] -cnotmatch "^native-code:\s+'([^']+)'\s+'([^']+)'\s*$") {
        throw "Expected one native-code entry with two ABIs"
    }
    Assert-HaruAbis -Abis @($Matches[1], $Matches[2])
    $targets = @($Badging -cmatch "^targetSdkVersion:")
    if ($targets.Count -ne 1 -or $targets[0] -cnotmatch "^targetSdkVersion:'([0-9]+)'$" -or [int]$Matches[1] -lt 36) {
        throw "Expected targetSdk 36 or newer"
    }
    if ($Badging -contains "application-debuggable") { throw "Release must not be debuggable" }
    # The legacy updater compares versionName. Android also checks the split APK versionCode.
    if ($code -le 2052 -or [version]($name.Split('-')[0]) -le [version]"2.7.0") {
        throw "Not an upgrade from HaRu 2.7.0 (2052)"
    }
    [pscustomobject]@{ Name = $name; Code = $code }
}

function Assert-HaruInstallable {
    param([Parameter(Mandatory)][string[]]$Manifest)

    # Only uses-sdk caps the application. A permission can have its own maxSdkVersion.
    $node = ""
    $hasApplication = $false
    $hasSdk = $false
    foreach ($line in $Manifest) {
        $text = $line.TrimStart()
        if ($text -cmatch '^E: ([^ ]+)') {
            $node = $Matches[1]
            if ($node -ceq "application") { $hasApplication = $true }
            if ($node -ceq "uses-sdk") { $hasSdk = $true }
            continue
        }
        if ($node -ceq "uses-sdk" -and $text.StartsWith("A: android:maxSdkVersion")) {
            throw "Release must not cap maxSdkVersion"
        }
        if ($node -ceq "application" -and $text.StartsWith("A: android:testOnly") -and
            $text -cnotmatch "=[(]type 0x12[)]0x0+$") {
            throw "Release must not be testOnly"
        }
    }
    if (-not $hasApplication -or -not $hasSdk) { throw "Incomplete release manifest" }
}

function Assert-HaruBuildOutput {
    param([Parameter(Mandatory)]$Output, [Parameter(Mandatory)]$Package, [Parameter(Mandatory)][string]$FileName)
    if ($Output.artifactType.type -cne "APK" -or $Output.variantName -cne "release" -or
        $Output.applicationId -cne "com.hanestl.flule34" -or @($Output.elements).Count -ne 1) {
        throw "Expected one Gradle release APK"
    }
    $entry = $Output.elements[0]
    if ($FileName -cne "app-release.apk" -or $entry.outputFile -cne $FileName -or $entry.type -cne "SINGLE") {
        throw "APK is not the current signed build output"
    }
    if ($entry.versionName -cne $Package.Name -or [string]$entry.versionCode -cne [string]$Package.Code) {
        throw "APK version differs from Gradle output"
    }
}

function Get-HaruDownloadPathId {
    param([Parameter(Mandatory)][string[]]$Manifest)

    # Bound each provider by its indentation so another component cannot supply missing attributes.
    $package = @($Manifest -cmatch '^\s*A: package="com[.]hanestl[.]flule34(?:[.]nativedebug)?"')
    if ($package.Count -ne 1) { throw "Unexpected HaRu application ID" }
    $authority = ($package[0].Split('"')[1]) + ".downloads"
    $nodes = ($Manifest -join "`n") -csplit '(?m)(?=^      E: )'
    $providers = @($nodes | Where-Object {
        $_ -cmatch '^      E: provider\b' -and $_ -cmatch '(?m)^        A: android:name(?:\([^)]*\))?="com[.]hanestl[.]flule34[.]downloads[.]DownloadFileProvider"'
    })
    if ($providers.Count -ne 1) { throw "Expected one download provider" }
    $provider = $providers[0] -creplace '\(0x[0-9a-fA-F]+\)=', '='
    if ($provider -cnotmatch ('(?m)^        A: android:authorities="' + [regex]::Escape($authority) + '"') -or
        $provider -cnotmatch '(?m)^        A: android:exported=\(type 0x12\)0x0+$' -or
        $provider -cnotmatch '(?m)^        A: android:grantUriPermissions=\(type 0x12\)0x(?:ffffffff|1)$') {
        throw "Invalid download provider permissions or authority"
    }
    $meta = @($provider -csplit '(?m)(?=^        E: )' | Where-Object {
        $_ -cmatch '^        E: meta-data\b' -and $_ -cmatch '(?m)^          A: android:name="android[.]support[.]FILE_PROVIDER_PATHS"'
    })
    if ($meta.Count -ne 1 -or $meta[0] -cnotmatch '(?m)^          A: android:resource=@(0x[0-9a-fA-F]{8})$') {
        throw "Missing download paths reference"
    }
    return $Matches[1]
}

function Assert-HaruDownloadPaths {
    param([Parameter(Mandatory)][string[]]$Paths)
    $nodes = @($Paths -cmatch '^\s*E: ' )
    if ($nodes.Count -ne 2 -or $nodes[0] -cnotmatch '^E: paths\b' -or $nodes[1] -cnotmatch '^  E: external-path\b' -or
        @($Paths -cmatch '^    A: path="Download/Flule34/"').Count -ne 1) {
        throw "Unexpected shared download directory"
    }
}

function Assert-HaruSigner {
    param([Parameter(Mandatory)][string[]]$Certs)

    # Public certificate of the v2.6.2 ARM64 release.
    $expectedSigner = "dcaa6ff2d850d6353a32fe77d7f826155a47c368f070d06fff2df171c02283e6"
    # Count all certificate digests before accepting either apksigner format (Build Tools 36/37).
    $signers = @($Certs -match "certificate SHA-256 digest:")
    if ($signers.Count -ne 1 -or
        $signers[0].Trim() -notmatch "^(Signer #1|V2 Signer:) certificate SHA-256 digest: $expectedSigner$") {
        throw "Signing certificate does not match the existing HaRu distribution"
    }
}
