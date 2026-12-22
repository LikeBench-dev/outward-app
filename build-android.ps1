param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$SdkRoot,
    [switch]$CoreOnly,
    [switch]$Beta,
    [switch]$ApkOnly,
    [string]$BetaSigningConfig
)
$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot
$androidRoot = Join-Path $repoRoot 'mobile/android'
$toolsRoot = Join-Path $repoRoot '.tools/android'
function Get-OutwardSha256([string]$Path) {
    $stream = [System.IO.File]::OpenRead($Path)
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try { return [System.BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose(); $stream.Dispose() }
}
if ($CoreOnly -and $Beta) { throw 'Choose CoreOnly or Beta.' }
if ($CoreOnly -and $ApkOnly) { throw 'ApkOnly requires an APK build.' }
if (-not $JavaHome) { $JavaHome = Join-Path $toolsRoot 'jdk-21.0.13+9' }
if (-not $JavaHome -or -not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe'))) {
    throw 'Set JAVA_HOME or pass -JavaHome with a JDK 21 path.'
}
if (-not $CoreOnly -and -not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/jlink.exe'))) {
    throw 'Android APK builds require a complete JDK 21 with jlink, not a trimmed IDE runtime.'
}
$env:JAVA_HOME = $JavaHome
$env:GRADLE_USER_HOME = Join-Path $toolsRoot 'gradle-cache'
if (-not $SdkRoot) { $SdkRoot = Join-Path $toolsRoot 'sdk' }
$env:ANDROID_HOME = $SdkRoot
$tasks = @(':core:test')
if ($CoreOnly) { $tasks += '-PcoreOnly=true' }
if (-not $CoreOnly) {
    if (-not (Test-Path -LiteralPath (Join-Path $androidRoot 'app/libs/libbox.aar'))) {
        throw 'Build the pinned libbox first: mobile/android/scripts/build-libbox.ps1'
    }
    $debugKey = Join-Path $toolsRoot 'debug.keystore'
    if (-not $Beta -and -not (Test-Path -LiteralPath $debugKey)) {
        & (Join-Path $JavaHome 'bin/keytool.exe') -genkeypair -keystore $debugKey -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Outward Development,C=US'
        if ($LASTEXITCODE -ne 0) { throw 'Could not create a local debug key.' }
    }
    if ($Beta) { $tasks += @('-PoutwardTestBuildType=beta', ':app:assembleBeta', ':app:assembleBetaAndroidTest', ':app:lintBeta') }
    else { $tasks += @(':app:assembleDebug', ':app:assembleDebugAndroidTest', ':app:lintDebug') }
}
try {
    if ($Beta) {
        if (-not $BetaSigningConfig) { $BetaSigningConfig = Join-Path $toolsRoot 'beta-signing/signing.json' }
        $signer = Get-Content -LiteralPath $BetaSigningConfig -Raw | ConvertFrom-Json
        if ($signer.purpose -ne 'LOCAL_VALIDATION_ONLY_NOT_PUBLIC_RELEASE') { throw 'Beta requires an explicitly labelled local validation signer.' }
        $env:OUTWARD_BETA_KEYSTORE = $signer.storeFile
        $env:OUTWARD_BETA_STORE_PASSWORD = $signer.storePassword
        $env:OUTWARD_BETA_KEY_ALIAS = $signer.keyAlias
        $env:OUTWARD_BETA_KEY_PASSWORD = $signer.keyPassword
    }
    & (Join-Path $androidRoot 'gradlew.bat') -p $androidRoot @tasks --no-daemon
} finally {
    if ($Beta) { @('OUTWARD_BETA_KEYSTORE','OUTWARD_BETA_STORE_PASSWORD','OUTWARD_BETA_KEY_ALIAS','OUTWARD_BETA_KEY_PASSWORD') | ForEach-Object { Remove-Item "Env:$_" -ErrorAction SilentlyContinue } }
}
if ($LASTEXITCODE -ne 0) { throw 'Android build/checks failed; no APK was copied.' }
$hostEngine = Join-Path $repoRoot 'bin/sing-box.exe'
if (Test-Path -LiteralPath $hostEngine) {
    $expectedVersion = (Get-Content -LiteralPath (Join-Path $repoRoot 'SING_BOX_VERSION') -Raw).Trim()
    $engineVersion = & $hostEngine version
    if ($LASTEXITCODE -ne 0 -or $engineVersion[0] -ne "sing-box version $expectedVersion") {
        throw 'Host engine version differs from SING_BOX_VERSION; no APK was copied.'
    }
    $configs = Get-ChildItem -LiteralPath (Join-Path $androidRoot 'core/build/synthetic-configs') -Filter '*.json'
    if ($configs.Count -eq 0) { throw 'Core tests did not generate engine fixtures.' }
    foreach ($config in $configs) {
        & $hostEngine check -c $config.FullName
        if ($LASTEXITCODE -ne 0) { throw "Engine rejected synthetic fixture $($config.Name); no APK was copied." }
    }
    Write-Output "Pinned engine accepted $($configs.Count) Android configurations."
}
if (-not $CoreOnly) {
    if ($Beta) {
        $aar = Join-Path $androidRoot 'app/libs/libbox.aar'
        $native = Get-Content -LiteralPath "$aar.build.json" -Raw | ConvertFrom-Json
        if ($native.sha256 -ne (Get-OutwardSha256 $aar)) { throw 'Native provenance is stale; rebuild libbox.' }
    }
    $output = if ($ApkOnly) { Join-Path $repoRoot 'installer-output' } else { Join-Path $repoRoot 'installer-output/android' }
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    $variant = if ($Beta) { 'beta' } else { 'debug' }
    $metadata = Get-Content -LiteralPath (Join-Path $androidRoot "app/build/outputs/apk/$variant/output-metadata.json") -Raw | ConvertFrom-Json
    $versionName = $metadata.elements[0].versionName
    $fileVersion = if (-not $Beta) {
        "$versionName-debug"
    } elseif ($ApkOnly) {
        $versionName -replace '-beta\d+$', ''
    } else {
        "$versionName-LOCAL-TEST-beta"
    }
    $apk = Join-Path $output "Outward-Android-$fileVersion.apk"
    Copy-Item -LiteralPath (Join-Path $androidRoot "app/build/outputs/apk/$variant/app-$variant.apk") -Destination $apk
    if (-not $ApkOnly) {
        $hash = Get-OutwardSha256 $apk
        [System.IO.File]::WriteAllText("$apk.sha256", "$hash  $(Split-Path $apk -Leaf)`n", [System.Text.UTF8Encoding]::new($false))
    }
    Write-Output "APK: $apk"
    if ($Beta -and -not $ApkOnly) {
        $buildInfo = [ordered]@{
            purpose = 'LOCAL_VALIDATION_ONLY_NOT_PUBLIC_RELEASE'
            versionName = $versionName; versionCode = $metadata.elements[0].versionCode
            packageName = 'app.outward.android'; apkSha256 = $hash; native = $native
            sourceCommit = (& git -C $repoRoot rev-parse HEAD).Trim()
            sourceHasUncommittedChanges = [bool](& git -C $repoRoot status --porcelain)
        }
        [System.IO.File]::WriteAllText("$apk.build.json", ($buildInfo | ConvertTo-Json -Depth 6), [System.Text.UTF8Encoding]::new($false))
    }
}
