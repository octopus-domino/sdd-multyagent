# Single command for an already provisioned synthetic pilot. Never selects a new project.
[CmdletBinding()]
param([string]$ProductManifest,[switch]$VerifyRecovery,[switch]$Keycloak,[switch]$PilotTokens,[switch]$PrepareDependencies,[switch]$KeycloakOnly,[switch]$ResumeDependencies)
$ErrorActionPreference='Stop'
if($KeycloakOnly){
    if($ResumeDependencies -or $PilotTokens -or $PrepareDependencies -or $ProductManifest){throw 'Use -KeycloakOnly by itself.'}
    . (Join-Path $PSScriptRoot 'keycloak-session.ps1')
    Test-LocalRealmInput
    Start-LocalRealm -CheckOnly
    return
}
$remembered=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\last-product-manifest.txt'
# Never inherit a stale $manifest from the caller after a validator upgrade.
if (!$PSBoundParameters.ContainsKey('ProductManifest') -and (Test-Path -LiteralPath $remembered -PathType Leaf)) {
    $ProductManifest=[IO.File]::ReadAllText($remembered).Trim()
}
if ([string]::IsNullOrWhiteSpace($ProductManifest)) {
    $ProductManifest=(Read-Host 'Full path to existing synthetic calculator product manifest JSON').Trim().Trim('"')
}
if ([string]::IsNullOrWhiteSpace($ProductManifest) -or !(Test-Path -LiteralPath $ProductManifest -PathType Leaf)) {
    throw 'Manifest file not found. Specify an existing file with -ProductManifest.'
}
$path=(Resolve-Path -LiteralPath $ProductManifest).ProviderPath
Write-Host "Updating existing synthetic CALC pilot with Codex Adapter. Manifest: $path"
if($ResumeDependencies){
    & (Join-Path $PSScriptRoot 'resume-dependencies.ps1') -ProductManifest $path
}
& (Join-Path $PSScriptRoot 'deploy-bpmn-pilot.ps1') -VerifyRecovery:$VerifyRecovery -Keycloak:$Keycloak -PilotTokens:$PilotTokens -PrepareDependencies:$PrepareDependencies -RefreshStack -ProductManifest $path -AdmitSyntheticProduct
[IO.File]::WriteAllText($remembered,$path,[Text.UTF8Encoding]::new($false))
