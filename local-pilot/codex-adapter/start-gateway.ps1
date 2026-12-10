# Start only the real Java gateway. Requires the adapter to be running with the same token.
$ErrorActionPreference = 'Stop'
if (-not $env:SDD_CODEX_ADAPTER_TOKEN) { throw 'Use the PowerShell session that started Codex Adapter.' }
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$jar = Join-Path $root 'platform\model-gateway\target\model-gateway-0.1.0-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build common and model-gateway with Maven first.' }
if (Get-NetTCPConnection -LocalPort 8088 -State Listen -ErrorAction SilentlyContinue) { throw 'Port 8088 is already occupied. Do not stop unknown processes.' }
if (-not (Test-NetConnection 127.0.0.1 -Port 8090 -InformationLevel Quiet -WarningAction SilentlyContinue)) { throw 'Codex Adapter is not listening on 8090.' }
foreach ($name in @('SDD_GATEWAY_CHAT_TOKEN','SDD_GATEWAY_EMBED_TOKEN')) {
    if (-not [Environment]::GetEnvironmentVariable($name,'Process')) {
        [Environment]::SetEnvironmentVariable($name,([guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')),'Process')
    }
}
$env:SDD_CODEX_PROFILE_REVISION = 'codex-cli-0.170.0-pilot1'
# Configuration fingerprint, not model weights or provider attestation.
$parts = @(
    (Get-FileHash (Join-Path $PSScriptRoot 'adapter.py') -Algorithm SHA256).Hash
    (Get-FileHash (Join-Path $PSScriptRoot 'gateway.yml') -Algorithm SHA256).Hash
    (Get-FileHash (Join-Path $root 'platform\execution\protocol.py') -Algorithm SHA256).Hash
    $env:SDD_CODEX_PROFILE_REVISION
    $env:SDD_CODEX_MODEL
) -join '|'
$sha = [System.Security.Cryptography.SHA256]::Create()
try { $env:SDD_CODEX_PROFILE_SHA256 = ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($parts)))).Replace('-','').ToLowerInvariant() }
finally { $sha.Dispose() }
$config = Join-Path $PSScriptRoot 'gateway.yml'
$configUri = ([Uri]$config).AbsoluteUri
$args = @('-Xms64m','-Xmx384m','-jar',('"' + $jar + '"'),('--spring.config.additional-location=' + $configUri))
$process = Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $args -WorkingDirectory $root -PassThru
Write-Host ('Model Gateway PID: ' + $process.Id)
Write-Host 'Check http://127.0.0.1:8188/actuator/health before calling the gateway.'
