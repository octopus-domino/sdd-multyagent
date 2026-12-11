# Explicit local installation/admission of the official OpenSpec CLI; no global installation.
[CmdletBinding()]
param([switch]$VerifyOnly)
$ErrorActionPreference='Stop'
$version='2.3.0'
$node=(Get-Command node.exe -ErrorAction Stop).Source
$npm=(Get-Command npm.cmd -ErrorAction Stop).Source
$actual=(& $node --version).Trim().TrimStart('v')
if($LASTEXITCODE -ne 0 -or $actual -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$' -or [version]$actual -lt [version]'22.20.0'){throw 'OpenSpec requires Node.js >= 22.20.0.'}
$dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\openspec-cli'
$cli=Join-Path $dir 'node_modules\@fission-ai\openspec\bin\openspec.js'
$package=Join-Path $dir 'node_modules\@fission-ai\openspec\package.json'
$lock=Join-Path $dir 'package-lock.json'
if(-not $VerifyOnly){
    New-Item -ItemType Directory -Force -Path $dir|Out-Null
    if(-not (Test-Path -LiteralPath $package)){
        & $npm install --prefix $dir --ignore-scripts --no-audit --no-fund --save-exact "@fission-ai/openspec@$version" | Out-Host
        if($LASTEXITCODE -ne 0){throw 'OpenSpec npm installation failed.'}
    }
}
foreach($path in @($cli,$package,$lock)){
    if(-not (Test-Path -LiteralPath $path -PathType Leaf)){throw 'OpenSpec CLI not installed. Run local-pilot/bpmn/prepare-openspec.ps1 explicitly.'}
}
$meta=Get-Content -LiteralPath $package -Raw|ConvertFrom-Json
if($meta.name -cne '@fission-ai/openspec' -or $meta.version -cne $version){throw 'OpenSpec package version mismatch.'}
# Only the version command here. Actual documents are validated in a separate token-free process.
$oldTelemetry=$env:OPENSPEC_TELEMETRY
$oldDnt=$env:DO_NOT_TRACK
try{
    $env:OPENSPEC_TELEMETRY='0';$env:DO_NOT_TRACK='1'
    $reported=(& $node $cli --version | Out-String).Trim()
    if($LASTEXITCODE -ne 0 -or $reported -cne $version){throw 'OpenSpec CLI version readback failed.'}
}finally{$env:OPENSPEC_TELEMETRY=$oldTelemetry;$env:DO_NOT_TRACK=$oldDnt}
$env:SDD_OPENSPEC_NODE_EXE=$node
$env:SDD_OPENSPEC_CLI=$cli
$env:SDD_OPENSPEC_LOCK_SHA256=(Get-FileHash -LiteralPath $lock -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host "PASS: local official OpenSpec $version; dependency lock SHA recorded; telemetry disabled for validation."
