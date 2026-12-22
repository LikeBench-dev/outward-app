param(
    [string]$GoExecutable,
    [string]$SdkRoot,
    [string]$JavaHome,
    [string]$Targets = 'android/arm64,android/amd64'
)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$toolsRoot = Join-Path $repoRoot '.tools/android'
if (-not $SdkRoot) { $SdkRoot = Join-Path $toolsRoot 'sdk' }
if (-not $JavaHome) { $JavaHome = $env:JAVA_HOME }
if (-not $GoExecutable) { $GoExecutable = Join-Path $toolsRoot 'go/bin/go.exe' }
foreach ($required in @($GoExecutable, (Join-Path $SdkRoot 'ndk/28.0.13004108'), (Join-Path $JavaHome 'bin/javac.exe'))) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Missing build prerequisite: $required" }
}
# gomobile writes an unquoted CC command. Use the Windows short path for SDKs
# inside workspaces such as C:\Home Projects; do not move or patch the SDK.
if ($SdkRoot.Contains(' ')) {
    if (-not ('Outward.Android.NativePaths' -as [type])) {
        Add-Type -TypeDefinition @'
using System.Text;
using System.Runtime.InteropServices;
namespace Outward.Android {
    public static class NativePaths {
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        public static extern uint GetShortPathName(string path, StringBuilder output, uint size);
    }
}
'@
    }
    $shortPath = New-Object System.Text.StringBuilder 4096
    $length = [Outward.Android.NativePaths]::GetShortPathName((Resolve-Path -LiteralPath $SdkRoot).Path, $shortPath, 4096)
    if ($length -eq 0 -or $shortPath.ToString().Contains(' ')) { throw 'gomobile requires an SDK path without spaces (or enabled Windows short names).' }
    $SdkRoot = $shortPath.ToString()
}
$env:JAVA_HOME = $JavaHome
$env:ANDROID_HOME = $SdkRoot
$env:ANDROID_NDK_HOME = Join-Path $SdkRoot 'ndk/28.0.13004108'
$env:GOPATH = Join-Path $toolsRoot 'go-work'
$env:GOCACHE = Join-Path $toolsRoot 'go-cache'
$env:PATH = "$(Join-Path $env:GOPATH 'bin');$(Split-Path $GoExecutable);$JavaHome\bin;$env:PATH"
$source = Join-Path $toolsRoot 'sing-box-src'
$version = (Get-Content (Join-Path $repoRoot 'SING_BOX_VERSION') -Raw).Trim()
if ($version -ne '1.13.14') { throw 'Revalidate mobile API/build pins before changing SING_BOX_VERSION.' }
if (-not (Test-Path -LiteralPath (Join-Path $source '.git'))) {
    & git clone --depth 1 --branch "v$version" https://github.com/SagerNet/sing-box.git $source
    if ($LASTEXITCODE -ne 0) { throw 'Could not fetch the pinned engine source.' }
}
$commit = (& git -C $source rev-parse HEAD).Trim()
if ($commit -ne '25a600db24f7680ad9806ce5427bd0ab8afe1114') { throw 'Engine source does not match the reviewed 1.13.14 commit.' }
if ((& git -C $source status --porcelain)) { throw 'Engine checkout contains local modifications; review it before building.' }
$output = Join-Path $repoRoot 'mobile/android/app/libs/libbox.aar'
$goVersion = (& $GoExecutable version).Trim()
if ($goVersion -notmatch '^go version go1\.25\.11 ') { throw 'Use the reviewed Go 1.25.11 toolchain.' }
New-Item -ItemType Directory -Force -Path (Split-Path $output) | Out-Null
Push-Location $source
try {
    & $GoExecutable install github.com/sagernet/gomobile/cmd/gobind@v0.1.12
    if ($LASTEXITCODE -ne 0) { throw 'Could not build the pinned gobind generator.' }
    & $GoExecutable run github.com/sagernet/gomobile/cmd/gomobile@v0.1.12 init
    if ($LASTEXITCODE -ne 0) { throw 'gomobile initialization failed.' }
    & $GoExecutable run github.com/sagernet/gomobile/cmd/gomobile@v0.1.12 bind '-target' $Targets '-androidapi' '29' '-javapkg' 'io.nekohasekai' '-libname' 'box' '-tags' 'with_gvisor,with_utls,with_wireguard,with_quic,with_clash_api,badlinkname,tfogo_checklinkname0' '-ldflags' "-checklinkname=0 -X github.com/sagernet/sing-box/constant.Version=$version" '-o' $output './experimental/libbox'
    if ($LASTEXITCODE -ne 0) { throw 'libbox build failed.' }
} finally { Pop-Location }
$hash = (Get-FileHash -LiteralPath $output -Algorithm SHA256).Hash.ToLowerInvariant()
$provenance = [ordered]@{
    engine = $version; commit = $commit; go = $goVersion; gomobile = 'v0.1.12'
    ndk = '28.0.13004108'; androidApi = 29; targets = $Targets; sha256 = $hash
    tags = 'with_gvisor,with_utls,with_wireguard,with_quic,with_clash_api,badlinkname,tfogo_checklinkname0'
}
[System.IO.File]::WriteAllText("$output.build.json", ($provenance | ConvertTo-Json), [System.Text.UTF8Encoding]::new($false))
Write-Output "libbox SHA256: $hash"
