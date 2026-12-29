# Default to a local build. Public builds require an external PKCS12 keystore.
[CmdletBinding()]
param([string]$Sdk=$env:ANDROID_HOME, [switch]$Release)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (!$Sdk -and (Test-Path local.properties)) {
    $Sdk = ((Get-Content local.properties | Where-Object { $_ -like 'sdk.dir=*' }) -replace '^sdk.dir=', '') -replace '\\\\','\' -replace '\\:',':'
}
if (!$Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (!$Sdk) { throw 'Set ANDROID_HOME or pass -Sdk.' }
$tools = Join-Path $Sdk 'build-tools/34.0.0'
$keystore = Join-Path $HOME '.android/debug.keystore'
if ($Release) {
    $keystore = $env:NAI_RELEASE_KEYSTORE
    if (!$keystore -or !(Test-Path -LiteralPath $keystore -PathType Leaf) -or !$env:NAI_RELEASE_PASSWORD) {
        throw 'Set NAI_RELEASE_KEYSTORE and NAI_RELEASE_PASSWORD to sign a public APK.'
    }
} elseif (!(Test-Path -LiteralPath $keystore)) {
    & .\gradlew.bat :app:validateSigningDebug
    if ($LASTEXITCODE) { throw 'Unable to prepare the local signing key.' }
}
& .\gradlew.bat testDebugUnitTest lintDebug assembleRelease --console=plain
if ($LASTEXITCODE) { throw 'Build failed.' }
New-Item -ItemType Directory -Force -Path dist | Out-Null
$metadata = Get-Content app/build/outputs/apk/release/output-metadata.json -Raw | ConvertFrom-Json
$version = $metadata.elements[0].versionName
if ($Release) {
    $out = "dist/NAI-Utility-Tool-Android-$version.apk"
    $sign = @('--ks', $keystore, '--ks-pass', 'env:NAI_RELEASE_PASSWORD', '--ks-key-alias', 'nai-android')
    if ($env:NAI_RELEASE_LINEAGE) {
        # The minimum SDK is 28. Sign only with v3 so the previous private key stays offline.
        $sign += @('--lineage', $env:NAI_RELEASE_LINEAGE, '--rotation-min-sdk-version', '28',
                   '--v1-signing-enabled', 'false', '--v2-signing-enabled', 'false', '--v3-signing-enabled', 'true')
    }
} else {
    $out = "dist/NAI-Utility-Tool-$version.apk"
    $sign = @('--ks', $keystore, '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--ks-key-alias', 'androiddebugkey')
}
& "$tools/apksigner.bat" sign --v4-signing-enabled false @sign --out $out app/build/outputs/apk/release/app-release-unsigned.apk
if ($LASTEXITCODE) { throw 'Signing failed.' }
& "$tools/apksigner.bat" verify --verbose $out
if ($LASTEXITCODE) { throw 'Signature verification failed.' }
& "$tools/zipalign.exe" -c 4 $out
if ($LASTEXITCODE) { throw 'APK alignment check failed.' }
Get-FileHash -LiteralPath $out -Algorithm SHA256
if ($Release) {
    $sha = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
    "$sha  $(Split-Path -Leaf $out)" | Set-Content -Encoding ASCII -LiteralPath "$out.sha256"
}
foreach ($image in 'home','quota','advanced','edit','style','style-custom','normalize','shortcuts','automation','running','upscale','album','settings','inspect','tagger','tools','redraw','post') {
    Copy-Item -LiteralPath "app/build/$image.png" -Destination "dist/$image.png" -Force
}
