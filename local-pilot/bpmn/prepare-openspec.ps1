# Explicit local installation/admission; all Node/npm subprocesses use a credential-free environment.
[CmdletBinding()]
param([switch]$VerifyOnly)
$ErrorActionPreference='Stop'
$node=(Get-Command node.exe -ErrorAction Stop).Source
$npm=(Get-Command npm.cmd -ErrorAction Stop).Source
$dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\openspec-cli'
$arguments=@('-B',(Join-Path $PSScriptRoot 'prepare-openspec.py'),'--node',$node,'--npm',$npm,'--directory',$dir)
if($VerifyOnly){$arguments+='--verify-only'}
$raw=& python.exe @arguments
if($LASTEXITCODE -ne 0){throw 'OpenSpec local preparation failed.'}
$admission=($raw -join [Environment]::NewLine)|ConvertFrom-Json
if($admission.version -cne '2.3.0' -or $admission.lockSha256 -cnotmatch '^[a-f0-9]{64}$'){throw 'OpenSpec admission readback mismatch.'}
$env:SDD_OPENSPEC_NODE_EXE=[string]$admission.node
$env:SDD_OPENSPEC_CLI=[string]$admission.cli
$env:SDD_OPENSPEC_LOCK_SHA256=[string]$admission.lockSha256
Write-Host ('PASS: official OpenSpec '+$admission.version+'; dependency lock recorded; CLI smoke '+$admission.smoke)
