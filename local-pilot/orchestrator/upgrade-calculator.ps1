# Upgrade only the orchestrator's already-built pilot resources and graph.
# Run in the original PowerShell session, with all dependencies healthy.
# No npm, no Docker, no image pull, no DB reset, no worker activation.
[CmdletBinding()]
param([string]$ResumeBackup)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ($env:SDD_ORCHESTRATOR_WORKER_ENABLED -cne 'false' -or $env:SDD_LOCAL_INFRA -cne 'podman') {
        throw 'Require admitted Podman pilot with worker disabled.'
    }
    Get-Command mvn.cmd,java.exe,python.exe -ErrorAction Stop | Out-Null
    $jar = Join-Path $root 'platform\orchestrator\target\orchestrator-0.1.0-SNAPSHOT.jar'
    if (-not (Test-Path -LiteralPath $jar -PathType Leaf) -or
        -not (Test-Path -LiteralPath (Join-Path $root 'platform\workspace\dist\index.html') -PathType Leaf)) {
        throw 'Existing JAR and Workspace dist required; no automatic frontend build.'
    }
    $drive = [IO.Path]::GetPathRoot($root).Substring(0,1)
    if ((Get-PSDrive -Name $drive).Free -lt 2GB) { throw 'Less than 2 GiB free before package.' }
    $dirty = @(git status --porcelain --untracked-files=no -- platform/orchestrator platform/common platform/pom.xml)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) { throw 'Modified source files; inspect before building.' }
    $expectedJar = [regex]::Escape($jar)
    $jarPattern = '(?i)(?:^|\s)-jar\s+(?:"' + $expectedJar + '"|' + $expectedJar + ')(?=\s|$)'
    if ($ResumeBackup) {
        # Resume only from a named backup beside the exact expected JAR.
        if ($ResumeBackup -cnotmatch '^orchestrator-0[.]1[.]0-SNAPSHOT[.]jar[.]baseline1-[a-f0-9]{8}[.]bak$') {
            throw 'Invalid resume backup filename.'
        }
        $backup = Join-Path (Split-Path -Parent $jar) $ResumeBackup
        if (-not (Test-Path -LiteralPath $backup -PathType Leaf) -or
            (Get-FileHash -LiteralPath $backup -Algorithm SHA256).Hash -cne
            (Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash) {
            throw 'Previous JAR and named backup differ. Inspect before continuing.'
        }
        Write-Host ('REUSE: previous JAR backup ' + $backup)
        $listeners = @(Get-NetTCPConnection -LocalPort 8086,8186 -State Listen -ErrorAction SilentlyContinue)
        if ($listeners.Count -eq 0) {
            # Re-open the unchanged old JAR only to repeat the server-side
            # identity, empty-workspace, active-matrix and knowledge checks.
            # Do not assume that a missing listener proves a process has exited.
            foreach ($candidate in @(Get-CimInstance Win32_Process -Filter "Name='java.exe'")) {
                if ($candidate.CommandLine -match $jarPattern) {
                    $handle = Get-Process -Id $candidate.ProcessId -ErrorAction SilentlyContinue
                    if ($null -ne $handle) {
                        try {
                            if (-not $handle.HasExited) { throw 'Existing orchestrator process without listeners; inspect before restart.' }
                        } finally { $handle.Dispose() }
                    }
                }
            }
            & .\local-pilot\orchestrator\start.ps1
            $deadline = (Get-Date).AddSeconds(120)
            $ready = $false
            do {
                try {
                    $h = Invoke-RestMethod -Uri 'http://127.0.0.1:8186/actuator/health' -TimeoutSec 3
                    $ready = ($h.status -ceq 'UP')
                } catch {}
                if ($ready) { break }
                Start-Sleep -Seconds 2
            } while ((Get-Date) -lt $deadline)
            if (-not $ready) { throw 'Previous JAR readiness unconfirmed; inspect process.' }
        }
    }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-calculator.py --before-upgrade 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Pre-upgrade checks failed. Existing process was not stopped.' }

    $api = @(Get-NetTCPConnection -LocalPort 8086 -State Listen)
    $health = @(Get-NetTCPConnection -LocalPort 8186 -State Listen)
    $ids = @(($api + $health) | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($api.Count -eq 0 -or $health.Count -eq 0 -or $ids.Count -ne 1 -or $ids[0] -le 0) {
        throw 'Cannot identify one existing orchestrator process.'
    }
    $orchPid = [int]$ids[0]
    # Retain the actual process handle. Wait on this object, not a fresh PID
    # lookup (which can report a retained exited process or a reused PID).
    $handle = [System.Diagnostics.Process]::GetProcessById($orchPid)
    try {
        $null = $handle.Handle
        $process = Get-CimInstance Win32_Process -Filter "ProcessId=$orchPid"
        if ($handle.HasExited -or $process.Name -ine 'java.exe' -or
            $process.CommandLine -notmatch $jarPattern) {
            throw 'Listener identity differs from expected local orchestrator JAR.'
        }
        if (-not $ResumeBackup) {
            $backup = $jar + '.baseline1-' + [guid]::NewGuid().ToString('N').Substring(0,8) + '.bak'
            Copy-Item -LiteralPath $jar -Destination $backup
            Write-Host ('Previous JAR backup: ' + $backup)
        }
        # The workspace is empty and worker is off. Kill only the verified
        # Java process; Windows termination is not graceful JVM shutdown.
        if (-not $handle.HasExited) {
            try { $handle.Kill() } catch {
                if (-not $handle.HasExited) { throw }
            }
        }
        if (-not $handle.WaitForExit(30000) -or -not $handle.HasExited) {
            throw 'Old orchestrator termination not confirmed.'
        }
        Write-Host 'PASS: verified old Java process exited'
    } finally { $handle.Dispose() }
    $deadline = (Get-Date).AddSeconds(30)
    do {
        $listeners = @(Get-NetTCPConnection -LocalPort 8086,8186 -State Listen -ErrorAction SilentlyContinue)
        if ($listeners.Count -eq 0) { break }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    if ($listeners.Count -ne 0) { throw 'Orchestrator ports still occupied; do not build/start blindly.' }
    Write-Host 'PASS: both Orchestrator listener ports released'
    cmd.exe /d /c 'mvn.cmd -o -f platform/pom.xml -pl orchestrator -am -Pworkspace-ui package 2>&1'
    if ($LASTEXITCODE -ne 0) {
        Copy-Item -LiteralPath $backup -Destination $jar -Force
        throw 'Offline Maven package failed. Previous JAR restored; orchestrator stopped for diagnosis.'
    }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-calculator.py --jar-only 2>&1'
    if ($LASTEXITCODE -ne 0) {
        Copy-Item -LiteralPath $backup -Destination $jar -Force
        throw 'New resource validation failed. Previous JAR restored; orchestrator stopped for diagnosis.'
    }
    & .\local-pilot\orchestrator\start.ps1
    $deadline = (Get-Date).AddSeconds(120)
    do {
        $ready = $false
        try {
            $healthStatus = Invoke-RestMethod -Uri 'http://127.0.0.1:8186/actuator/health' -TimeoutSec 3
            $ready = ($healthStatus.status -ceq 'UP')
        } catch {}
        if ($ready) { break }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    if (-not $ready) { throw 'New orchestrator readiness unconfirmed. Keep backup and inspect process.' }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-calculator.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'New orchestrator role/knowledge checks failed; worker remains disabled.' }
    cmd.exe /d /c 'python.exe -B local-pilot/orchestrator/check-approvals.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Approval readback failed; worker remains disabled.' }
    Write-Host 'PASS: Calculator passport upgrade; previous JAR retained; no inference requested.'
} finally { Pop-Location }
