# Explicit opt-in for one synthetic calculator pilot. Run only on the admitted
# isolated Windows account; no real/corporate data and no concurrent story creation.
# The current Java worker polls all READY runs in demo, not a per-run allowlist.
[CmdletBinding()]
param([switch]$ConfirmSyntheticCloudPilot)
$ErrorActionPreference = 'Stop'
if (-not $ConfirmSyntheticCloudPilot) {
    throw 'Explicit confirmation required: -ConfirmSyntheticCloudPilot (real cloud inference, synthetic isolated pilot only).'
}
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ($env:SDD_ORCHESTRATOR_WORKER_ENABLED -cne 'false' -or $env:SDD_LOCAL_INFRA -cne 'podman') {
        throw 'Require existing disabled-worker Podman pilot.'
    }
    # Reuse the already accepted startup checks. No inference is requested here.
    & .\local-pilot\start-local.ps1
    $jar = Join-Path $root 'platform\orchestrator\target\orchestrator-0.1.0-SNAPSHOT.jar'
    $identityFile = Join-Path $root 'infrastructure\workspace\identities.example.yml'
    if ($env:SDD_ORCHESTRATOR_JDBC_URL -cne 'jdbc:postgresql://127.0.0.1:55432/sdd_orchestrator_test?currentSchema=flowable' -or
        $env:SDD_ORCHESTRATOR_DB_USER -cne 'orchestration_app') { throw 'Unexpected runtime database environment.' }
    $db = @{}
    foreach ($line in (Get-Content -LiteralPath 'local-pilot\database\.env.orchestrator')) {
        if ($line -cnotmatch '^(SDD_ORCHESTRATOR_DB_PASSWORD|SDD_FLOWABLE_BOOTSTRAP_DB_PASSWORD)=([a-f0-9]{64})$' -or
            $db.ContainsKey($Matches[1])) { throw 'Invalid original database credential file.' }
        $db[$Matches[1]] = $Matches[2]
    }
    if ($db.Count -ne 2 -or $env:SDD_ORCHESTRATOR_DB_PASSWORD -cne $db['SDD_ORCHESTRATOR_DB_PASSWORD']) {
        throw 'Runtime DB credential differs from original local credential.'
    }
    $db = $null
    if ($env:SDD_VALIDATION_POLICY_SHA256 -cne 'ac201b2fc5f75269bebdb6a66ce9d9650a9876fd1f01cea04615c4fbe0197de4') {
        throw 'Unexpected validation policy.'
    }
    # Disallow additional Spring overrides that could change the worker, ports, DB, or identities.
    $overrides = @(Get-ChildItem Env: | Where-Object {
        $_.Name -match '^(SPRING_|ORCHESTRATOR_|PILOT_|SERVER_|MANAGEMENT_|FLOWABLE_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)'
    })
    if ($overrides.Count) { throw 'Unexpected configuration overrides; inspect variable names locally before proceeding.' }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-approvals.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Approval preflight failed.' }
    # First start checks the empty workspace and all active knowledge.
    # If a prior attempt staged but never executed the story, verify it without creating a duplicate.
    $headers = @{ Authorization = 'Bearer ' + $env:SDD_ORCHESTRATOR_OPERATE_TOKEN }
    $page = Invoke-RestMethod -Uri 'http://127.0.0.1:8086/v1/workspace/runs?status=ALL&offset=0' -Headers $headers -TimeoutSec 10
    if (@($page.rows).Count -eq 0) {
        cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-calculator.py 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Calculator preflight failed.' }
    }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/calculator-run.py stage 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Story staging unconfirmed; inspect existing history before retry.' }

    $api = @(Get-NetTCPConnection -LocalPort 8086 -State Listen)
    $health = @(Get-NetTCPConnection -LocalPort 8186 -State Listen)
    $ids = @(($api + $health) | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($api.Count -eq 0 -or $health.Count -eq 0 -or $ids.Count -ne 1 -or $ids[0] -le 0) {
        throw 'Cannot identify one existing orchestrator process.'
    }
    $orchPid = [int]$ids[0]
    $escaped = [regex]::Escape($jar)
    $jarPattern = '(?i)(?:^|\s)-jar\s+(?:"' + $escaped + '"|' + $escaped + ')(?=\s|$)'
    $handle = [System.Diagnostics.Process]::GetProcessById($orchPid)
    try {
        $null = $handle.Handle
        $process = Get-CimInstance Win32_Process -Filter "ProcessId=$orchPid"
        if ($handle.HasExited -or $process.Name -ine 'java.exe' -or $process.CommandLine -notmatch $jarPattern) {
            throw 'Unexpected orchestrator process identity.'
        }
        cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/calculator-run.py verify-staged 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Staged run changed; worker remains disabled.' }
        # The only story has not been executed. Terminate only the verified Java
        # process, never an unknown PID. This is not a graceful JVM shutdown.
        if (-not $handle.HasExited) { $handle.Kill() }
        if (-not $handle.WaitForExit(30000) -or -not $handle.HasExited) {
            throw 'Existing Java process termination not confirmed.'
        }
    } finally { $handle.Dispose() }
    $deadline = (Get-Date).AddSeconds(30)
    do {
        $listeners = @(Get-NetTCPConnection -LocalPort 8086,8186 -State Listen -ErrorAction SilentlyContinue)
        if ($listeners.Count -eq 0) { break }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    if ($listeners.Count -ne 0) { throw 'Orchestrator ports still occupied.' }

    # Same accepted JAR and runtime identity configuration. The opt-in is
    # limited to this child process; normal start-local.ps1 remains disabled.
    $uri = ([Uri]$identityFile).AbsoluteUri
    $javaArgs = @('-Xms128m','-Xmx768m','-jar',('"' + $jar + '"'),('--spring.config.additional-location=' + $uri))
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED = 'true'
    try {
        $child = Start-Process -FilePath (Get-Command java.exe).Source -ArgumentList $javaArgs -WorkingDirectory $root -PassThru
    } finally { $env:SDD_ORCHESTRATOR_WORKER_ENABLED = 'false' }
    Write-Host ('Pilot Orchestrator PID: ' + $child.Id)
    $deadline = (Get-Date).AddSeconds(120)
    $ready = $false
    do {
        try {
            $h = Invoke-RestMethod 'http://127.0.0.1:8186/actuator/health' -TimeoutSec 3
            $me = Invoke-RestMethod 'http://127.0.0.1:8086/v1/workspace/me' -Headers $headers -TimeoutSec 3
            $ready = ($h.status -ceq 'UP' -and $me.id -ceq 'operator' -and $me.scope -ceq 'demo' -and $me.workerEnabled -eq $true)
        } catch {}
        if ($ready) { break }
        if ($child.HasExited) { throw 'New Orchestrator exited; inspect before restart.' }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    if (-not $ready) { throw 'Worker startup unconfirmed; do not retry blindly; inspect PID and history.' }
    Write-Host 'PASS: Worker enabled for synthetic pilot. Real inference may already be running.'
    Write-Host 'Do not create other stories or approve a gate during initial observation.'
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/calculator-run.py status 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Observation failed; inspect current run, no automatic retry.' }
} finally { Pop-Location }
