# Windows PowerShell 5.1. Only the dedicated Tool Gateway is replaced.
[CmdletBinding()]
param([switch]$Refresh,[switch]$Offline,[switch]$InitializeEmpty)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$oldInfra=$env:SDD_LOCAL_INFRA
$secretFile=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\session.dpapi'
$names=@('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
$savedEnv=@{}
foreach($name in ($names + @('SDD_CODEX_MODEL'))){$savedEnv[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
try {
    . (Join-Path $PSScriptRoot '..\pilot-helpers.ps1')
    $env:SDD_LOCAL_INFRA='podman'
    $flags=@()
    if($Refresh){$flags+="--refresh"}
    if($Offline){ $flags+='--offline' }
    else {
        Read-Session $names
        foreach($name in $names){Require-Token $name}
        if(!(Test-ExecutionAuth 8093 '/internal/v1/execute' $env:SDD_SANDBOX_TOKEN)){throw 'Sandbox authentication failed.'}
        if((Test-Port 8089) -and (
            !(Test-ExecutionAuth 8089 '/v1/tools/validate' $env:SDD_ARTIFACT_VALIDATE_TOKEN) -or
            !(Test-ExecutionAuth 8089 '/v1/tools/execute' $env:SDD_TOOL_EXEC_TOKEN) -or
            !(Test-ExecutionAuth 8089 '/v1/tools/evidence' $env:SDD_TOOL_EVIDENCE_TOKEN)
        )){throw 'Tool Gateway authentication failed.'}
    }
    if($InitializeEmpty){
        if(!$Offline){throw 'Empty initialization requires -Offline.'}
        $flags+='--initialize-empty'
    }
    & python.exe -B .\local-pilot\execution\upgrade-receipts.py @flags
    if($LASTEXITCODE -ne 0){throw 'Cutover incomplete. Keep clients idle and inspect the last stage. Do not start the old gateway.'}
    if(!$Offline -and !(Test-ExecutionAuth 8089 '/v1/tools/evidence' $env:SDD_TOOL_EVIDENCE_TOKEN)){
        throw 'Evidence endpoint verification failed.'
    }
} finally {
    foreach($name in $savedEnv.Keys){[Environment]::SetEnvironmentVariable($name,$savedEnv[$name],'Process')}
    $env:SDD_LOCAL_INFRA=$oldInfra
    Pop-Location
}
