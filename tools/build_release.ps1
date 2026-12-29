<#
The one release command of AntiSpam Android (BUILD_APK.bat runs it). In this order, stopping at the first problem:
  1. gradlew test lint lintRelease assembleRelease (unit tests, both lint variants, signed release)
  2. checks the built APK: signed by exactly the one certificate in tools\release-cert.sha256, package, versionName and
     versionCode from app\build.gradle.kts, zip alignment
  3. copies it to dist\AntiSpam-Android-vX.Y.Z.apk - never over an existing file with other content
  4. writes the receipt build\release-receipts\AntiSpam-Android-vX.Y.Z.json; publishing accepts only an
     APK whose SHA-256 matches its receipt.
Copying and publishing the APK stay separate steps.
#>
param([switch]$Offline)
$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
$Package = 'ua.antispam.whocalls'
$gradleFile = Get-Content -LiteralPath (Join-Path $Root 'app\build.gradle.kts') -Raw
$version = [regex]::Match($gradleFile, 'versionName\s*=\s*"(\d+\.\d+\.\d+)"').Groups[1].Value
$code = [regex]::Match($gradleFile, 'versionCode\s*=\s*(\d+)').Groups[1].Value
if (-not $version -or -not $code) { throw 'Cannot read versionName / versionCode from app\build.gradle.kts.' }
$fileName = "AntiSpam-Android-v$version.apk"
$cert = @(Get-Content -LiteralPath (Join-Path $PSScriptRoot 'release-cert.sha256') | Where-Object { $_ -match '^[0-9a-f]{64}$' })
if ($cert.Count -ne 1) { throw 'tools\release-cert.sha256 must hold exactly one certificate SHA-256.' }
$cert = [string]$cert[0] # a plain string: Get-Content lines carry provider properties into ConvertTo-Json

# 1) tests, lint, release build
$gradleArgs = @('--console=plain', 'test', 'lint', 'lintRelease', 'assembleRelease')
if ($Offline) { $gradleArgs = @('--offline') + $gradleArgs }
& (Join-Path $Root 'gradlew.bat') -p $Root @gradleArgs
if ($LASTEXITCODE -ne 0) { throw "Gradle failed (exit $LASTEXITCODE): tests, lint or the release build did not pass." }

# 2) the APK itself
$built = Join-Path $Root 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path -LiteralPath $built)) { throw "No release APK at $built." }
$tools = Get-ChildItem (Join-Path $env:LOCALAPPDATA 'Android\Sdk\build-tools') | Sort-Object Name | Select-Object -Last 1
$certs = & (Join-Path $tools.FullName 'apksigner.bat') verify --print-certs $built 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { throw 'apksigner verify failed.' }
$digests = @([regex]::Matches($certs, 'certificate SHA-256 digest: ([0-9a-f]{64})') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique)
if ($digests.Count -ne 1 -or $digests[0] -cne $cert) { throw "The APK is not signed by exactly the release certificate ($($digests -join ', '))." }
$badging = & (Join-Path $tools.FullName 'aapt2.exe') dump badging $built 2>&1 | Out-String
if ($badging -notmatch "package: name='$([regex]::Escape($Package))' versionCode='$code' versionName='$([regex]::Escape($version))'") {
    throw 'The APK package / versionCode / versionName differ from app\build.gradle.kts.'
}
& (Join-Path $tools.FullName 'zipalign.exe') -c -P 16 4 $built | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'The APK is not zip-aligned.' }
$sha = (Get-FileHash -LiteralPath $built -Algorithm SHA256).Hash.ToLowerInvariant()

# 3) dist, versioned, never overwritten with other content
$dist = Join-Path $Root 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$target = Join-Path $dist $fileName
if (Test-Path -LiteralPath $target) {
    if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant() -cne $sha) {
        throw "dist\$fileName already exists with other content. Raise the version (or remove that file on purpose)."
    }
} else {
    Copy-Item -LiteralPath $built -Destination $target
    if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant() -cne $sha) { throw 'The copy in dist differs from the build.' }
}

# 4) the receipt the publish scripts ask for
$receipts = Join-Path $Root 'build\release-receipts'
New-Item -ItemType Directory -Force -Path $receipts | Out-Null
$receipt = [ordered]@{ fileName = $fileName; version = $version; versionCode = [int]$code; package = $Package; sha256 = $sha
    sizeBytes = (Get-Item -LiteralPath $target).Length; certificateSha256 = $cert
    checks = @('test', 'lint', 'lintRelease', 'assembleRelease', 'apksigner', 'aapt2-badging', 'zipalign'); builtAt = (Get-Date).ToString('o') }
[IO.File]::WriteAllText((Join-Path $receipts "$fileName.json"), ($receipt | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
"BUILD SUCCESSFUL: $target"
"SHA-256: $sha"
