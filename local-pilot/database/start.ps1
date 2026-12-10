# Fresh dedicated local SDD database; never changes Kaneo or CoDoc.
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    if (-not (Test-Path -LiteralPath '.env')) {
        $admin = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
        $app = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
        @("SDD_PILOT_PG_ADMIN_PASSWORD=$admin", "SDD_KNOWLEDGE_DB_PASSWORD=$app") |
            Set-Content -LiteralPath '.env' -Encoding ASCII
    }
    # The same app password is reused after restarts; do not rotate a live database here.
    $values = @{}
    foreach ($line in (Get-Content -LiteralPath '.env')) {
        if ($line -match '^(SDD_PILOT_PG_ADMIN_PASSWORD|SDD_KNOWLEDGE_DB_PASSWORD)=([a-f0-9]{64})$') {
            $values[$Matches[1]] = $Matches[2]
        } else { throw 'Unexpected local .env format. Do not delete the database volume.' }
    }
    if ($values.Count -ne 2) { throw 'Incomplete local .env.' }
    $env:SDD_PILOT_PG_ADMIN_PASSWORD = $values['SDD_PILOT_PG_ADMIN_PASSWORD']
    $env:SDD_KNOWLEDGE_DB_PASSWORD = $values['SDD_KNOWLEDGE_DB_PASSWORD']
    $env:SDD_KNOWLEDGE_DB_USER = 'knowledge_app'
    $env:SDD_KNOWLEDGE_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test'
    try {
        cmd.exe /d /c 'docker compose -p sdd-pilot-db up -d 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Dedicated database startup failed.' }
        cmd.exe /d /c 'docker compose -p sdd-pilot-db ps 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Database status failed.' }
    } finally { Remove-Item Env:SDD_PILOT_PG_ADMIN_PASSWORD -ErrorAction SilentlyContinue }
    Write-Host 'Wait for postgres healthy before starting Knowledge Service. Local app environment set.'
} finally { Pop-Location }
