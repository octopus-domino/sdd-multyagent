
# Only a new dedicated local Kaneo stack; no deletion or rotation of existing data.
$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    if (-not (Test-Path '.env')) {
        $password = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
        $auth = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
        @('KANEO_IMAGE_TAG=2.50.0', "POSTGRES_PASSWORD=$password", "AUTH_SECRET=$auth") |
            Set-Content -LiteralPath '.env' -Encoding ASCII
    }
    # Native stderr contains pull progress; cmd merges it before PowerShell sees it.
    cmd.exe /d /c 'docker compose -p sdd-kaneo up -d 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Kaneo compose startup failed.' }
    cmd.exe /d /c 'docker compose -p sdd-kaneo ps 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Kaneo status failed.' }
    Write-Host 'Open http://127.0.0.1:8095 after services become healthy.'
} finally { Pop-Location }
