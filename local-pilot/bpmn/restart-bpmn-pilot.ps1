# Single command for an already provisioned synthetic pilot. Never selects a new project.
[CmdletBinding()]
param([string]$ProductManifest)
$ErrorActionPreference='Stop'
$remembered=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\last-product-manifest.txt'
if(!$ProductManifest){
    $prior=Get-Variable -Name manifest -ValueOnly -ErrorAction SilentlyContinue
    if($prior -is [string] -and $prior){$ProductManifest=$prior}
    elseif(Test-Path -LiteralPath $remembered){$ProductManifest=[IO.File]::ReadAllText($remembered).Trim()}
}
if(!$ProductManifest){
    $ProductManifest=(Read-Host 'Full path to existing synthetic calculator product manifest JSON').Trim().Trim('"')
}
$path=(Resolve-Path -LiteralPath $ProductManifest).ProviderPath
Write-Host "Updating existing synthetic CALC pilot with Codex Adapter. Manifest: $path"
& (Join-Path $PSScriptRoot 'deploy-bpmn-pilot.ps1') -RefreshStack -ProductManifest $path -AdmitSyntheticProduct
[IO.File]::WriteAllText($remembered,$path,[Text.UTF8Encoding]::new($false))
