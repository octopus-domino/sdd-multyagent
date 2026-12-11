[CmdletBinding()]
param([ValidateSet('operator','analyst')][string]$Role='operator')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'session.ps1')
$session=Get-BpmnSession
Set-Clipboard -Value ([string]$session.$Role)
Write-Host ('Token copied to clipboard for '+$Role+'. Paste only in local BPMN login. Never send it in chat.')
