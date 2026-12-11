[CmdletBinding()]
param([ValidateSet('operator','analyst','product','architect','lead','developer','peer','qa','sdet','devops','operations','security')][string]$Role='operator')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'session.ps1')
if($Role -in @('operator','analyst')){$session=Get-BpmnSession;$token=[string]$session.$Role}
else{. (Join-Path $PSScriptRoot 'product-session.ps1');$session=Get-BpmnProductSession;$token=[string]$session[$Role]}
Set-Clipboard -Value $token
Write-Host ('Token copied to clipboard for '+$Role+'. Paste only in local BPMN login. Never send it in chat.')
