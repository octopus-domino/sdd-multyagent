# Stop only the verified BPMN sidecar, never the existing Orchestrator.
[CmdletBinding()]
param([switch]$ConfirmStop)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$jar=Join-Path $root 'platform\orchestrator\target-bpmn\orchestrator-0.1.0-SNAPSHOT.jar'
$ports=@(Get-NetTCPConnection -LocalPort 5180,5181 -State Listen -ErrorAction SilentlyContinue)
if($ports.Count -eq 0){Write-Host 'BPMN sidecar is not listening.';return}
$ids=@($ports|Select-Object -ExpandProperty OwningProcess -Unique)
if($ids.Count -ne 1 -or $ids[0] -le 0){throw 'Ambiguous sidecar identity; no process stopped.'}
$pidValue=[int]$ids[0]
$handle=[System.Diagnostics.Process]::GetProcessById($pidValue)
try{
    $null=$handle.Handle
    $row=Get-CimInstance Win32_Process -Filter "ProcessId=$pidValue"
    if($handle.HasExited -or $row.Name -ine 'java.exe' -or
       $row.CommandLine -notmatch [regex]::Escape($jar) -or
       $row.CommandLine -notmatch [regex]::Escape('-Dloader.main=org.sdd.bpmnpilot.BpmnPilotApplication')){
        throw 'Not the expected BPMN sidecar; no process stopped.'
    }
    if(-not $ConfirmStop){Write-Host ("Verified BPMN sidecar PID "+$pidValue+". Use -ConfirmStop only when no operation is active.");return}
    $handle.Kill()
    if(-not $handle.WaitForExit(30000)){throw 'Sidecar exit not confirmed.'}
    Write-Host 'BPMN sidecar stopped. Stored drafts/publications/instances retained; legacy services unchanged.'
}finally{$handle.Dispose()}
