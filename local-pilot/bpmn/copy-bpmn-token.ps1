[CmdletBinding()]
param([ValidateSet('operator','analyst','product','architect','lead','developer','peer','qa','sdet','devops','operations','security')][string]$Role='operator')
$ErrorActionPreference='Stop'
if(Test-Path (Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\keycloak-local.dpapi')){
    $mode=Invoke-RestMethod -Uri 'http://127.0.0.1:5180/v1/auth/config' -TimeoutSec 5 -MaximumRedirection 0
    if($mode.mode -cne 'pilot'){throw 'Keycloak is active. Use copy-keycloak-password.ps1 -Role <role>.'}
}
. (Join-Path $PSScriptRoot 'session.ps1')
if($Role -in @('operator','analyst')){$session=Get-BpmnSession;$token=[string]$session.$Role}
else{. (Join-Path $PSScriptRoot 'product-session.ps1');$session=Get-BpmnProductSession;$token=[string]$session[$Role]}
Set-Clipboard -Value $token
Write-Host ('Token copied to clipboard for '+$Role+'. Paste only in local BPMN login. Never send it in chat.')
