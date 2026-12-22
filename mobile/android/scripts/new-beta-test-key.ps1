param([string]$JavaHome = $env:JAVA_HOME)
$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$directory = Join-Path $repoRoot '.tools/android/beta-signing'
$config = Join-Path $directory 'signing.json'
if (Test-Path -LiteralPath $config) { throw 'A local beta signer already exists; reuse it rather than silently rotating its identity.' }
New-Item -ItemType Directory -Force -Path $directory | Out-Null
$key = Join-Path $directory 'LOCAL-TEST-ONLY.p12'
if (Test-Path -LiteralPath $key) { throw 'An existing key requires manual review; it will not be overwritten.' }
$passwordBytes = New-Object byte[] 32
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $random.GetBytes($passwordBytes) } finally { $random.Dispose() }
$password = [Convert]::ToBase64String($passwordBytes)
$env:OUTWARD_KEYTOOL_TEST_PASSWORD = $password
try {
    & (Join-Path $JavaHome 'bin/keytool') -genkeypair -keystore $key -storetype PKCS12 -alias outward-local-beta-test -storepass:env OUTWARD_KEYTOOL_TEST_PASSWORD -keypass:env OUTWARD_KEYTOOL_TEST_PASSWORD -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=Outward LOCAL TEST ONLY,O=Outward Development,C=US'
    if ($LASTEXITCODE -ne 0) { throw 'Could not generate local validation key.' }
    @{ storeFile=$key; storePassword=$password; keyAlias='outward-local-beta-test'; keyPassword=$password; purpose='LOCAL_VALIDATION_ONLY_NOT_PUBLIC_RELEASE' } | ConvertTo-Json | Set-Content -LiteralPath $config -Encoding utf8
} finally { Remove-Item Env:OUTWARD_KEYTOOL_TEST_PASSWORD -ErrorAction SilentlyContinue }
Write-Output "Local TEST signer prepared: $config"
