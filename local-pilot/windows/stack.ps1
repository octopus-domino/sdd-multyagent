[CmdletBinding()]
param([Parameter(Mandatory)][string]$StateDir,[switch]$ChangeKeys,[switch]$Keycloak)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot\..\..").Path
$base=Split-Path $StateDir
if(Test-Path (Join-Path $base 'keycloak-local.dpapi')){$Keycloak=$true}
$head=(& git.exe rev-parse HEAD).Trim()
if($LASTEXITCODE -ne 0 -or $head -cnotmatch '^[a-f0-9]{40}$'){throw 'Invalid revision.'}
. "$PSScriptRoot\..\pilot-helpers.ps1"
. "$PSScriptRoot\credentials.ps1"
$sessionFile=Join-Path $base 'session.dpapi'
$keysFile=Join-Path $StateDir 'external.dpapi'
$dbFile=Join-Path $StateDir 'database.dpapi'
$manifest=Join-Path $StateDir "calculator-$head.json"
$admission=Join-Path $StateDir "images-$head.json"
$names=@('SDD_CODEX_ADAPTER_TOKEN','SDD_GATEWAY_CHAT_TOKEN','SDD_GATEWAY_EMBED_TOKEN',
         'SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN',
         'SDD_KNOWLEDGE_OTHER_TOKEN','SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN',
         'SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
$other=@('SDD_ORCHESTRATOR_WORKER_ENABLED','SDD_CODEX_MODEL','SDD_CODEX_PILOT_CONFIRM','SDD_VALIDATION_POLICY_SHA256',
         'SDD_ORCHESTRATOR_DB_PASSWORD','SDD_KNOWLEDGE_DB_PASSWORD','SDD_BPMN_GITHUB_TOKEN','KANEO_API_KEY','SDD_BPMN_KANEO_WRITE_TOKEN')
$prior=@{}
foreach($name in ($names+$other)){
    $prior[$name]=[Environment]::GetEnvironmentVariable($name,'Process')
    [Environment]::SetEnvironmentVariable($name,$null,'Process')
}
function Confirm-Step([string]$label){
    if($LASTEXITCODE -ne 0){throw "$label failed (exit $LASTEXITCODE). Correct the issue and repeat the same installer."}
}
function Set-PilotTokens($keys,[string[]]$list){
    foreach($name in $list){[Environment]::SetEnvironmentVariable($name,$keys.$name,'Process')}
}
function Clear-PilotTokens {
    foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$null,'Process')}
}
try {
    if(Test-Port 5180){
        if($ChangeKeys){throw 'Stop the verified BPMN runtime before replacing external credentials.'}
        if(!(Test-Path $manifest)){throw 'An unrelated or older BPMN runtime is active.'}
        if($Keycloak){
            if((Request-Local 'http://127.0.0.1:5180/v1/auth/config').Json.mode -cne 'keycloak'){throw 'Existing runtime uses pilot tokens. Use the explicit refresh command.'}
            & .\local-pilot\bpmn\verify-running-bpmn.ps1
        }else{
            . "$PSScriptRoot\..\bpmn\session.ps1"
            $session=Get-BpmnSession
            if((Request-Local 'http://127.0.0.1:5180/v1/bpmn/me' 'GET' $session.operator).Json.id -cne 'operator'){throw 'Runtime ownership not verified.'}
        }
        if(!(Test-Path "$StateDir\accepted-$head")){throw 'Previous HTTP acceptance incomplete. Inspect the runtime logs before retry.'}
        foreach($port in @(5181,8087,8088,8089,8090,8093,8095,55432)){
            if(!(Test-Port $port)){throw "Partial deployment. Check port $port."}
        }
        Write-Host 'Already running: http://127.0.0.1:5180/bpmn-pilot.html'
        return
    }
    Write-Host '[1/7] Platform dependencies and tests'
    $codex=Get-Command codex.cmd -ErrorAction SilentlyContinue
    if(!$codex){
        & npm.cmd install --global '@openai/codex@0.170.0'
        Confirm-Step 'Codex CLI installation'
    }
    if((& codex.cmd --version) -cne 'codex-cli 0.170.0'){throw 'Use the admitted Codex CLI 0.170.0 in this dedicated profile.'}
    cmd.exe /d /c 'codex.cmd login status 2>&1'
    if($LASTEXITCODE -ne 0){& codex.cmd login;Confirm-Step 'Sign in through the Codex browser flow'}
    if(!(Test-Path "$StateDir\build-$head") -or !(Test-Path 'platform\workspace\node_modules\.bin\vite.cmd') -or
       !(Test-Path 'platform\orchestrator\target\orchestrator-0.1.0-SNAPSHOT.jar')){
        Push-Location platform\workspace
        try{
            cmd.exe /d /c 'npm.cmd install --ignore-scripts --package-lock=false --no-audit --no-fund 2>&1'
            Confirm-Step 'Workspace dependencies'
        }finally{Pop-Location}
        & .\local-pilot\bpmn\prepare-openspec.ps1
        cmd.exe /d /c 'mvn.cmd -B -f platform/pom.xml -pl orchestrator,model-gateway,knowledge-service -am package 2>&1'
        Confirm-Step 'Maven build'
        & .\local-pilot\bpmn\deploy-bpmn-pilot.ps1 -BuildOnly
        New-Item -Force -ItemType File -Path "$StateDir\build-$head"|Out-Null
    }
    Write-Host '[2/7] Rootless Sandbox and validation smoke tests'
    if(!(Test-Path $admission)){
        & .\local-pilot\sandbox\build-java.ps1 |Tee-Object -Variable build
        $ids=@($build|Where-Object {$_ -cmatch '^SDD_SANDBOX_IMAGE_ID=sha256:[a-f0-9]{64}$'})
        if($ids.Count -ne 1){throw 'Unconfirmed Java image.'}
        & .\local-pilot\sandbox\build-validation.ps1 -JavaImageId ($ids[0].Split('=')[1]) -AdmissionManifest $admission
    }
    $images=Get-Content -Raw -LiteralPath $admission|ConvertFrom-Json
    $env:SDD_VALIDATION_POLICY_SHA256=(& python.exe -B local-pilot/orchestrator/policy-hash.py).Trim()
    if($images.sourceCommit -cne $head -or $images.policySha256 -cne $env:SDD_VALIDATION_POLICY_SHA256){throw 'Admission differs from current revision.'}
    Write-Host '[3/7] PostgreSQL, pgvector, Kaneo and Flowable'
    if(!(Test-Path $dbFile)){
        if(Test-Path local-pilot\database\.env.fresh){throw 'Database credentials missing. Recover the DPAPI vault.'}
        Save-PilotVault $dbFile @{admin=New-PilotKey;knowledge=New-PilotKey;kaneo=New-PilotKey;auth=New-PilotKey}
    }
    $db=Read-PilotVault $dbFile
    $db|ConvertTo-Json -Compress|& python.exe -B local-pilot/windows/fresh.py provision
    Confirm-Step 'Container provisioning'
    Wait-Until 'Kaneo' { (Request-Local 'http://127.0.0.1:8095/api/health').Code -eq 200 }
    & .\local-pilot\orchestrator\start.ps1 -FreshBootstrapOnly
    Remove-Item Env:SDD_ORCHESTRATOR_DB_PASSWORD -ErrorAction SilentlyContinue
    if(!(Test-Path $sessionFile)){
        $internal=@{}
        foreach($name in $names){$internal[$name]=New-PilotKey}
        $internal['SDD_CODEX_MODEL']=Read-Host 'Codex model name (Enter for CLI default)'
        if($internal['SDD_CODEX_MODEL'] -cnotmatch '^[A-Za-z0-9._-]{0,100}$'){throw 'Invalid model name.'}
        Save-PilotVault $sessionFile $internal
    }
    $keys=Read-PilotVault $sessionFile
    if(@($names|ForEach-Object {$keys.$_}|Sort-Object -Unique).Count -ne $names.Count){throw 'Invalid internal token set.'}
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED='false'
    Write-Host '[4/7] Tool Gateway PostgreSQL and verified sandbox'
    $sandbox=Test-Port 8093
    $gateway=Test-Port 8089
    if($sandbox -ne $gateway){throw 'Partial execution stack. Inspect gateway and sandbox logs. No process replaced.'}
    if(!$gateway){
        & .\local-pilot\execution\upgrade-receipts.ps1 -Offline -InitializeEmpty
        Set-PilotTokens $keys $names[7..10]
        & .\local-pilot\execution\start.ps1 -AdmissionManifest $admission
        Clear-PilotTokens
    }
    if(!(Test-ExecutionAuth 8093 '/internal/v1/execute' $keys.SDD_SANDBOX_TOKEN) -or
       !(Test-ExecutionAuth 8089 '/v1/tools/validate' $keys.SDD_ARTIFACT_VALIDATE_TOKEN) -or
       !(Test-ExecutionAuth 8089 '/v1/tools/execute' $keys.SDD_TOOL_EXEC_TOKEN) -or
       !(Test-ExecutionAuth 8089 '/v1/tools/evidence' $keys.SDD_TOOL_EVIDENCE_TOKEN)){throw 'Unexpected execution endpoints.'}
    Write-Host '[5/7] Codex Adapter, Model Gateway, Knowledge Service'
    $env:SDD_CODEX_MODEL=$keys.SDD_CODEX_MODEL
    Set-PilotTokens $keys $names[0..2]
    if(!(Test-Port 8090)){Start-PilotAdapter $root}
    Wait-Until 'Codex Adapter' { (Request-Local 'http://127.0.0.1:8090/v1/chat/completions' 'POST' $keys.SDD_CODEX_ADAPTER_TOKEN '{}').Json.code -ceq 'unsupported-profile' }
    if(!(Test-Port 8088)){& .\local-pilot\codex-adapter\start-gateway.ps1}
    Wait-Until 'Model Gateway' { Test-Health 8188 '/actuator/health' 'UP' }
    Clear-PilotTokens
    Set-PilotTokens $keys $names[3..6]
    if(!(Test-Port 8087)){
        $env:SDD_KNOWLEDGE_JDBC_URL='jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test'
        $env:SDD_KNOWLEDGE_DB_USER='knowledge_app'
        $env:SDD_KNOWLEDGE_DB_PASSWORD=$db.knowledge
        & .\local-pilot\knowledge\start.ps1
        Remove-Item Env:SDD_KNOWLEDGE_DB_PASSWORD
    }
    Wait-Until 'Knowledge' { Test-Health 8187 '/actuator/health' 'UP' }
    if(!(Test-Path "$StateDir\knowledge-$head")){
        Write-Host 'Review local-pilot/knowledge/documents before confirming activation.'
        & python.exe -B local-pilot/knowledge/seed.py --activate
        Confirm-Step 'Knowledge activation'
        New-Item -ItemType File -Path "$StateDir\knowledge-$head"|Out-Null
    }
    Clear-PilotTokens
    Write-Host '[6/7] External credentials and launch manifest'
    Write-Host 'Open http://127.0.0.1:8095 and register. Create a workspace, Calculator project, and a synthetic story assigned to yourself.'
    Write-Host 'Create two API keys in Settings > Account > API Keys. Use a dedicated test repository and a repository-scoped GitHub token.'
    if($ChangeKeys -or !(Test-Path $keysFile)){
        $external=@{}
        $external['KANEO_API_KEY']=Read-PilotKey 'Kaneo read (workspace/project/task read)' 16
        $external['SDD_BPMN_KANEO_WRITE_TOKEN']=Read-PilotKey 'Kaneo execution (project/task read, tasks and comments write)' 16
        $external['SDD_BPMN_GITHUB_TOKEN']=Read-PilotKey 'GitHub token (Metadata read, Contents and Pull requests read/write)' 20
        if(@($external.Values|Sort-Object -CaseSensitive -Unique).Count -ne 3){throw 'Use three distinct credentials.'}
    }else{$external=Read-PilotVault $keysFile}
    Set-PilotTokens $external @('KANEO_API_KEY','SDD_BPMN_KANEO_WRITE_TOKEN','SDD_BPMN_GITHUB_TOKEN')
    Set-PilotTokens $keys @('SDD_GATEWAY_CHAT_TOKEN')
    if(!(Test-Path $manifest) -or $ChangeKeys -or !(Test-Path "$StateDir\accepted-$head")){
        $tmp="$manifest.$([guid]::NewGuid().ToString('N'))"
        & python.exe -B local-pilot/windows/manifest.py $admission $tmp
        Confirm-Step 'Binding and approval'
        Move-Item -LiteralPath $tmp -Destination $manifest -Force
    }
    if($ChangeKeys -and (Test-Path $keysFile)){Move-Item -LiteralPath $keysFile -Destination "$keysFile.$([guid]::NewGuid().ToString('N')).bak"}
    if($external -is [hashtable] -and (Read-Host 'Save the three API keys with Windows DPAPI for this user? [y/N]') -eq 'y'){
        Save-PilotVault $keysFile $external -Replace
    }
    Write-Host '[7/7] BPMN publication services, database migrations, UI and HTTP acceptance'
    Set-PilotTokens $keys @('SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN','SDD_TOOL_EXEC_TOKEN')
    & .\local-pilot\bpmn\deploy-bpmn-pilot.ps1 -Keycloak:$Keycloak -ApplySchema -ProductManifest $manifest -AdmitSyntheticProduct
    [IO.File]::WriteAllText((Join-Path $base 'last-product-manifest.txt'),$manifest)
    New-Item -Force -ItemType File -Path "$StateDir\accepted-$head"|Out-Null
    Write-Host 'PASS: http://127.0.0.1:5180/bpmn-pilot.html'
    if(!$Keycloak){Write-Host 'Copy the operator token with .\local-pilot\bpmn\copy-bpmn-token.ps1 -Role operator'}
}finally{
    foreach($name in $prior.Keys){[Environment]::SetEnvironmentVariable($name,$prior[$name],'Process')}
}
