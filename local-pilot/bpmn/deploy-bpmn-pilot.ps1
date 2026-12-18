# Integrated BPMN sidecar. Only explicit synthetic refresh replaces the adapter, gateway and BPMN runtime.
[CmdletBinding()]
param([switch]$VerifyRecovery,[switch]$Keycloak,[switch]$PilotTokens,[switch]$PrepareDependencies,[switch]$RefreshStack,[switch]$ApplySchema,[string]$TeamId='',[switch]$BuildOnly,[string]$ProductManifest='',[switch]$AdmitSyntheticProduct,[switch]$AdmitDiagnosticCandidate)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$secretNames=@('SDD_BPMN_DB_PASSWORD','SDD_BPMN_KANEO_TOKEN','SDD_BPMN_TEAM_GRANTS','SDD_BPMN_OPERATOR_TOKEN','SDD_BPMN_ANALYST_TOKEN','SPRING_APPLICATION_JSON','SDD_OPENSPEC_NODE_EXE','SDD_OPENSPEC_CLI','SDD_OPENSPEC_LOCK_SHA256')
$secretNames+=@('SDD_KEYCLOAK_ISSUER','SDD_KEYCLOAK_BINDINGS','SDD_KEYCLOAK_LOCAL','SDD_KEYCLOAK_LOCAL_KEY')
$secretNames+=@('SDD_HANDOFF_PUBLIC_KEY','SDD_HANDOFF_EXTERNAL_KEY')
function Get-PilotProgressDigest {
    $out=@(cmd.exe /d /c 'python.exe -B local-pilot\bpmn\check-idle.py --progress 2>&1')
    if($LASTEXITCODE -ne 0 -or $out.Count -ne 1 -or $out[0] -cnotmatch '^runs=\d+ tasks=\d+ revisions=\d+ events=\d+ filled=\d+ sha256=[0-9a-f]{64}$'){
        throw 'Cannot verify BPMN progress. Do not reset the pilot.'
    }
    return [string]$out[0]
}
$refreshLock=$null
$pendingManifest=$null
$buildOutput='target-bpmn'
if($RefreshStack){
    $secretNames+=@('SDD_CODEX_PILOT_CONFIRM','SDD_BPMN_KANEO_WRITE_TOKEN','SDD_BPMN_GITHUB_TOKEN')
}
$previous=@{}
foreach($name in $secretNames){$previous[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
$oldInfra=$env:SDD_LOCAL_INFRA
$oldKaneo=$env:KANEO_API_KEY
try {
    . (Join-Path $PSScriptRoot 'keycloak-session.ps1')
    . (Join-Path $PSScriptRoot 'handoff-policy.ps1')
    Initialize-HandoffPolicy
    if($Keycloak -and $PilotTokens){throw 'Choose only one authentication mode.'}
    if(!$BuildOnly -and @(Get-ChildItem Env: | Where-Object {$_.Name -like 'SDD_KEYCLOAK_*'}).Count){
        throw 'This local launcher manages SSO settings itself. Use a clean PowerShell session.'
    }
    if(!$PilotTokens -and (Test-Path (Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\keycloak-local.dpapi'))){$Keycloak=$true}
    if($BuildOnly){$buildOutput='target/refresh-'+[guid]::NewGuid().ToString('N')}
    if($RefreshStack){
        if(!$AdmitSyntheticProduct -or !$ProductManifest -or $ApplySchema -or $BuildOnly -or $AdmitDiagnosticCandidate){
            throw 'RefreshStack requires -AdmitSyntheticProduct -ProductManifest <existing path>, without legacy schema changes.'
        }
        . (Join-Path $PSScriptRoot 'refresh-stack.ps1')
        . (Join-Path $PSScriptRoot 'product-config.ps1')
        New-Item -ItemType Directory -Force -Path (Join-Path $env:LOCALAPPDATA "SDD-LocalPilot") | Out-Null
        $refreshLock=[IO.File]::Open((Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\refresh.lock'),'OpenOrCreate','ReadWrite','None')
        $commit=(git rev-parse HEAD).Trim()
        $buildOutput='target/refresh-'+[guid]::NewGuid().ToString('N')
    }
    $branch=(git branch --show-current).Trim()
    if($AdmitDiagnosticCandidate -and ($AdmitSyntheticProduct -or $ProductManifest -or $BuildOnly)){throw 'Diagnostic admission must be separate from product admission and BuildOnly.'}
    if($AdmitSyntheticProduct -and ($BuildOnly -or -not $ProductManifest)){throw 'Product admission requires the explicit external manifest and a live launch.'}
    if($ProductManifest -and -not $AdmitSyntheticProduct){throw 'A product manifest alone is not consent to start product execution.'}
    if($branch -cne 'main' -and ($branch -cnotin @('candidate/bpmn-product-runtime-p0','feature/independent-sdlc-controls') -or (-not $BuildOnly -and -not $AdmitSyntheticProduct -and -not $AdmitDiagnosticCandidate))){throw 'Candidate allows BuildOnly, explicit diagnostic admission or explicitly admitted synthetic product deployment.'}
    if($AdmitSyntheticProduct){
        $ProductManifest=(Resolve-Path -LiteralPath $ProductManifest).Path
        $manifestTeam=([IO.File]::ReadAllText($ProductManifest,[Text.Encoding]::UTF8)|ConvertFrom-Json).teamId
        if($TeamId -and $TeamId -cne $manifestTeam){throw 'TeamId differs from product manifest.'}
        $TeamId=[string]$manifestTeam
        if(-not $TeamId){throw 'Product team must be explicit.'}
    }
    $dirty=@(git status --porcelain --untracked-files=no -- platform architecture/bpmn local-pilot database/orchestrator)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) {throw 'Tracked sources differ. Inspect changes before deployment.'}
    Get-Command java.exe,mvn.cmd,node.exe,npm.cmd,python.exe -ErrorAction Stop|Out-Null
    if($Keycloak){Test-LocalRealmInput}
    if($RefreshStack){
        $originalHash=(Get-FileHash -LiteralPath $ProductManifest).Hash
        Initialize-PilotRefresh $root $ProductManifest
    }
    if($AdmitSyntheticProduct){& (Join-Path $PSScriptRoot 'prepare-openspec.ps1') -VerifyOnly}
    if ((Get-PSDrive -Name ([IO.Path]::GetPathRoot($root).Substring(0,1))).Free -lt 2GB){throw 'Need at least 2 GiB free for isolated candidate build.'}
    if (@(Get-ChildItem Env: | Where-Object {$_.Name -match '^(SPRING_|FLOWABLE_|SERVER_|MANAGEMENT_|PILOT_|ORCHESTRATOR_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)'}).Count){throw 'Unexpected application configuration overrides.'}
    if (-not $BuildOnly -and -not $RefreshStack -and (Get-NetTCPConnection -LocalPort 5180,5181 -State Listen -ErrorAction SilentlyContinue)){throw 'BPMN runtime port already occupied. Do not stop unknown processes.'}
    Write-Host ('Candidate: '+(git rev-parse HEAD).Trim())
    # Build tools and package scripts do not need credentials for the live pilot.
    $buildSecrets=@{}
    foreach($item in Get-ChildItem Env:){
        if($item.Name -match '^(KANEO_API_KEY|SDD_.*_(TOKEN|PASSWORD))$'){
            $buildSecrets[$item.Name]=$item.Value
            [Environment]::SetEnvironmentVariable($item.Name,$null,'Process')
        }
    }
    try {
    cmd.exe /d /c 'python.exe -B local-pilot/bpmn/test_local_keycloak.py -q 2>&1'
    if($LASTEXITCODE -ne 0){throw 'Local Keycloak fixture checks failed.'}
    cmd.exe /d /c 'python.exe -B local-pilot/bpmn/check-templates.py 2>&1'
    if($LASTEXITCODE -ne 0){throw 'Template checks failed.'}
    $drawioPath=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\drawio-32.8.8.war'
    & python.exe -B (Join-Path $PSScriptRoot 'prepare-drawio.py') $drawioPath
    $drawioReady=($LASTEXITCODE -eq 0)
    if(!$drawioReady){Write-Warning 'Local draw.io is unavailable. BPMN remains available. See DIAGRAMS.md.'}
    Push-Location (Join-Path $root 'platform\workspace')
    try{
        if($PrepareDependencies -or (($RefreshStack -or $Keycloak) -and (!(Test-Path 'node_modules\keycloak-js\package.json') -or !(Test-Path 'node_modules\@codemirror\lang-json\package.json') -or !(Test-Path 'node_modules\bpmn-js\package.json') -or !(Test-Path 'node_modules\.bin\vite.cmd') -or !(Test-Path 'node_modules\.bin\tsc.cmd')))){
            cmd.exe /d /c 'npm.cmd install --ignore-scripts --package-lock=false --no-audit --no-fund --prefer-offline 2>&1'
            if($LASTEXITCODE -ne 0){throw 'Workspace dependency preparation failed.'}
        }
        if(!(Test-Path 'node_modules\bpmn-js\package.json') -or !(Test-Path 'node_modules\keycloak-js\package.json')){throw 'Run with -PrepareDependencies to install Workspace and Maven dependencies.'}
        cmd.exe /d /c 'npm.cmd test 2>&1'
        if($LASTEXITCODE -ne 0){throw 'Workspace unit tests failed.'}
        cmd.exe /d /c 'npm.cmd run bpmn:pilot 2>&1'
        if($LASTEXITCODE -ne 0){throw 'BPMN integrated UI build failed.'}
    }finally{Pop-Location}
    $started=[DateTime]::UtcNow
    $offline=if($PrepareDependencies){''}else{'-o'}
    if($RefreshStack){
        cmd.exe /d /c "mvn.cmd $offline -f platform/pom.xml -pl orchestrator,model-gateway -am -P bpmn-pilot -Dpilot.output=$buildOutput package 2>&1"
    }else{
        cmd.exe /d /c "mvn.cmd $offline -f platform/pom.xml -pl orchestrator -am -P bpmn-pilot -Dpilot.output=$buildOutput package 2>&1"
    }
    if($LASTEXITCODE -ne 0){
        # The isolated build tree is removed in finally. Keep only failure details, never JVM properties.
        try {
            $failures=@()
            foreach($module in @('orchestrator','model-gateway')){
                if($module -eq 'model-gateway' -and !$RefreshStack){continue}
                $reports=Join-Path $root "platform\$module\$buildOutput\surefire-reports"
                if(!(Test-Path -LiteralPath $reports -PathType Container)){continue}
                foreach($file in Get-ChildItem -LiteralPath $reports -Filter 'TEST-*.xml' -File){
                    if($file.LastWriteTimeUtc -lt $started.AddSeconds(-2)){continue}
                    try {
                        [xml]$suite=[IO.File]::ReadAllText($file.FullName)
                        foreach($failure in $suite.SelectNodes('/testsuite/testcase/error | /testsuite/testcase/failure')){
                            $case=$failure.ParentNode
                            $label=$case.GetAttribute('classname')+'.'+$case.GetAttribute('name')
                            Write-Warning ("Failed test: "+$label+" ("+$failure.GetAttribute('type')+")")
                            $failures+=@($label,$failure.GetAttribute('message'),$failure.InnerText,'')
                        }
                    }catch{Write-Warning ("Unable to read test report: "+$file.Name)}
                }
            }
            if($failures.Count -gt 0){
                $logDir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\bpmn-runtime'
                [IO.Directory]::CreateDirectory($logDir) | Out-Null
                $logPath=Join-Path $logDir ('build-'+[guid]::NewGuid().ToString('N')+'.failures.log')
                [IO.File]::WriteAllLines($logPath,[string[]]$failures,[Text.Encoding]::UTF8)
                Write-Warning ("Test failure details: "+$logPath)
            }
        }catch{Write-Warning 'Unable to save test failure details. See Maven output above.'}
        throw 'BPMN candidate build/tests failed. Old runtime unchanged.'
    }
    } finally {
        foreach($key in $buildSecrets.Keys){[Environment]::SetEnvironmentVariable($key,$buildSecrets[$key],'Process')}
    }
    $jar=Join-Path $root 'platform\orchestrator\target-bpmn\orchestrator-0.1.0-SNAPSHOT.jar'
    $builtJar=Join-Path $root "platform\orchestrator\$buildOutput\orchestrator-0.1.0-SNAPSHOT.jar"
    if(-not (Test-Path -LiteralPath $builtJar -PathType Leaf)){throw 'Isolated candidate JAR missing.'}
    $report=Join-Path $root "platform\orchestrator\$buildOutput\surefire-reports\TEST-org.sdd.orchestrator.BpmnQueuedExecutionTest.xml"
    if(-not (Test-Path -LiteralPath $report)){throw 'Native wait-state test report missing.'}
    if((Get-Item -LiteralPath $report).LastWriteTimeUtc -lt $started.AddSeconds(-2)){throw 'Stale native wait-state report.'}
    [xml]$result=Get-Content -LiteralPath $report -Raw
    if([int]$result.testsuite.tests -lt 2 -or [int]$result.testsuite.failures -ne 0 -or [int]$result.testsuite.errors -ne 0 -or [int]$result.testsuite.skipped -ne 0){throw 'Native wait-state tests incomplete.'}
    foreach($test in @('KeycloakAccessTest','WorkspaceHeadersTest','BpmnProductRuntimeSupportTest','BpmnProductPackageTest','BpmnDispatchPolicyTest','BpmnDataflowAdmissionTest','BpmnArtifactPolicyTest','BpmnProductFlowableTest','BpmnProductEvidenceTest','BpmnArtifactJournalTest')){
        $productReport=Join-Path $root ("platform\orchestrator\$buildOutput\surefire-reports\TEST-org.sdd.orchestrator."+ $test +".xml")
        if(-not (Test-Path -LiteralPath $productReport)){throw "Product test report missing: $test"}
        if((Get-Item -LiteralPath $productReport).LastWriteTimeUtc -lt $started.AddSeconds(-2)){throw "Stale product test report: $test"}
        [xml]$productResult=Get-Content -LiteralPath $productReport -Raw
        if([int]$productResult.testsuite.tests -lt 1 -or [int]$productResult.testsuite.failures -ne 0 -or [int]$productResult.testsuite.errors -ne 0 -or [int]$productResult.testsuite.skipped -ne 0){throw "Product tests incomplete: $test"}
    }
    foreach($test in @('ExternalApprovalTest','CoreArchitectureTest','CoreBoundariesTest','BpmnNativeMigrationTest','BpmnMigrationCheckpointTest','BpmnReviewPlanTest','BpmnHumanEditTest','BpmnPeerReviewTest','BpmnTeamReviewFlowableTest','BpmnTeamDiscussionTest','BpmnCollectiveReviewTest','BpmnDecisionTest','ObjectWorkspaceTest','DraftMigrationTest','DraftRetryTest','StageResumeTest','DocumentAssemblyTest','EngineeringDecisionsTest','MethodExecutionTest','ModelExecutionTest','BenchmarkRoutingTest','DispatchReserveTest','ParallelWorkTest','RunClockTest','RouteRehearsalTest','ReworkTraceTest','MemoryMcpTest','BpmnAgentPatchTest')){
        $migrationReport=Join-Path $root ("platform\orchestrator\$buildOutput\surefire-reports\TEST-org.sdd.orchestrator.bpmn."+$test+".xml")
        if(-not (Test-Path -LiteralPath $migrationReport)){throw "Migration test report missing: $test"}
        if((Get-Item -LiteralPath $migrationReport).LastWriteTimeUtc -lt $started.AddSeconds(-2)){throw "Stale migration test report: $test"}
        [xml]$migrationResult=Get-Content -LiteralPath $migrationReport -Raw
        if([int]$migrationResult.testsuite.tests -lt 1 -or [int]$migrationResult.testsuite.failures -ne 0 -or [int]$migrationResult.testsuite.errors -ne 0 -or [int]$migrationResult.testsuite.skipped -ne 0){throw "Migration tests incomplete: $test"}
    }
    Write-Host 'PASS: native migration and exact checkpoint candidate tests.'
    Write-Host 'PASS: integrated UI and candidate Maven tests. No existing JAR replaced.'
    if($BuildOnly){return}
    if(-not $env:KANEO_API_KEY){
        $secure=Read-Host 'Kaneo API key (workspace:read, project:read, task:read)' -AsSecureString
        $env:KANEO_API_KEY=(New-Object System.Net.NetworkCredential('', $secure)).Password
    }
    if($env:KANEO_API_KEY -cnotmatch '^[!-~]{16,1024}$'){throw 'Invalid Kaneo read credential.'}
    $areaJson=& python.exe -B .\local-pilot\bpmn\read-kaneo-areas.py --json
    if($LASTEXITCODE -ne 0){throw 'Actual Kaneo directory unavailable.'}
    $areas=@((($areaJson -join [Environment]::NewLine)|ConvertFrom-Json))
    if($areas.Count -eq 0){throw 'No visible Kaneo areas.'}
    if(-not $TeamId){
        if($areas.Count -eq 1){$TeamId=[string]$areas[0].id}
        else {
            for($i=0;$i -lt $areas.Count;$i++){Write-Host ("{0}. {1}" -f ($i+1),$areas[$i].name)}
            $choice=Read-Host 'Choose the synthetic pilot area number'
            if($choice -notmatch '^[0-9]{1,3}$' -or [int]$choice -lt 1 -or [int]$choice -gt $areas.Count){throw 'Invalid team selection.'}
            $TeamId=[string]$areas[([int]$choice-1)].id
        }
    }
    if($TeamId -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$' -or @($areas|Where-Object {$_.id -ceq $TeamId}).Count -ne 1){throw 'Selected team not confirmed by Kaneo.'}
    $env:SDD_LOCAL_INFRA='podman'
    if($Keycloak){Start-LocalRealm}
    if($VerifyRecovery){
        if(!$RefreshStack){throw 'Recovery rehearsal requires a refresh of an existing BPMN pilot.'}
        Assert-RefreshIdle
        $verifiedProgress=Get-PilotProgressDigest
        $expectedHash=($verifiedProgress -split 'sha256=')[-1]
        cmd.exe /d /c "python.exe -B local-pilot\bpmn\recovery_snapshot.py --create $expectedHash 2>&1"
        if($LASTEXITCODE -ne 0){throw 'Database recovery rehearsal failed before migration. No services stopped.'}
    }
    if($VerifyRecovery){
        Assert-RefreshIdle
        if((Get-PilotProgressDigest) -cne $verifiedProgress){throw 'Progress changed during recovery verification. Migration cancelled.'}
    }
    if($ApplySchema){& python.exe -B .\local-pilot\bpmn\migrate-bpmn.py --apply}
    elseif($RefreshStack){& python.exe -B .\local-pilot\bpmn\migrate-bpmn.py --projects}
    else{& python.exe -B .\local-pilot\bpmn\migrate-bpmn.py}
    if($LASTEXITCODE -ne 0){throw 'BPMN schema verification failed. Do not reset the existing database.'}
    if($VerifyRecovery -and (Get-PilotProgressDigest) -cne $verifiedProgress){
        throw 'Progress changed across migration. Keep the verified snapshot. No services stopped.'
    }
    $db=@{}
    $dbFile=Join-Path $root 'local-pilot\database\.env.orchestrator'
    if(Test-Path (Join-Path $root 'local-pilot\database\.env.fresh')){
        $dbFile=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\install\orchestrator.env'
    }
    foreach($line in (Get-Content -LiteralPath $dbFile)){
        if($line -notmatch '^(SDD_ORCHESTRATOR_DB_PASSWORD|SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD)=([a-f0-9]{64})$'){throw 'Malformed local DB credential file.'}
        $db[$Matches[1]]=$Matches[2]
    }
    if($db.Count -ne 2){throw 'Existing DB credentials incomplete.'}
    . (Join-Path $PSScriptRoot 'session.ps1')
    $session=Get-BpmnSession -Create
    $env:SDD_BPMN_DB_PASSWORD=$db['SDD_ORCHESTRATOR_DB_PASSWORD']
    $env:SDD_BPMN_KANEO_TOKEN=$env:KANEO_API_KEY
    $env:SDD_BPMN_TEAM_GRANTS=(@{operator=@($TeamId);'analyst-reviewer'=@($TeamId)}|ConvertTo-Json -Compress)
    $env:SDD_BPMN_OPERATOR_TOKEN=[string]$session.operator
    $env:SDD_BPMN_ANALYST_TOKEN=[string]$session.analyst
    if($AdmitSyntheticProduct){
        . (Join-Path $PSScriptRoot 'product-config.ps1')
        $configPath=$ProductManifest
        if($RefreshStack){
            $writeToken=Get-BpmnProductSecret 'SDD_BPMN_KANEO_WRITE_TOKEN' -Prompt -Minimum 16
            $gitToken=Get-BpmnProductSecret 'SDD_BPMN_GITHUB_TOKEN' -Prompt -Minimum 20
            if(@($env:SDD_GATEWAY_CHAT_TOKEN,$env:SDD_KNOWLEDGE_READ_TOKEN,$env:SDD_TOOL_EVIDENCE_TOKEN,$env:SDD_ARTIFACT_VALIDATE_TOKEN,$env:SDD_TOOL_EXEC_TOKEN,$writeToken,$gitToken | Sort-Object -CaseSensitive -Unique).Count -ne 7){throw 'Distinct service credentials are required.'}
            if(@(git status --porcelain --untracked-files=no -- platform architecture/bpmn local-pilot database/orchestrator).Count -or $LASTEXITCODE -ne 0){throw 'Tracked sources changed during build.'}
            Assert-RefreshIdle
            $progressBefore=Get-PilotProgressDigest
            if($VerifyRecovery -and $progressBefore -cne $verifiedProgress){throw 'Verified snapshot is stale. Refresh cancelled.'}
            Write-Host ("BPMN before cutover: "+$progressBefore)
            $pendingManifest=Restart-PilotComponents $root $buildOutput $ProductManifest $commit $originalHash
            if((Get-PilotProgressDigest) -cne $progressBefore){throw 'BPMN progress changed during cutover. Inspect the active tasks. Manifest unchanged.'}
            $configPath=$pendingManifest
            $env:SDD_BPMN_KANEO_WRITE_TOKEN=$writeToken
            $env:SDD_BPMN_GITHUB_TOKEN=$gitToken
        }
        $env:SPRING_APPLICATION_JSON=Get-BpmnProductConfig -ManifestPath $configPath -Root $root -TeamId $TeamId -Session $session
    }
    $dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\bpmn-runtime'
    New-Item -ItemType Directory -Force -Path $dir|Out-Null
    $stamp=[guid]::NewGuid().ToString('N')
    $args=@('-Xms128m','-Xmx512m','-Dloader.main=org.sdd.bpmnpilot.BpmnPilotApplication','-cp',('"'+$jar+'"'),'org.springframework.boot.loader.launch.PropertiesLauncher','--spring.config.location=classpath:/bpmn-pilot.yml')
    if($drawioReady){$args=@(('"-Dsdd.drawio.path='+$drawioPath+'"'))+$args}
    $proc=Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $args -WorkingDirectory $root -RedirectStandardOutput (Join-Path $dir "$stamp.out.log") -RedirectStandardError (Join-Path $dir "$stamp.err.log") -PassThru
    Write-Host ('BPMN runtime PID: '+$proc.Id+'; logs: '+$dir)
    $deadline=(Get-Date).AddSeconds(90)
    $healthy=$false
    do{
        if($proc.HasExited){
            $outPath=Join-Path $dir "$stamp.out.log"
            $errPath=Join-Path $dir "$stamp.err.log"
            $reason='Startup failed'
            $match=Select-String -LiteralPath @($outPath,$errPath) -Pattern 'Product admission configuration invalid \[[a-zA-Z0-9 -]{1,90}\]' -ErrorAction SilentlyContinue | Select-Object -First 1
            if($match){$reason=$match.Matches[0].Value}
            throw "BPMN PID $($proc.Id) exited ($($proc.ExitCode)). $reason. Logs: $outPath and $errPath"
        }
        try{
            $request=[System.Net.HttpWebRequest][System.Net.WebRequest]::Create('http://127.0.0.1:5181/actuator/health')
            $request.Proxy=$null;$request.AllowAutoRedirect=$false;$request.Timeout=1500
            $response=$request.GetResponse()
            try{$reader=New-Object IO.StreamReader($response.GetResponseStream());try{$health=$reader.ReadToEnd()|ConvertFrom-Json}finally{$reader.Dispose()};$healthy=([int]$response.StatusCode -eq 200 -and $health.status -ceq 'UP')}finally{$response.Dispose()}
        }catch{}
        if($healthy){break}
        Start-Sleep -Seconds 2
    }while((Get-Date) -lt $deadline)
    if(-not $healthy){throw 'Candidate health not confirmed. Inspect only the candidate process; no automatic restart.'}
    Test-LocalRuntime
    if($RefreshStack){
        if((git rev-parse HEAD).Trim() -cne $commit){throw 'Git HEAD changed during restart. Manifest unchanged.'}
        if((Get-PilotProgressDigest) -cne $progressBefore){throw 'BPMN progress changed during startup. Check for concurrent activity. Manifest unchanged.'}
        Write-Host ("PASS: BPMN progress unchanged: "+$progressBefore)
        $backup=Save-VerifiedManifest $ProductManifest $pendingManifest $originalHash
        Write-Host ("PASS: product manifest updated. Backup: "+$backup)
        $pendingManifest=$null
    }
    if($Keycloak){
        Write-Host 'PASS: Keycloak SSO. Login operator. Use .\local-pilot\bpmn\copy-keycloak-password.ps1 -Role operator'
    }else{
        Set-Clipboard -Value ([string]$session.operator)
        Write-Host 'PASS: real BPMN runtime and authoring API readiness; operator token copied to clipboard.'
    }
    Write-Host 'Open http://127.0.0.1:5180/bpmn-pilot.html'
    if($AdmitSyntheticProduct){Write-Host 'Synthetic product profile enabled for the explicitly admitted resources. E01-E16 still require real acceptance.'}
    else{Write-Host 'Only Kaneo read diagnostics admitted. Full product/agents/PR remain NO-GO.'}
}finally{
    if($refreshLock){$refreshLock.Dispose()}
    if($pendingManifest){Write-Warning ("Manifest unchanged. Candidate retained at "+$pendingManifest)}
    if(($RefreshStack -or $BuildOnly) -and $buildOutput -match '^target/refresh-[a-f0-9]{32}$'){
        foreach($module in @('orchestrator','model-gateway')){
            $stagePath=Join-Path $root "platform\$module\$buildOutput"
            if(Test-Path -LiteralPath $stagePath){Remove-Item -LiteralPath $stagePath -Recurse -Force -ErrorAction SilentlyContinue}
        }
    }
    foreach($name in $secretNames){[Environment]::SetEnvironmentVariable($name,$previous[$name],'Process')}
    $env:SDD_LOCAL_INFRA=$oldInfra
    $env:KANEO_API_KEY=$oldKaneo
    Pop-Location
}
