# Controlled local cutover only. No DB reset, image build, pulls, approvals or inference.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ($env:SDD_LOCAL_INFRA -cne 'podman') { throw 'Existing Podman pilot required.' }
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED = 'false'
    $policy = (& python.exe .\local-pilot\orchestrator\policy-hash.py).Trim()
    if ($LASTEXITCODE -ne 0 -or $policy -cne '650aff32a017da8ef12c38614799bf4e9a97ebe8e2d688c2c9a0bb67966563bd') { throw 'Source policy does not match accepted candidate.' }
    $image = 'sha256:80462859107dbe9ca325ebe94107d37931f8e3201e93e0104a8e986993bdebf5'
    $actual = (& wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec /usr/bin/podman --remote=false image inspect '--format={{.Id}}' $image).Trim()
    if ($LASTEXITCODE -ne 0 -or $actual.Replace('sha256:','') -cne $image.Substring(7)) { throw 'Accepted candidate image unavailable.' }
    $dirty = @(git status --porcelain --untracked-files=no -- platform schemas standards local-pilot infrastructure/workspace/identities.example.yml)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) { throw 'Modified source; inspect before cutover.' }
    if ((Get-PSDrive -Name ([IO.Path]::GetPathRoot($root).Substring(0,1))).Free -lt 2GB) { throw 'Less than 2 GiB free.' }
    $identity = Join-Path $root 'infrastructure\workspace\identities.example.yml'
    $names = @([regex]::Matches([IO.File]::ReadAllText($identity),'\$\{(SDD_[A-Z0-9_]+)\}') | ForEach-Object {$_.Groups[1].Value})
    $names += @('SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN','SDD_KNOWLEDGE_OTHER_TOKEN','SDD_GATEWAY_CHAT_TOKEN','SDD_GATEWAY_EMBED_TOKEN','SDD_CODEX_ADAPTER_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_SANDBOX_TOKEN')
    foreach ($name in $names) {
        if ([Environment]::GetEnvironmentVariable($name,'Process') -cnotmatch '^[!-~]{32,1024}$') { throw "Missing session credential $name." }
    }
    if ($env:SDD_ORCHESTRATOR_JDBC_URL -cne 'jdbc:postgresql://127.0.0.1:55432/sdd_orchestrator_test?currentSchema=flowable' -or
        $env:SDD_ORCHESTRATOR_DB_USER -cne 'orchestration_app') { throw 'Unexpected Orchestrator database environment.' }
    if (@(Get-ChildItem Env: | Where-Object {$_.Name -match '^(SPRING_|ORCHESTRATOR_|PILOT_|SERVER_|MANAGEMENT_|FLOWABLE_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)'}).Count) { throw 'Unexpected configuration overrides.' }
    $jar = Join-Path $root 'platform\orchestrator\target\orchestrator-0.1.0-SNAPSHOT.jar'
    if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw 'Old JAR missing.' }
    $dist = Join-Path $root 'platform\workspace\dist'
    if (-not (Test-Path (Join-Path $dist 'index.html')) -or
        -not (Test-Path (Join-Path $dist 'assets\index-PQokqAlu.js'))) { throw 'Accepted v3 frontend dist missing. Run test-approval-lifecycle.ps1 first.' }
    $dir = Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $stamp = [guid]::NewGuid().ToString('N').Substring(0,8)
    $checkpoint = Join-Path $dir ('v3-cutover-' + $stamp + '.json')
    & python.exe -B .\local-pilot\orchestrator\check-v3-cutover.py before $checkpoint
    if ($LASTEXITCODE -ne 0) { throw 'Original history/receipt preflight failed.' }
    function Execution-Process([string]$User,[string]$Role,[string]$Action) {
        Get-Content -LiteralPath (Join-Path $root 'local-pilot\execution\stop-verified.py') -Raw |
            & wsl.exe -d Ubuntu-24.04 -u $User --cd / --exec /usr/bin/python3 -B - $Role $Action
        if ($LASTEXITCODE -ne 0) { throw "Execution $Role $Action failed; inspect before retry." }
    }
    Execution-Process sddgateway gateway check
    Execution-Process sddpilot sandbox check
    $api = @(Get-NetTCPConnection -LocalPort 8086 -State Listen)
    $health = @(Get-NetTCPConnection -LocalPort 8186 -State Listen)
    $ids = @(($api + $health) | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($api.Count -eq 0 -or $health.Count -eq 0 -or $ids.Count -ne 1 -or $ids[0] -le 0) { throw 'Cannot identify one Orchestrator.' }
    $procId = [int]$ids[0]
    $handle = [System.Diagnostics.Process]::GetProcessById($procId)
    $backup = $jar + '.before-v3-' + $stamp + '.bak'
    try {
        $null = $handle.Handle
        $process = Get-CimInstance Win32_Process -Filter "ProcessId=$procId"
        $escaped = [regex]::Escape($jar)
        $pattern = '(?i)(?:^|\s)-jar\s+(?:"' + $escaped + '"|' + $escaped + ')(?=\s|$)'
        if ($handle.HasExited -or $process.Name -ine 'java.exe' -or $process.CommandLine -notmatch $pattern) { throw 'Unexpected Orchestrator identity.' }
        Copy-Item -LiteralPath $jar -Destination $backup
        Write-Host "Previous JAR: $backup"
        Write-Host "Checkpoint: $checkpoint"
        # Blocked run and idle execution pair were checked. No other clients during cutover.
        if (-not $handle.HasExited) { $handle.Kill() }
        if (-not $handle.WaitForExit(30000) -or -not $handle.HasExited) { throw 'Orchestrator exit unconfirmed.' }
    } finally { $handle.Dispose() }
    $deadline=(Get-Date).AddSeconds(30)
    do {
        $listeners=@(Get-NetTCPConnection -LocalPort 8086,8186 -State Listen -ErrorAction SilentlyContinue)
        if ($listeners.Count -eq 0) { break }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    if ($listeners.Count -ne 0) { throw 'Orchestrator ports still occupied.' }
    # Maven test + frontend build already accepted; package only, using the existing dist.
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl orchestrator -am -Pworkspace-ui -DskipTests package 2>&1'
    if ($LASTEXITCODE -ne 0) {
        Copy-Item -LiteralPath $backup -Destination $jar -Force
        throw 'Package failed; original JAR restored. Orchestrator stopped; execution services not replaced.'
    }
    $entries = @(& jar.exe tf $jar)
    if ($LASTEXITCODE -ne 0 -or 'BOOT-INF/classes/org/sdd/orchestrator/RequirementsEditor.class' -notin $entries -or
        'BOOT-INF/classes/static/assets/index-PQokqAlu.js' -notin $entries) { throw 'Packaged v3 artifacts missing. Do not start.' }
    Execution-Process sddgateway gateway stop
    Execution-Process sddpilot sandbox stop
    $deadline=(Get-Date).AddSeconds(30)
    do {
        $listeners=@(Get-NetTCPConnection -LocalPort 8089,8093 -State Listen -ErrorAction SilentlyContinue)
        if ($listeners.Count -eq 0) { break }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    if ($listeners.Count -ne 0) { throw 'Execution forwarding ports still occupied. No blind restart.' }
    $env:SDD_VALIDATION_POLICY_SHA256 = $policy
    & .\local-pilot\execution\start.ps1
    cmd.exe /d /c 'python.exe -B local-pilot/execution/smoke-v2-http.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'New HTTP policy/receipt acceptance failed. Orchestrator remains stopped.' }
    # Original DB and identity environment. No schema initialization.
    $uri=([Uri]$identity).AbsoluteUri
    $javaArgs=@('-Xms128m','-Xmx768m','-jar',('"' + $jar + '"'),('--spring.config.additional-location=' + $uri))
    $child=Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $javaArgs -WorkingDirectory $root -PassThru
    $deadline=(Get-Date).AddSeconds(120)
    $ready=$false
    do {
        try {
            $h=Invoke-RestMethod 'http://127.0.0.1:8186/actuator/health' -TimeoutSec 3
            if ($h.status -ceq 'UP') { $ready=$true;break }
        } catch {}
        if ($child.HasExited) { throw 'New Orchestrator exited; inspect log.' }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    if (-not $ready) { throw 'New Orchestrator readiness unconfirmed.' }
    & python.exe -B .\local-pilot\orchestrator\check-v3-cutover.py after $checkpoint
    if ($LASTEXITCODE -ne 0) { throw 'Historical readback failed; do not activate worker.' }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-approvals.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Matrix/identity readback failed.' }
    & .\local-pilot\start-local.ps1
    Write-Host 'PASS: v3 controlled cutover; old run and receipts preserved; worker disabled.'
    Write-Host 'Do not retry old run. Refresh Workspace and sign in again.'
} finally { Pop-Location }
