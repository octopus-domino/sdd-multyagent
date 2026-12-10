# Run in the original PowerShell session to preserve the pilot service tokens.
param([switch]$FinalizeKaneo)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ($env:SDD_ORCHESTRATOR_WORKER_ENABLED -ne 'false') {
        throw 'Worker must remain disabled.'
    }
    $option = if ($FinalizeKaneo) { ' --finalize-kaneo' } else { '' }
    cmd.exe /d /c ("python.exe local-pilot/infrastructure/start.py" + $option + " 2>&1")
    if ($LASTEXITCODE -ne 0) { throw 'Infrastructure startup incomplete. Inspect existing objects; do not retry blindly.' }
    $values = @{}
    foreach ($line in (Get-Content -LiteralPath 'local-pilot\database\.env')) {
        if ($line -notmatch '^(SDD_PILOT_PG_ADMIN_PASSWORD|SDD_KNOWLEDGE_DB_PASSWORD)=([a-f0-9]{64})$') {
            throw 'Invalid original database credential file.'
        }
        if ($values.ContainsKey($Matches[1])) { throw 'Duplicate database credential.' }
        $values[$Matches[1]] = $Matches[2]
    }
    if ($values.Count -ne 2) { throw 'Incomplete database credentials.' }
    $env:SDD_LOCAL_INFRA = 'podman'
    $env:SDD_KNOWLEDGE_DB_PASSWORD = $values['SDD_KNOWLEDGE_DB_PASSWORD']
    $env:SDD_KNOWLEDGE_DB_USER = 'knowledge_app'
    $env:SDD_KNOWLEDGE_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test'
    Write-Host 'PASS: existing Knowledge Service environment restored. Worker remains disabled.'
} finally { Pop-Location }
