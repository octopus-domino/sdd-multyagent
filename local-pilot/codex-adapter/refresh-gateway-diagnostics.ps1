# Rebuild only the known local Model Gateway. No Codex adapter/profile change.
[CmdletBinding()]
param([switch]$ConfirmIdle)
$ErrorActionPreference='Stop'
if(-not $ConfirmIdle){throw 'Use -ConfirmIdle only after confirming all model calls have finished and BPMN runtime is stopped.'}
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if(Get-NetTCPConnection -LocalPort 5180,5181 -State Listen -ErrorAction SilentlyContinue){throw 'Stop BPMN runtime first.'}
foreach($name in @('SDD_CODEX_ADAPTER_TOKEN','SDD_GATEWAY_CHAT_TOKEN','SDD_GATEWAY_EMBED_TOKEN')){
    if(-not [Environment]::GetEnvironmentVariable($name,'Process')){throw "Required local credential missing: $name"}
}
$headers=@{Authorization='Bearer '+$env:SDD_GATEWAY_CHAT_TOKEN}
$before=Invoke-RestMethod 'http://127.0.0.1:8088/v1/models' -Headers $headers -TimeoutSec 10
$pin=@($before.data|Where-Object {$_.id -ceq 'reasoning'})
if($pin.Count -ne 1 -or $pin[0].revision -cne 'codex-cli-0.170.0-pilot1' -or $pin[0].sha256 -cnotmatch '^[a-f0-9]{64}$'){
    throw 'Existing admitted reasoning profile could not be verified.'
}
$oldRevision=[string]$pin[0].revision
$oldDigest=[string]$pin[0].sha256
$ports=@(Get-NetTCPConnection -LocalPort 8088,8188 -State Listen -ErrorAction Stop)
$ids=@($ports|Select-Object -ExpandProperty OwningProcess -Unique)
if($ids.Count -ne 1 -or $ids[0] -le 0 -or @($ports.LocalPort|Sort-Object -Unique).Count -ne 2){throw 'Ambiguous Model Gateway listener.'}
$jar=Join-Path $root 'platform\model-gateway\target\model-gateway-0.1.0-SNAPSHOT.jar'
$configUri=([Uri](Join-Path $PSScriptRoot 'gateway.yml')).AbsoluteUri
$procId=[int]$ids[0]
$handle=[System.Diagnostics.Process]::GetProcessById($procId)
try{
    $null=$handle.Handle
    $row=Get-CimInstance Win32_Process -Filter "ProcessId=$procId"
    if($handle.HasExited -or $row.Name -ine 'java.exe' -or $row.CommandLine -notmatch [regex]::Escape($jar) -or
       $row.CommandLine -notmatch [regex]::Escape($configUri)){throw 'Not the expected local Model Gateway; nothing stopped.'}
    $handle.Kill()
    if(-not $handle.WaitForExit(30000)){throw 'Gateway exit unconfirmed.'}
}finally{$handle.Dispose()}
Push-Location $root
try{
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl model-gateway -am package 2>&1'
    if($LASTEXITCODE -ne 0){throw 'Model Gateway build failed.'}
    & (Join-Path $PSScriptRoot 'start-gateway.ps1')
    $deadline=(Get-Date).AddSeconds(90)
    $ready=$false
    do{
        try{
            $health=Invoke-RestMethod 'http://127.0.0.1:8188/actuator/health' -TimeoutSec 3
            if($health.status -ceq 'UP'){$ready=$true;break}
        }catch{}
        Start-Sleep -Seconds 2
    }while((Get-Date) -lt $deadline)
    if(-not $ready){throw 'Gateway readiness not confirmed.'}
    $after=Invoke-RestMethod 'http://127.0.0.1:8088/v1/models' -Headers $headers -TimeoutSec 10
    $actual=@($after.data|Where-Object {$_.id -ceq 'reasoning'})
    if($actual.Count -ne 1 -or $actual[0].revision -cne $oldRevision -or $actual[0].sha256 -cne $oldDigest){
        throw 'Model pin changed. Do not start the existing process.'
    }
    Write-Host 'PASS: rebuilt Model Gateway; reasoning revision and SHA retained; no inference invoked.'
}finally{Pop-Location}
