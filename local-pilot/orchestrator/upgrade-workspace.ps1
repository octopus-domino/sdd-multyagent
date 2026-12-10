# Upgrade the Workspace and knowledge API while preserving the existing blocked calculator run.
# No image pull, DB migration/reset, or automatic rework. Use original PowerShell session.
[CmdletBinding()]
param([switch]$EnableWorker)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ($env:SDD_LOCAL_INFRA -cne 'podman') { throw 'Require the existing Podman local pilot.' }
    $runId = 'a35a57f4-838f-4e94-af07-71795199dc51'
    $workflow = 'aa2db01108dc35cbf5a0045ce6ea8d309dcd43525986d6e403e6dc561c5b3c11'
    $admin = @{Authorization = 'Bearer ' + $env:SDD_ORCHESTRATOR_OPERATE_TOKEN}
    function Read-Run {
        $p = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/runs?status=ALL&offset=0' -Headers $admin -TimeoutSec 10
        if (@($p.rows).Count -ne 1 -or $p.hasNext -or $p.rows[0].id -cne $runId) { throw 'Expected exactly the original calculator run.' }
        $s = Invoke-RestMethod ("http://127.0.0.1:8086/v1/runs/" + $runId) -Headers $admin -TimeoutSec 10
        if ($s.status -cne 'BLOCKED' -or $s.stage -cne 'DESIGN' -or $s.workflowSha256 -cne $workflow) {
            throw 'The original run must remain blocked at DESIGN. No automatic migration or retry.'
        }
        return $s
    }
    function Wait-Health([int]$Port) {
        $deadline = (Get-Date).AddSeconds(120)
        do {
            try {
                $h = Invoke-RestMethod ("http://127.0.0.1:$Port/actuator/health") -TimeoutSec 3
                if ($h.status -ceq 'UP') { return }
            } catch {}
            Start-Sleep -Seconds 2
        } while ((Get-Date) -lt $deadline)
        throw "Health on port $Port not confirmed."
    }
    function Stop-VerifiedJava([string]$Jar,[int]$ApiPort,[int]$HealthPort) {
        $api = @(Get-NetTCPConnection -LocalPort $ApiPort -State Listen)
        $health = @(Get-NetTCPConnection -LocalPort $HealthPort -State Listen)
        $ids = @(($api + $health) | Select-Object -ExpandProperty OwningProcess -Unique)
        if ($api.Count -eq 0 -or $health.Count -eq 0 -or $ids.Count -ne 1 -or $ids[0] -le 0) { throw "Cannot identify one Java process on $ApiPort." }
        $procId = [int]$ids[0]
        $handle = [System.Diagnostics.Process]::GetProcessById($procId)
        try {
            $null = $handle.Handle
            $process = Get-CimInstance Win32_Process -Filter "ProcessId=$procId"
            $escaped = [regex]::Escape($Jar)
            $pattern = '(?i)(?:^|\s)-jar\s+(?:"' + $escaped + '"|' + $escaped + ')(?=\s|$)'
            if ($handle.HasExited -or $process.Name -ine 'java.exe' -or $process.CommandLine -notmatch $pattern) {
                throw "Unexpected process on $ApiPort."
            }
            if (-not $handle.HasExited) { $handle.Kill() }
            if (-not $handle.WaitForExit(30000) -or -not $handle.HasExited) { throw 'Java exit unconfirmed.' }
        } finally { $handle.Dispose() }
        $deadline = (Get-Date).AddSeconds(30)
        do {
            $listeners = @(Get-NetTCPConnection -LocalPort $ApiPort,$HealthPort -State Listen -ErrorAction SilentlyContinue)
            if ($listeners.Count -eq 0) { return }
            Start-Sleep -Milliseconds 500
        } while ((Get-Date) -lt $deadline)
        throw "Listener on $ApiPort/$HealthPort remains occupied."
    }
    $me = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/me' -Headers $admin -TimeoutSec 10
    if ($me.id -cne 'operator' -or $me.scope -cne 'demo') { throw 'Unexpected operator.' }
    $before = Read-Run
    $identity = Join-Path $root 'infrastructure\workspace\identities.example.yml'
    $orch = Join-Path $root 'platform\orchestrator\target\orchestrator-0.1.0-SNAPSHOT.jar'
    $knowledge = Join-Path $root 'platform\knowledge-service\target\knowledge-service-0.1.0-SNAPSHOT.jar'
    foreach ($jar in @($orch,$knowledge)) { if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Missing $jar" } }
    $names = @([regex]::Matches([IO.File]::ReadAllText($identity),'\$\{(SDD_[A-Z0-9_]+)\}') | ForEach-Object {$_.Groups[1].Value})
    $names += @('SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN','SDD_KNOWLEDGE_OTHER_TOKEN','SDD_GATEWAY_CHAT_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN','SDD_TOOL_EVIDENCE_TOKEN')
    foreach ($name in $names) {
        if ([Environment]::GetEnvironmentVariable($name,'Process') -cnotmatch '^[!-~]{32,1024}$') { throw "Missing session credential $name." }
    }
    if ($env:SDD_ORCHESTRATOR_JDBC_URL -cne 'jdbc:postgresql://127.0.0.1:55432/sdd_orchestrator_test?currentSchema=flowable' -or
        $env:SDD_ORCHESTRATOR_DB_USER -cne 'orchestration_app' -or
        $env:SDD_KNOWLEDGE_JDBC_URL -cne 'jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test' -or
        $env:SDD_KNOWLEDGE_DB_USER -cne 'knowledge_app') { throw 'Unexpected database environment.' }
    if (@(Get-ChildItem Env: | Where-Object {$_.Name -match '^(SPRING_|ORCHESTRATOR_|PILOT_|SERVER_|MANAGEMENT_|FLOWABLE_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)'}).Count) {
        throw 'Unexpected configuration overrides.'
    }
    $policy = (& python.exe .\local-pilot\orchestrator\policy-hash.py).Trim()
    if ($LASTEXITCODE -ne 0 -or $policy -cne 'ac201b2fc5f75269bebdb6a66ce9d9650a9876fd1f01cea04615c4fbe0197de4' -or $policy -cne $env:SDD_VALIDATION_POLICY_SHA256) { throw 'Validation policy changed.' }
    $drive = [IO.Path]::GetPathRoot($root).Substring(0,1)
    if ((Get-PSDrive -Name $drive).Free -lt 2GB) { throw 'Less than 2 GiB free before package.' }
    $dirty = @(git status --porcelain --untracked-files=no -- platform infrastructure/workspace/identities.example.yml)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) { throw 'Modified source files; inspect before building.' }
    # Build and test the changed frontend using installed dependencies while services still run.
    Push-Location (Join-Path $root 'platform\workspace')
    try {
        if (-not (Test-Path 'node_modules\.bin\vite.cmd')) { throw 'Existing npm dependencies required; no automatic install.' }
        cmd.exe /d /c 'npm.cmd test 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace tests failed.' }
        cmd.exe /d /c 'npm.cmd run build 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace build failed.' }
    } finally { Pop-Location }
    $again = Read-Run
    if ($again.version -ne $before.version -or $again.snapshotSha256 -cne $before.snapshotSha256) { throw 'Run changed during preflight.' }
    $stamp = [guid]::NewGuid().ToString('N').Substring(0,8)
    $orchBackup = $orch + '.workspace-' + $stamp + '.bak'
    $knowledgeBackup = $knowledge + '.workspace-' + $stamp + '.bak'
    Copy-Item -LiteralPath $orch -Destination $orchBackup
    Copy-Item -LiteralPath $knowledge -Destination $knowledgeBackup
    Write-Host "Previous JARs: $orchBackup and $knowledgeBackup"
    Stop-VerifiedJava $orch 8086 8186
    Stop-VerifiedJava $knowledge 8087 8187
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl knowledge-service,orchestrator -am -Pworkspace-ui package 2>&1'
    if ($LASTEXITCODE -ne 0) {
        Copy-Item -LiteralPath $orchBackup -Destination $orch -Force
        Copy-Item -LiteralPath $knowledgeBackup -Destination $knowledge -Force
        throw 'Offline Maven failed. Both previous JARs restored; services stopped for diagnosis.'
    }
    & .\local-pilot\knowledge\start.ps1
    Wait-Health 8187
    # Same accepted DB/runtime configuration; no schema bootstrap. Existing run is BLOCKED.
    $uri = ([Uri]$identity).AbsoluteUri
    $javaArgs = @('-Xms128m','-Xmx768m','-jar',('"' + $orch + '"'),('--spring.config.additional-location=' + $uri))
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED = if ($EnableWorker) {'true'} else {'false'}
    try {
        $child = Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $javaArgs -WorkingDirectory $root -PassThru
    } finally { $env:SDD_ORCHESTRATOR_WORKER_ENABLED = 'false' }
    Wait-Health 8186
    $after = Read-Run
    if ($after.version -ne $before.version -or $after.snapshotSha256 -cne $before.snapshotSha256 -or $after.attempts -ne $before.attempts) {
        throw 'Original run state differs. No retry; inspect.'
    }
    $me = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/me' -Headers $admin -TimeoutSec 10
    if ($me.workerEnabled -ne [bool]$EnableWorker -or 'knowledge:write' -notin @($me.permissions)) { throw 'New Workspace permissions or worker state mismatch.' }
    $catalog = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/knowledge/documents?offset=0' -Headers $admin -TimeoutSec 10
    foreach ($id in @('CALC-SCOPE','CALC-ENGINEERING','CALC-QUALITY')) {
        if ($id -notin @($catalog.rows | ForEach-Object {$_.documentId})) { throw "Missing original knowledge $id." }
    }
    $design = @{Authorization = 'Bearer ' + $env:SDD_ORCHESTRATOR_DESIGN_TOKEN}
    $reviewer = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/me' -Headers $design -TimeoutSec 10
    if ('knowledge:activate' -notin @($reviewer.permissions) -or 'knowledge:write' -in @($reviewer.permissions)) { throw 'Knowledge approval permissions mismatch.' }
    Write-Host 'PASS: original blocked run, snapshot, attempt count and workflow preserved.'
    Write-Host 'PASS: Workspace knowledge catalog and separate editor/approver identities.'
    Write-Host ('Worker enabled: ' + $me.workerEnabled + '; no retry or inference requested.')
    Write-Host 'Refresh http://127.0.0.1:8086/ and sign in again.'
} finally { Pop-Location }
