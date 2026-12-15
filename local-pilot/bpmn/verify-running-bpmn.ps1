# Repeat diagnostic acceptance of the running local BPMN sidecar; no start, DB writes or migrations.
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$names=@('SDD_KEYCLOAK_LOCAL','SDD_BPMN_OPERATOR_TOKEN','SDD_BPMN_ANALYST_TOKEN','SPRING_APPLICATION_JSON')
$previous=@{}
foreach($name in $names){$previous[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
Push-Location $root
try {
    . (Join-Path $PSScriptRoot 'session.ps1')
    $session=Get-BpmnSession
    $env:SDD_BPMN_OPERATOR_TOKEN=[string]$session.operator
    $env:SDD_BPMN_ANALYST_TOKEN=[string]$session.analyst
    [Environment]::SetEnvironmentVariable('SPRING_APPLICATION_JSON',$null,'Process')
    $ports=@(Get-NetTCPConnection -LocalPort 5180,5181 -State Listen -ErrorAction SilentlyContinue)
    if(@($ports.LocalPort|Sort-Object -Unique).Count -ne 2 -or @($ports.OwningProcess|Sort-Object -Unique).Count -ne 1){throw 'Expected one existing BPMN sidecar on 5180/5181. No process started.'}
    $process=Get-CimInstance Win32_Process -Filter "ProcessId=$($ports[0].OwningProcess)"
    if(-not $process -or $process.CommandLine -notmatch 'org\.sdd\.bpmnpilot\.BpmnPilotApplication'){throw 'Unexpected listener identity. No credentials sent.'}
    . (Join-Path $PSScriptRoot 'keycloak-session.ps1')
    $auth=Invoke-RestMethod -Uri 'http://127.0.0.1:5180/v1/auth/config' -MaximumRedirection 0 -TimeoutSec 5
    $env:SDD_KEYCLOAK_LOCAL=if($auth.mode -ceq 'keycloak'){'true'}else{'false'}
    Test-LocalRuntime
    if($auth.mode -ceq 'pilot'){
        Set-Clipboard -Value ([string]$session.operator)
        Write-Host 'PASS: diagnostic acceptance. Operator token copied to clipboard.'
    }else{Write-Host 'PASS: Keycloak diagnostic acceptance.'}
}finally{
    foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$previous[$name],'Process')}
    Pop-Location
}
