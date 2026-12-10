# Prepare and test candidate v2 without replacing any running service.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ($env:SDD_LOCAL_INFRA -cne 'podman') { throw 'Existing local Podman pilot required.' }
    $admin = @{ Authorization = 'Bearer ' + $env:SDD_ORCHESTRATOR_OPERATE_TOKEN }
    $runId = 'a35a57f4-838f-4e94-af07-71795199dc51'
    $me = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/me' -Headers $admin -TimeoutSec 10
    $before = Invoke-RestMethod ("http://127.0.0.1:8086/v1/runs/" + $runId) -Headers $admin -TimeoutSec 10
    $page = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/runs?status=ALL&offset=0' -Headers $admin -TimeoutSec 10
    if ($me.id -cne 'operator' -or $me.scope -cne 'demo' -or $before.status -cne 'BLOCKED' -or
        @($page.rows).Count -ne 1 -or $page.hasNext -or $page.rows[0].id -cne $runId) {
        throw 'Require the original single blocked pilot; do not retry or create new stories.'
    }
    $drive = [IO.Path]::GetPathRoot($root).Substring(0,1)
    if ((Get-PSDrive -Name $drive).Free -lt 2GB) { throw 'Less than 2 GiB free before candidate build.' }
    $dirty = @(git status --porcelain --untracked-files=no -- platform schemas standards local-pilot/sandbox local-pilot/orchestrator)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) { throw 'Modified source; inspect before building.' }
    $policy = (& python.exe .\local-pilot\orchestrator\policy-hash.py).Trim()
    if ($LASTEXITCODE -ne 0 -or $policy -cnotmatch '^[a-f0-9]{64}$') { throw 'Policy hash unavailable.' }
    Write-Host ('Expected candidate policy: ' + $policy)
    Push-Location (Join-Path $root 'platform\workspace')
    try {
        if (-not (Test-Path 'node_modules\.bin\vite.cmd')) { throw 'Existing npm dependencies required.' }
        cmd.exe /d /c 'npm.cmd test 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace tests failed.' }
        cmd.exe /d /c 'npm.cmd run build 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace build failed.' }
    } finally { Pop-Location }
    # Test, not package: existing running Java JARs remain untouched.
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl orchestrator -am -Pworkspace-ui test 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Offline Maven tests failed.' }
    cmd.exe /d /c 'python.exe -B -m unittest discover -s platform/artifact-validation -p test_*.py -v 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Validator unit tests failed.' }
    & .\local-pilot\sandbox\build-validation.ps1 -ReuseBase
    $after = Invoke-RestMethod ("http://127.0.0.1:8086/v1/runs/" + $runId) -Headers $admin -TimeoutSec 10
    if ($after.status -cne 'BLOCKED' -or $after.version -ne $before.version -or
        $after.snapshotSha256 -cne $before.snapshotSha256 -or $after.attempts -ne $before.attempts) {
        throw 'Original run changed during candidate preparation. Inspect before admission.'
    }
    Write-Host 'PASS: v2 candidate build and tests; original run unchanged.'
    Write-Host 'DO NOT restart the current runtime or enable a new run yet.'
    Write-Host 'Report both candidate image ID and actual policy SHA256 from the smoke output.'
} finally { Pop-Location }
