# Single entry point: actual Flowable routing + synthetic providers + isolated browser preview.
# This is NOT a deployment of real Kaneo/GitHub/agent integration.
[CmdletBinding()]
param([switch]$InstallDependencies,[switch]$NoPreview)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ((git branch --show-current).Trim() -cnotin @('main','candidate/bpmn-modeler-m1')) { throw 'Use main or the dedicated BPMN candidate branch.' }
    $dirty=@(git status --porcelain --untracked-files=no -- platform architecture/bpmn local-pilot/bpmn)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) { throw 'Tracked candidate source differs.' }
    Get-Command java.exe,mvn.cmd,node.exe,npm.cmd,python.exe -ErrorAction Stop | Out-Null
    if ((Get-PSDrive -Name ([IO.Path]::GetPathRoot($root).Substring(0,1))).Free -lt 1GB) { throw 'Less than 1 GiB free before candidate checks.' }
    if (-not $NoPreview -and (Get-NetTCPConnection -LocalPort 5174 -State Listen -ErrorAction SilentlyContinue)) { throw 'Preview port 5174 already occupied.' }
    $source=(git rev-parse HEAD).Trim()
    Write-Host ('Candidate: '+$source)
    Write-Host '1/3 BPMN editor, template checks and unit tests'
    & .\local-pilot\bpmn\prepare-preview.ps1 -InstallDependencies:$InstallDependencies -BuildOnly
    Write-Host '2/3 Actual Flowable engine and full synthetic routing (H2; no external effects)'
    $started=[DateTime]::UtcNow
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl orchestrator -am test 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Maven tests failed. No deployment or real provider calls.' }
    $report=Join-Path $root 'platform\orchestrator\target\surefire-reports\TEST-org.sdd.orchestrator.BpmnConveyorTest.xml'
    if (-not (Test-Path -LiteralPath $report)) { throw 'Missing conveyor test report.' }
    if ((Get-Item -LiteralPath $report).LastWriteTimeUtc -lt $started.AddSeconds(-2)) { throw 'Stale conveyor test report.' }
    [xml]$result=Get-Content -LiteralPath $report -Raw
    if ([int]$result.testsuite.tests -lt 3 -or [int]$result.testsuite.failures -ne 0 -or [int]$result.testsuite.errors -ne 0 -or [int]$result.testsuite.skipped -ne 0) {
        throw 'Conveyor tests incomplete or failed.'
    }
    $names=@($result.testsuite.testcase | ForEach-Object {$_.name})
    foreach($required in @('completeConveyorWithHumanEditAndRejectedPr','differentBpmnCanReplaceAgentWithHumanWithoutChangingDelegate','maliciousAndUnregisteredOperationsAreRejected')){
        if($required -notin $names){throw "Missing test $required"}
    }
    $sha=(Get-FileHash -LiteralPath $report -Algorithm SHA256).Hash.ToLowerInvariant()
    $output=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\bpmn-evidence'
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    $evidence=Join-Path $output ('conveyor-'+[guid]::NewGuid().ToString('N')+'.json')
    [ordered]@{
        source=$source;mode='SYNTHETIC_PROVIDERS_REAL_FLOWABLE_H2'
        testCount=[int]$result.testsuite.tests;testReportSha256=$sha
        previewBuild='PASS';conveyorRouting='PASS';browserAcceptance='PENDING'
        realKaneoGitHubAgents='NOT_IMPLEMENTED';jenkinsSolar='DEFERRED'
        liveDeployment='NO_GO'
    }|ConvertTo-Json -Depth 4|Set-Content -LiteralPath $evidence -Encoding UTF8
    Write-Host ('Evidence: '+$evidence)
    Write-Host 'PASS: full synthetic conveyor routing; actual Flowable engine; all eight agent roles represented by fixture providers.'
    Write-Host 'NO-GO: live BPMN service, durable operations, real Kaneo/GitHub/agent adapters not implemented.'
    Write-Host '3/3 Browser authoring preview (separate port 5174; no proxy)'
    if (-not $NoPreview) {
        Push-Location (Join-Path $root 'platform\workspace')
        try {
            Write-Host 'Open http://127.0.0.1:5174/bpmn-preview.html'
            & npm.cmd run bpmn:serve
            if ($LASTEXITCODE -ne 0) { throw 'Preview server failed.' }
        }finally{Pop-Location}
    }
}finally{Pop-Location}
