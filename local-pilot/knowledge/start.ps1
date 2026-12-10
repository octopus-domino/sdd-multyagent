# Launch actual Java service with the restricted database login and local tokens.
$ErrorActionPreference = 'Stop'
foreach ($name in @('SDD_KNOWLEDGE_JDBC_URL','SDD_KNOWLEDGE_DB_USER','SDD_KNOWLEDGE_DB_PASSWORD')) {
    if (-not [Environment]::GetEnvironmentVariable($name,'Process')) { throw ('Run local-pilot\database\start.ps1 first: ' + $name) }
}
if ($env:SDD_KNOWLEDGE_JDBC_URL -ne 'jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test' -or
    $env:SDD_KNOWLEDGE_DB_USER -ne 'knowledge_app') { throw 'Unexpected database configuration.' }
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$jar = Join-Path $root 'platform\knowledge-service\target\knowledge-service-0.1.0-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build common and knowledge-service with Maven first.' }
if (Get-NetTCPConnection -LocalPort 8087 -State Listen -ErrorAction SilentlyContinue) { throw 'Port 8087 is already occupied. Do not stop unknown processes.' }
foreach ($name in @('SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN','SDD_KNOWLEDGE_OTHER_TOKEN')) {
    if (-not [Environment]::GetEnvironmentVariable($name,'Process')) {
        [Environment]::SetEnvironmentVariable($name,([guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')),'Process')
    }
}
$env:SDD_SEMANTIC_ENABLED = 'false'
$env:SDD_EMBED_DIMENSIONS = '0'
$env:SDD_EMBED_SHA256 = ''
$args = @('-Xms64m','-Xmx512m','-jar',('"' + $jar + '"'))
$process = Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $args -WorkingDirectory $root -PassThru
Write-Host ('Knowledge Service PID: ' + $process.Id)
Write-Host 'Check http://127.0.0.1:8187/actuator/health'
