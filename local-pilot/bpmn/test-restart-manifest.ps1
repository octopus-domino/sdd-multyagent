# Exercise the real entry point with a stub deployer and isolated LOCALAPPDATA.
$ErrorActionPreference='Stop'
$root=Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
$original=$env:LOCALAPPDATA
try {
    $dir=Join-Path $root 'SDD-LocalPilot'
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
    $env:LOCALAPPDATA=$root
    $restart=Join-Path $root 'restart-bpmn-pilot.ps1'
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'restart-bpmn-pilot.ps1') -Destination $restart
    @'
param([switch]$RefreshStack,[string]$ProductManifest,[switch]$AdmitSyntheticProduct)
if(!$RefreshStack -or !$AdmitSyntheticProduct){throw 'Missing deploy flags'}
if($ProductManifest -cne $expected){throw "Wrong manifest selected: $ProductManifest"}
if($failDeploy){throw 'Test deployment rejected'}
[IO.File]::WriteAllText($marker,$ProductManifest)
'@ | Set-Content -LiteralPath (Join-Path $root 'deploy-bpmn-pilot.ps1') -Encoding UTF8
    $marker=Join-Path $root 'selected.txt'
    $pointer=Join-Path $dir 'last-product-manifest.txt'
    $manifest=Join-Path $dir 'stale.json'
    $current=Join-Path $dir 'validator current.json'
    $other=Join-Path $dir 'explicit.json'
    foreach($file in @($manifest,$current,$other)){[IO.File]::WriteAllText($file,'{}')}
    [IO.File]::WriteAllText($pointer,"$current`r`n")
    $expected=$current
    $failDeploy=$false
    & $restart
    if([IO.File]::ReadAllText($marker) -cne $current){throw 'Stale session won'}
    $expected=$other
    $failDeploy=$true
    try { & $restart -ProductManifest $other; throw 'Failure expected' }
    catch {if($_.Exception.Message -cne 'Test deployment rejected'){throw}}
    if([IO.File]::ReadAllText($pointer) -cne $current){throw 'Failed restart replaced pointer'}
    $failDeploy=$false
    & $restart -ProductManifest $other
    if([IO.File]::ReadAllText($pointer) -cne $other){throw 'Explicit selection not saved'}
    function Read-Host {param($Prompt) return $current}
    Remove-Item -LiteralPath $pointer
    $expected=$current
    & $restart
    if([IO.File]::ReadAllText($pointer) -cne $current){throw 'Missing pointer did not prompt'}
    Write-Host 'PASS: saved path, explicit selection, rollback and interactive selection'
} finally {
    $env:LOCALAPPDATA=$original
    if(Test-Path -LiteralPath $root){Remove-Item -LiteralPath $root -Recurse -Force}
}
