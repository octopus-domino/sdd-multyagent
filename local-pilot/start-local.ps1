# Windows PowerShell 5.1; previously prepared LOCAL-PILOT only.
# No builds, pulls, restore, reset, real inference, or worker activation.
[CmdletBinding()]
param(
    [switch]$Status,
    [switch]$SaveSession,
    [switch]$AllowCloudPilot
)
$ErrorActionPreference = 'Stop'
if ($Status -and ($SaveSession -or $AllowCloudPilot)) { throw '-Status cannot be combined with startup options.' }
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$secretDir = Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
$secretFile = Join-Path $secretDir 'session.dpapi'
$ports = [ordered]@{
    'Orchestrator / Workspace' = 8086
    'Knowledge Service' = 8087
    'Model Gateway' = 8088
    'Tool Gateway' = 8089
    'Codex Adapter' = 8090
    'Sandbox' = 8093
    'Kaneo' = 8095
    'SDD PostgreSQL' = 55432
}

. (Join-Path $PSScriptRoot 'pilot-helpers.ps1')

function Show-Status {
    foreach ($entry in $ports.GetEnumerator()) {
        $open = Test-Port $entry.Value
        $detail = if ($open) { 'TCP only' } else { 'unavailable' }
        if ($open) {
            switch ($entry.Value) {
                8086 { if (Test-Health 8186 '/actuator/health' 'UP') { $detail = 'health UP' } }
                8087 { if (Test-Health 8187 '/actuator/health' 'UP') { $detail = 'health UP' } }
                8088 { if (Test-Health 8188 '/actuator/health' 'UP') { $detail = 'health UP' } }
                8089 { if (Test-Unauth 8089 '/v1/tools/execute') { $detail = 'HTTP 401' } }
                8090 { if (Test-Unauth 8090 '/v1/chat/completions') { $detail = 'HTTP 401' } }
                8093 { if (Test-Unauth 8093 '/internal/v1/execute') { $detail = 'HTTP 401' } }
                8095 { if (Test-Health 8095 '/api/health' 'ok') { $detail = 'health ok' } }
            }
        }
        [pscustomobject]@{ Service=$entry.Key; Port=$entry.Value; TCP=$open; Probe=$detail }
    }
}

function Save-Session([string[]]$Names) {
    if (Test-Path -LiteralPath $secretFile) {
        Write-Host 'REUSE: existing DPAPI session file (not overwritten).'
        return
    }
    $values = @{}
    foreach ($name in $Names) { $values[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
    $values['SDD_CODEX_MODEL'] = [string]$env:SDD_CODEX_MODEL
    New-Item -ItemType Directory -Force -Path $secretDir | Out-Null
    $secure = ConvertTo-SecureString ($values | ConvertTo-Json -Compress) -AsPlainText -Force
    $encrypted = ConvertFrom-SecureString $secure
    # Exclusive creation; no plaintext file and no Git repository path.
    $file = [IO.File]::Open($secretFile, [IO.FileMode]::CreateNew)
    try {
        $bytes = [Text.Encoding]::ASCII.GetBytes($encrypted)
        $file.Write($bytes, 0, $bytes.Length)
    } finally { $file.Dispose(); $values = $null; $secure = $null; $encrypted = $null }
    Write-Host 'PASS: session saved encrypted with Windows user DPAPI.'
}

function Ensure-Java([string]$Name, [int]$Port, [int]$HealthPort, [string]$Script) {
    if (Test-Port $Port) {
        if (-not (Test-Health $HealthPort '/actuator/health' 'UP')) {
            throw "$Name listener exists but health is not UP. Do not replace it."
        }
        Write-Host "REUSE: $Name"
    } else {
        if (Test-Port $HealthPort) { throw "$Name management port already occupied." }
        & $Script
        Wait-Until $Name { (Test-Port $Port) -and (Test-Health $HealthPort '/actuator/health' 'UP') }
    }
}

function Assert-WorkerDisabled {
    $me = Request-Local 'http://127.0.0.1:8086/v1/workspace/me' 'GET' $env:SDD_ORCHESTRATOR_OPERATE_TOKEN
    if ($me.Code -ne 200 -or $me.Json.id -cne 'operator' -or $me.Json.workerEnabled -isnot [bool] -or $me.Json.workerEnabled) {
        throw 'Existing Orchestrator identity or disabled worker cannot be verified.'
    }
}

if ($Status) {
    Show-Status | Format-Table -AutoSize
    if ($env:SDD_ORCHESTRATOR_OPERATE_TOKEN -and (Test-Port 8086)) {
        Assert-WorkerDisabled
        Write-Host 'PASS: operator identity and server worker disabled'
    }
    Write-Host 'Status only: no processes started; no model requests.'
    return
}

Push-Location $root
try {
    if ($env:SDD_ORCHESTRATOR_WORKER_ENABLED -and $env:SDD_ORCHESTRATOR_WORKER_ENABLED -cne 'false') {
        throw 'Worker-enabled environment is not admitted for this startup.'
    }
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED = 'false'
    $env:SDD_LOCAL_INFRA = 'podman'

    $identityFile = Join-Path $root 'infrastructure\workspace\identities.example.yml'
    $identityNames = [regex]::Matches([IO.File]::ReadAllText($identityFile), '\$\{(SDD_[A-Z0-9_]+)\}') |
        ForEach-Object { $_.Groups[1].Value }
    $names = @($identityNames) + @(
        'SDD_CODEX_ADAPTER_TOKEN','SDD_GATEWAY_CHAT_TOKEN','SDD_GATEWAY_EMBED_TOKEN',
        'SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN','SDD_KNOWLEDGE_OTHER_TOKEN',
        'SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN'
    )
    $names = @($names | Sort-Object -Unique)
    Read-Session $names
    foreach ($name in $names) { Require-Token $name }
    $distinct = @($names | ForEach-Object { [Environment]::GetEnvironmentVariable($_,'Process') } | Sort-Object -CaseSensitive -Unique)
    if ($distinct.Count -ne $names.Count) { throw 'Service and personal credentials must be distinct.' }
    $distinct = $null

    foreach ($tool in @('python.exe','java.exe','git.exe','wsl.exe')) { Get-Command $tool -ErrorAction Stop | Out-Null }
    foreach ($module in @('model-gateway','knowledge-service','orchestrator')) {
        $jar = Join-Path $root "platform\$module\target\$module-0.1.0-SNAPSHOT.jar"
        if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Missing built JAR: $module. No automatic build." }
    }
    foreach ($file in @('local-pilot\database\.env','local-pilot\database\.env.orchestrator','local-pilot\kaneo\.env')) {
        if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing original credential file: $file" }
    }
    if ((Get-PSDrive -Name ([IO.Path]::GetPathRoot($root).Substring(0,1))).Free -lt 2GB) {
        throw 'Less than 2 GiB free on the local repository drive.'
    }
    if (Test-Port 8086) { Assert-WorkerDisabled }
    $policy = (& python.exe .\local-pilot\orchestrator\policy-hash.py).Trim()
    if ($LASTEXITCODE -ne 0 -or $policy -cne '650aff32a017da8ef12c38614799bf4e9a97ebe8e2d688c2c9a0bb67966563bd') {
        throw 'Validation policy differs from accepted image.'
    }
    $env:SDD_VALIDATION_POLICY_SHA256 = $policy

    # Preserve the original DB credential file; no Compose or initialization.
    $db = @{}
    foreach ($line in (Get-Content -LiteralPath 'local-pilot\database\.env')) {
        if ($line -cnotmatch '^(SDD_PILOT_PG_ADMIN_PASSWORD|SDD_KNOWLEDGE_DB_PASSWORD)=([a-f0-9]{64})$') { throw 'Invalid original database credential file.' }
        if ($db.ContainsKey($Matches[1])) { throw 'Duplicate database credential.' }
        $db[$Matches[1]] = $Matches[2]
    }
    if ($db.Count -ne 2) { throw 'Incomplete original database credentials.' }
    $env:SDD_KNOWLEDGE_DB_PASSWORD = $db['SDD_KNOWLEDGE_DB_PASSWORD']
    $env:SDD_KNOWLEDGE_DB_USER = 'knowledge_app'
    $env:SDD_KNOWLEDGE_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test'
    $db = $null

    cmd.exe /d /c 'python.exe local-pilot/infrastructure/resume.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Existing Podman infrastructure could not be verified/resumed.' }
    Wait-Until 'PostgreSQL Windows port' { Test-Port 55432 }
    Wait-Until 'Kaneo' { Test-Health 8095 '/api/health' 'ok' }

    Ensure-Java 'Knowledge Service' 8087 8187 '.\local-pilot\knowledge\start.ps1'

    $sandboxUp = Test-Port 8093
    $gatewayUp = Test-Port 8089
    if ($sandboxUp -ne $gatewayUp) { throw 'Partial execution contour: inspect both services before recovery. No blind replacement.' }
    if (-not $sandboxUp) { & .\local-pilot\execution\start.ps1 }
    Wait-Until 'Sandbox HTTP' { Test-Unauth 8093 '/internal/v1/execute' }
    Wait-Until 'Tool Gateway HTTP' { Test-Unauth 8089 '/v1/tools/execute' }
    if (-not (Test-ExecutionAuth 8093 '/internal/v1/execute' $env:SDD_SANDBOX_TOKEN) -or
        -not (Test-ExecutionAuth 8089 '/v1/tools/execute' $env:SDD_TOOL_EXEC_TOKEN) -or
        -not (Test-ExecutionAuth 8089 '/v1/tools/validate' $env:SDD_ARTIFACT_VALIDATE_TOKEN)) {
        throw 'Execution service session credentials or protocol mismatch.'
    }

    if (-not (Test-Port 8090)) {
        if (-not $AllowCloudPilot) { throw 'Codex Adapter is stopped. Start it in the admitted isolated Windows account or explicitly use -AllowCloudPilot there (synthetic data only).' }
        Start-PilotAdapter $root
    }
    Wait-Until 'Codex Adapter HTTP' { Test-Unauth 8090 '/v1/chat/completions' }
    # The adapter's prompt validator rejects a missing model before CLI launch;
    # the quarantine check also runs before prompt validation.
    $adapterProbe = Request-Local 'http://127.0.0.1:8090/v1/chat/completions' 'POST' $env:SDD_CODEX_ADAPTER_TOKEN '{}'
    if ($adapterProbe.Code -ne 400 -or $adapterProbe.Json.code -cne 'unsupported-profile') {
        throw 'Codex Adapter token, quarantine state or protocol mismatch.'
    }
    Ensure-Java 'Model Gateway' 8088 8188 '.\local-pilot\codex-adapter\start-gateway.ps1'
    $models = Request-Local 'http://127.0.0.1:8088/v1/models' 'GET' $env:SDD_GATEWAY_CHAT_TOKEN
    if ($models.Code -ne 200 -or 'reasoning' -notin @($models.Json.data | ForEach-Object { $_.id })) {
        throw 'Expected reasoning model profile is unavailable.'
    }

    Ensure-Java 'Orchestrator' 8086 8186 '.\local-pilot\orchestrator\start.ps1'
    Assert-WorkerDisabled
    $me = Request-Local 'http://127.0.0.1:8086/v1/workspace/me' 'GET' $env:SDD_ORCHESTRATOR_OPERATE_TOKEN
    if (@($me.Json.steps).Count -ne 16 -or $me.Json.steps[2].id -cne 'architecture-model' -or
        $me.Json.steps[3].id -cne 'api') { throw 'Expected accepted split artifact graph; do not enable worker.' }
    $result = @(Show-Status)
    $result | Format-Table -AutoSize
    if (@($result | Where-Object { -not $_.TCP }).Count) { throw 'One or more local listeners are unavailable.' }
    if ($SaveSession) { Save-Session $names }
    Write-Host 'PASS: local startup/readiness checks; worker disabled; no inference requested.'
    Write-Host 'Workspace: http://127.0.0.1:8086/'
    Write-Host 'Kaneo: http://127.0.0.1:8095/'
    Write-Host 'This is not end-to-end SDD acceptance.'
} finally { Pop-Location }
