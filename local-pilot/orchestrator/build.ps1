# Compile the real frontend and orchestrator; stop on a failed test or build.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location (Join-Path $root 'platform\workspace')
try {
    if (Test-Path -LiteralPath 'package-lock.json') {
        cmd.exe /d /c 'npm.cmd ci --ignore-scripts --no-audit --no-fund 2>&1'
    } else {
        cmd.exe /d /c 'npm.cmd install --ignore-scripts --no-audit --no-fund 2>&1'
    }
    if ($LASTEXITCODE -ne 0) { throw 'Workspace dependency installation failed.' }
    cmd.exe /d /c 'npm.cmd test 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Workspace tests failed.' }
    cmd.exe /d /c 'npm.cmd run build 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Workspace build failed.' }
} finally { Pop-Location }
Push-Location $root
try {
    cmd.exe /d /c 'mvn.cmd -f platform/pom.xml -pl orchestrator -am -Pworkspace-ui package 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Orchestrator build or tests failed.' }
} finally { Pop-Location }
Write-Host 'PASS: Workspace tests/build and Maven package completed.'
