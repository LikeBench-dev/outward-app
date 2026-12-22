param(
    [string]$JavaHome,
    [switch]$InstallSdk,
    [switch]$InstallJdk,
    [switch]$InstallGo
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$toolsRoot = Join-Path $repoRoot '.tools/android'
$downloads = Join-Path $toolsRoot 'downloads'
New-Item -ItemType Directory -Force -Path $downloads | Out-Null

function Get-VerifiedArchive([string]$Url, [string]$Path, [string]$Sha256) {
    if (Test-Path -LiteralPath $Path) {
        if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ieq $Sha256) { return }
        throw "Checksum mismatch in cached archive: $Path"
    }
    $partial = "$Path.partial"
    & curl.exe --fail --location --retry 3 --silent --show-error --output $partial $Url
    if ($LASTEXITCODE -ne 0) { throw "Download failed: $Url" }
    if ((Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash -ine $Sha256) {
        throw "Checksum mismatch: $Url"
    }
    Move-Item -LiteralPath $partial -Destination $Path
}

if ($InstallJdk) {
    $archive = Join-Path $downloads 'jdk21.zip'
    Get-VerifiedArchive 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13%2B9/OpenJDK21U-jdk_x64_windows_hotspot_21.0.13_9.zip' $archive 'a4dbaa05fca4bd89d84584e58c459bd732efebb1722af80ab13c6516832004f9'
    if (-not (Test-Path (Join-Path $toolsRoot 'jdk-21.0.13+9/bin/jlink.exe'))) { Expand-Archive -LiteralPath $archive -DestinationPath $toolsRoot -Force }
    $JavaHome = Join-Path $toolsRoot 'jdk-21.0.13+9'
}
if ($InstallGo) {
    $archive = Join-Path $downloads 'go1.25.11.windows-amd64.zip'
    Get-VerifiedArchive 'https://go.dev/dl/go1.25.11.windows-amd64.zip' $archive 'b7401f1b41517428e537493316256fb7cf03c66a130a0103ab07f3a2152e2112'
    if (-not (Test-Path (Join-Path $toolsRoot 'go/bin/go.exe'))) { Expand-Archive -LiteralPath $archive -DestinationPath $toolsRoot -Force }
}
if (-not $JavaHome) { $JavaHome = $env:JAVA_HOME }
if (-not $JavaHome -or -not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/javac.exe'))) {
    throw 'Pass -JavaHome pointing to a JDK 21 directory (not a JRE).'
}
$env:JAVA_HOME = (Resolve-Path -LiteralPath $JavaHome).Path
$env:GRADLE_USER_HOME = Join-Path $toolsRoot 'gradle-cache'
$gradleVersion = '8.13'
$gradle = Join-Path $toolsRoot "gradle-$gradleVersion/bin/gradle.bat"
if (-not (Test-Path -LiteralPath $gradle)) {
    $archive = Join-Path $downloads "gradle-$gradleVersion-bin.zip"
    Get-VerifiedArchive "https://services.gradle.org/distributions/gradle-$gradleVersion-bin.zip" $archive '20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78'
    Expand-Archive -LiteralPath $archive -DestinationPath $toolsRoot -Force
}
& $gradle --version
if ($LASTEXITCODE -ne 0) { throw 'Gradle verification failed.' }

if ($InstallSdk) {
    $sdkRoot = Join-Path $toolsRoot 'sdk'
    $sdkManager = Join-Path $sdkRoot 'cmdline-tools/latest/bin/sdkmanager.bat'
    if (-not (Test-Path -LiteralPath $sdkManager)) {
        $archive = Join-Path $downloads 'commandlinetools-win-15859902.zip'
        Get-VerifiedArchive 'https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip' $archive '90ae805d20434428bffcb699c290860f19bb5f66a67e6b330067e3de801fb04a'
        $staging = Join-Path $toolsRoot 'sdk-staging'
        Expand-Archive -LiteralPath $archive -DestinationPath $staging -Force
        $latest = Join-Path $sdkRoot 'cmdline-tools/latest'
        New-Item -ItemType Directory -Force -Path $latest | Out-Null
        Copy-Item -Path (Join-Path $staging 'cmdline-tools/*') -Destination $latest -Recurse -Force
    }
    $env:ANDROID_HOME = $sdkRoot
    Write-Output "SDK manager: $sdkManager"
    Write-Output 'Install SDK packages with sdkmanager after reviewing its license prompts.'
}
Write-Output "JAVA_HOME=$env:JAVA_HOME"
Write-Output "GRADLE_USER_HOME=$env:GRADLE_USER_HOME"
Write-Output "Gradle=$gradle"
