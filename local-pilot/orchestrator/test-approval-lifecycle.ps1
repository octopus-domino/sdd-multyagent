# Tests for graph v3. No image build, service restart, model call, or DB write.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$tmp = Join-Path ([IO.Path]::GetTempPath()) ('sdd-workflow-' + [guid]::NewGuid().ToString('N'))
try {
    Get-Command javac.exe,java.exe,mvn.cmd,npm.cmd -ErrorAction Stop | Out-Null
    New-Item -ItemType Directory -Path $tmp | Out-Null
    & javac.exe --release 21 -encoding UTF-8 -d $tmp platform/orchestrator/src/main/java/org/sdd/orchestrator/Workflow.java platform/scripts/WorkflowChecks.java
    if ($LASTEXITCODE -ne 0) { throw 'Pure Workflow compilation failed.' }
    & java.exe -cp $tmp WorkflowChecks
    if ($LASTEXITCODE -ne 0) { throw 'Pure Workflow assertions failed.' }
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl orchestrator -am -Pworkspace-ui test 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Offline Maven tests failed.' }
    Push-Location (Join-Path $root 'platform\workspace')
    try {
        if (-not (Test-Path 'node_modules\.bin\vite.cmd')) { throw 'Existing npm dependencies required.' }
        cmd.exe /d /c 'npm.cmd test 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace tests failed.' }
        cmd.exe /d /c 'npm.cmd run build 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace build failed.' }
    } finally { Pop-Location }
    Write-Host 'PASS: v3 approval lifecycle and requirements editing candidate tests.'
    Write-Host 'Running services and existing run unchanged. No model invocation.'
    Write-Host 'Do not activate v3 until the candidate validation image/policy and controlled cutover are accepted.'
} finally {
    if (Test-Path -LiteralPath $tmp) { Remove-Item -LiteralPath $tmp -Recurse -Force }
    Pop-Location
}
