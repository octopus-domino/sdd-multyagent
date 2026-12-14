# UI/Flowable preparation only. Agent worker remains disabled until Sandbox is admitted.
param([switch]$FreshBootstrapOnly)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$jar = Join-Path $root 'platform\orchestrator\target\orchestrator-0.1.0-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Run orchestrator\build.ps1 first.' }
if (Get-NetTCPConnection -LocalPort 8086 -State Listen -ErrorAction SilentlyContinue) { throw 'Port 8086 already occupied.' }
foreach ($name in @('SDD_KNOWLEDGE_READ_TOKEN','SDD_GATEWAY_CHAT_TOKEN')) {
    if (!$FreshBootstrapOnly -and ![Environment]::GetEnvironmentVariable($name,'Process')) { throw ('Use the existing session; missing ' + $name) }
}
$file = Join-Path $root 'local-pilot\database\.env.orchestrator'
$flags=@()
if(Test-Path (Join-Path $root 'local-pilot\database\.env.fresh')){
    $file=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\install\orchestrator.env'
}
if($FreshBootstrapOnly){$flags+='--fresh'}
$state = & python.exe -B (Join-Path $PSScriptRoot 'prepare-db.py') @flags
if ($LASTEXITCODE -ne 0) { throw 'Database preparation failed.' }
$state | Write-Host
$values = @{}
foreach ($line in (Get-Content -LiteralPath $file)) {
    if ($line -notmatch '^(SDD_ORCHESTRATOR_DB_PASSWORD|SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD)=([a-f0-9]{64})$') { throw 'Invalid local DB credential file.' }
    $values[$Matches[1]] = $Matches[2]
}
$env:SDD_ORCHESTRATOR_DB_PASSWORD = $values['SDD_ORCHESTRATOR_DB_PASSWORD']
$env:SDD_ORCHESTRATOR_DB_USER = 'orchestration_app'
$env:SDD_ORCHESTRATOR_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55432/sdd_orchestrator_test?currentSchema=flowable'
if ($state -contains 'FLOWABLE_EMPTY') {
    $env:SDD_FLOWABLE_BOOTSTRAP_CONFIRM = 'EMPTY_TEST_SCHEMA'
    $env:SDD_FLOWABLE_BOOTSTRAP_JDBC_URL = $env:SDD_ORCHESTRATOR_JDBC_URL
    $env:SDD_FLOWABLE_BOOTSTRAP_DB_USER = 'flowable_owner'
    $env:SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD = $values['SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD']
    try {
        $command = 'java.exe -Dloader.main=org.sdd.approvalbootstrap.FlowableSchemaBootstrap -cp "' + $jar + '" org.springframework.boot.loader.launch.PropertiesLauncher 2>&1'
        cmd.exe /d /c $command
        if ($LASTEXITCODE -ne 0) { throw 'Flowable bootstrap failed; do not reset existing tables.' }
    } finally {
        foreach ($name in @('SDD_FLOWABLE_BOOTSTRAP_CONFIRM','SDD_FLOWABLE_BOOTSTRAP_JDBC_URL','SDD_FLOWABLE_BOOTSTRAP_DB_USER','SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD')) {
            Remove-Item "Env:$name" -ErrorAction SilentlyContinue
        }
    }
}
& python.exe (Join-Path $PSScriptRoot 'prepare-db.py') --grant-flowable
if ($LASTEXITCODE -ne 0) { throw 'Flowable grants failed.' }
if($FreshBootstrapOnly){return}
$identityFile = Join-Path $root 'infrastructure\workspace\identities.example.yml'
$names = [regex]::Matches([IO.File]::ReadAllText($identityFile), '\$\{(SDD_[A-Z0-9_]+)\}') | ForEach-Object { $_.Groups[1].Value }
foreach ($name in (@($names) + @('SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_SANDBOX_TOKEN'))) {
    if (-not [Environment]::GetEnvironmentVariable($name,'Process')) {
        [Environment]::SetEnvironmentVariable($name,([guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')),'Process')
    }
}
$env:SDD_VALIDATION_POLICY_SHA256 = (& python.exe (Join-Path $PSScriptRoot 'policy-hash.py')).Trim()
if ($LASTEXITCODE -ne 0 -or $env:SDD_VALIDATION_POLICY_SHA256 -notmatch '^[a-f0-9]{64}$') { throw 'Cannot fingerprint validation sources.' }
$env:SDD_ORCHESTRATOR_WORKER_ENABLED = 'false'
$uri = ([Uri]$identityFile).AbsoluteUri
$args = @('-Xms128m','-Xmx768m','-jar',('"' + $jar + '"'),('--spring.config.additional-location=' + $uri))
$process = Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $args -WorkingDirectory $root -PassThru
Write-Host ('Orchestrator PID: ' + $process.Id)
Write-Host 'UI-only: worker disabled. No validation runtime has been admitted.'
Write-Host 'Check http://127.0.0.1:8186/actuator/health'
Write-Host 'Open http://127.0.0.1:8086/ and use the operator token from this session.'
