# Helpers for deploy-bpmn-pilot.ps1 -RefreshStack. Windows PowerShell 5.1.
. (Join-Path $PSScriptRoot '..\pilot-helpers.ps1')

function Read-PilotManifest([string]$Path) {
    $data = [IO.File]::ReadAllText($Path,[Text.Encoding]::UTF8) | ConvertFrom-Json
    if ($data.scope -cne 'demo' -or $data.service -cne 'calculator' -or
        $data.sourceCommit -cnotmatch '^[a-f0-9]{40}$' -or
        $data.teamId -cne $data.kaneo.teamId -or $data.projectId -cne $data.kaneo.projectId) {
        throw 'Expected an existing synthetic calculator product manifest.'
    }
    foreach ($role in @('analyst','architect','lead','developer','qa','sdet','devops','operations')) {
        if ($data.modelPins.$role.profile -cne 'reasoning') {throw "Unexpected model profile for $role. No automatic remapping."}
    }
    return $data
}

function New-RefreshManifest($Data,[string]$Commit,$Model) {
    if ($Commit -cnotmatch '^[a-f0-9]{40}$' -or $Model.id -cne 'reasoning' -or $Model.capability -cne 'CHAT' -or
        $Model.sha256 -cnotmatch '^[a-f0-9]{64}$' -or -not $Model.revision -or
        [int]$Model.maxOutputTokens -lt 8192 -or [int]$Model.maxInputBytes -lt 240000) {
        throw 'Cannot confirm extended model limits and profile.'
    }
    $Data.sourceCommit=$Commit
    $Data.maxOutputTokens=8192
    foreach ($role in @('analyst','architect','lead','developer','qa','sdet','devops','operations')) {
        $Data.modelPins.$role.revision=$Model.revision
        $Data.modelPins.$role.sha256=$Model.sha256
    }
    return $Data
}

function Assert-RefreshIdle {
    # Allow HTTP keep-alive sockets from the last read-only checks to expire.
    $deadline=(Get-Date).AddSeconds(35)
    while (Get-NetTCPConnection -LocalPort 8088,8090 -State Established -ErrorAction SilentlyContinue) {
        if ((Get-Date) -ge $deadline) {throw 'Model connections still active. Wait for clients to become idle.'}
        Start-Sleep -Seconds 1
    }
    # Merge stderr before Windows PowerShell 5.1 can turn the guard's diagnostic into NativeCommandError.
    cmd.exe /d /c 'python.exe -B local-pilot\bpmn\check-idle.py 2>&1'
    if ($LASTEXITCODE -ne 0) {throw 'Cannot confirm an idle BPMN runtime.'}
}

function Get-PilotListener([int[]]$Ports,[string]$Name,[string[]]$Patterns) {
    $listeners=@(Get-NetTCPConnection -State Listen -LocalPort $Ports -ErrorAction SilentlyContinue)
    if (!$listeners.Count) {
        foreach ($port in $Ports) {if (Test-Port $port) {throw "Cannot identify listener on $port."}}
        return
    }
    $ids=@($listeners | Select-Object -ExpandProperty OwningProcess -Unique)
    if ($ids.Count -ne 1 -or $ids[0] -le 0 -or @($listeners.LocalPort | Sort-Object -Unique).Count -ne $Ports.Count) {
        throw "Ambiguous or partial listener for $Name."
    }
    $handle=[Diagnostics.Process]::GetProcessById($ids[0])
    try {
        $null=$handle.Handle
        $row=Get-CimInstance Win32_Process -Filter ("ProcessId="+$handle.Id)
        if ($handle.HasExited -or $row.Name -ine $Name) {throw "Unexpected process on $Ports."}
        foreach ($pattern in $Patterns) {
            if (!$row.CommandLine -or $row.CommandLine -notmatch $pattern) {throw "Unexpected command on $Ports. No shutdown."}
        }
        return $handle
    } catch { $handle.Dispose();throw }
}

function Wait-AdapterIdle($Adapter, [int]$TimeoutSeconds=150) {
    # Allow the 120s Codex call and process cleanup to finish before probing.
    $timer=[Diagnostics.Stopwatch]::StartNew()
    $previous=''
    do {
        if ($Adapter.HasExited) {throw 'Adapter exited during refresh. Check port 8090.'}
        $children=@(Get-CimInstance Win32_Process -Filter ("ParentProcessId="+$Adapter.Id) -ErrorAction Stop |
            Where-Object {
                # A Windows console host can live for the entire adapter lifetime.
                # Missing or unverified executable paths must still block shutdown.
                !($_.Name -ieq 'conhost.exe' -and $env:SystemRoot -and
                  $_.ExecutablePath -ieq ($env:SystemRoot+'\System32\conhost.exe'))
            })
        if (!$children.Count) {return}
        $details=($children | ForEach-Object {"$($_.Name) (PID $($_.ProcessId))"}) -join ', '
        if ($timer.Elapsed.TotalSeconds -ge $TimeoutSeconds) {
            throw "Adapter PID $($Adapter.Id) still busy after $TimeoutSeconds seconds: $details. No child was stopped."
        }
        if ($previous -ne $details) {
            Write-Host "Waiting up to $TimeoutSeconds seconds for adapter PID $($Adapter.Id): $details"
            $previous=$details
        }
        Start-Sleep -Seconds 2
    } while ($true)
}

function Assert-AdapterIdentity {
    $probe=Request-Local 'http://127.0.0.1:8090/v1/chat/completions' 'POST' $env:SDD_CODEX_ADAPTER_TOKEN '{}'
    if ($probe.Code -ne 400 -or $probe.Json.code -cne 'unsupported-profile') {throw 'Adapter identity check failed.'}
}

function Initialize-PilotRefresh([string]$Root,[string]$Path) {
    if ($Path.StartsWith($Root.TrimEnd('\')+'\',[StringComparison]::OrdinalIgnoreCase)) {throw 'Use the existing external product manifest outside Git.'}
    $data=Read-PilotManifest $Path
    Assert-BpmnProductTarget $data $data.teamId
    if ($data.snapshotUpgradeFrom -or $data.admissionPolicySha256 -ceq 'e3ee33656359390ed661b561f6bef0f7c1c91985f17db56a3f08b8e8df8acb18') {
        . (Join-Path $PSScriptRoot 'snapshot-transport.ps1')
        $null=Assert-SnapshotTarget $Root
        Write-Host 'PASS: admitted Codex adapter, gateway and protocol files.'
    }
    $secretFile=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\session.dpapi'
    $names=@('SDD_CODEX_ADAPTER_TOKEN','SDD_GATEWAY_CHAT_TOKEN','SDD_GATEWAY_EMBED_TOKEN','SDD_KNOWLEDGE_READ_TOKEN',
        'SDD_ARTIFACT_VALIDATE_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_TOOL_EXEC_TOKEN')
    if (@($names | Where-Object {![Environment]::GetEnvironmentVariable($_,'Process')}).Count) {Read-Session $names}
    foreach ($name in $names) {Require-Token $name}
    $policy=(& python.exe -B .\local-pilot\orchestrator\policy-hash.py).Trim()
    if ($LASTEXITCODE -ne 0 -or $policy -cnotmatch '^[a-f0-9]{64}$' -or $policy -cne $data.admissionPolicySha256 -or
        ($env:SDD_VALIDATION_POLICY_SHA256 -and $env:SDD_VALIDATION_POLICY_SHA256 -cne $policy)) {
        throw 'Validator policy changed. Verify the validator independently before updating.'
    }
    $env:SDD_VALIDATION_POLICY_SHA256=$policy
    $services=[ordered]@{'Knowledge Service'=8087;'Tool Gateway'=8089;'Sandbox'=8093;'Kaneo'=8095;'PostgreSQL'=55432}
    $offline=@(foreach($entry in $services.GetEnumerator()){
        if(!(Test-Port $entry.Value)){"$($entry.Key) ($($entry.Value))"}
    })
    if($offline.Count){throw "Offline: $($offline -join ', '). Retry restart-bpmn-pilot.ps1 with -ResumeDependencies. No services stopped."}
    if (!(Test-Health 8187 '/actuator/health' 'UP') -or
        !(Test-ExecutionAuth 8089 '/v1/tools/validate' $env:SDD_ARTIFACT_VALIDATE_TOKEN) -or
        !(Test-ExecutionAuth 8089 '/v1/tools/execute' $env:SDD_TOOL_EXEC_TOKEN)) {throw 'Knowledge / tool service preflight failed.'}
    if ($data.admissionPolicySha256 -ceq 'e3ee33656359390ed661b561f6bef0f7c1c91985f17db56a3f08b8e8df8acb18') {
        & python.exe -B (Join-Path $Root 'local-pilot/codex-adapter/direct.py') binding --manifest $Path
        if ($LASTEXITCODE -ne 0) {throw 'Restore the pinned pilot model and checkout settings. No services stopped.'}
    }
    if ($env:SDD_CODEX_MODEL -cmatch '^direct-[a-f0-9]{64}$') {
        cmd.exe /d /c 'python.exe -B local-pilot/codex-adapter/direct.py check 2>&1'
        if ($LASTEXITCODE -ne 0) {throw 'Direct backend unavailable or pin mismatch. No services stopped.'}
    } else {
        $version=& codex.cmd --version
        if ($LASTEXITCODE -ne 0 -or "$version".Trim() -cne 'codex-cli 0.170.0') {throw 'Adapter requires the admitted Codex CLI 0.170.0.'}
        # Both login status and unittest write success messages to stderr.
        # Merge streams inside cmd before Windows PowerShell 5.1 applies Stop.
        cmd.exe /d /c 'codex.cmd login status 2>&1'
        if ($LASTEXITCODE -ne 0) {throw "Codex login status failed (exit $LASTEXITCODE). Check codex.cmd login status."}
    }
    cmd.exe /d /c 'python.exe -B -m unittest discover -s local-pilot/codex-adapter -p test_*.py 2>&1'
    if ($LASTEXITCODE -ne 0) {throw 'Adapter tests failed.'}
}

function Restart-PilotComponents([string]$Root,[string]$Stage,[string]$Path,[string]$Commit,[string]$OriginalHash) {
    # PowerShell returns every success-stream record. Keep all service and
    # preflight messages on the console, returning just the candidate path.
    $tempPath=$Path+'.'+[guid]::NewGuid().ToString('N')+'.tmp'
    Invoke-PilotCutover $Root $Stage $Path $Commit $OriginalHash $tempPath | Out-Host
    if (!(Test-Path -LiteralPath $tempPath -PathType Leaf)) {throw 'Candidate manifest missing after restart.'}
    return $tempPath
}

function Invoke-PilotCutover([string]$Root,[string]$Stage,[string]$Path,[string]$Commit,[string]$OriginalHash,[string]$TempPath) {
    $gatewayJar=Join-Path $Root 'platform\model-gateway\target\model-gateway-0.1.0-SNAPSHOT.jar'
    $runtimeJar=Join-Path $Root 'platform\orchestrator\target-bpmn\orchestrator-0.1.0-SNAPSHOT.jar'
    $gatewaySource=Join-Path $Root "platform\model-gateway\$Stage\model-gateway-0.1.0-SNAPSHOT.jar"
    $runtimeSource=Join-Path $Root "platform\orchestrator\$Stage\orchestrator-0.1.0-SNAPSHOT.jar"
    foreach ($file in @($gatewaySource,$runtimeSource)) {if (!(Test-Path -LiteralPath $file -PathType Leaf)) {throw "Missing staged JAR: $file"}}
    $cfg=([Uri](Join-Path $Root 'local-pilot\codex-adapter\gateway.yml')).AbsoluteUri
    $gateway=$null
    $adapter=$null
    try {
        $gateway=Get-PilotListener @(8088,8188) 'java.exe' @([regex]::Escape($gatewayJar),[regex]::Escape($cfg))
        $adapter=Get-PilotListener @(8090) 'python.exe' @('(?i)(?:^|[\s"\\/])local-pilot[\\/]codex-adapter[\\/]adapter\.py"?(?:\s|$)')
        if ($adapter) {
            Wait-AdapterIdle $adapter
            Assert-AdapterIdentity
        }
        if ($gateway) {
            $catalog=Request-Local 'http://127.0.0.1:8088/v1/models' 'GET' $env:SDD_GATEWAY_CHAT_TOKEN
            if ($catalog.Code -ne 200) {throw 'Gateway identity check failed.'}
        }
        if ((Get-FileHash -LiteralPath $Path).Hash -cne $OriginalHash -or (git rev-parse HEAD).Trim() -cne $Commit) {throw 'Input changed during build.'}
        Assert-RefreshIdle
        if ($adapter) {Wait-AdapterIdle $adapter -TimeoutSeconds 0}
        & (Join-Path $PSScriptRoot 'stop-bpmn-pilot.ps1') -ConfirmStop
        Assert-RefreshIdle
        if ($adapter) {Wait-AdapterIdle $adapter -TimeoutSeconds 0}
        foreach ($service in @($gateway,$adapter)) {
            if ($null -eq $service) {continue}
            if (!$service.HasExited) {$service.Kill()}
            if (!$service.WaitForExit(30000)) {throw 'Service did not stop.'}
        }
    } finally {
        if ($gateway) {$gateway.Dispose()}
        if ($adapter) {$adapter.Dispose()}
    }
    New-Item -ItemType Directory -Force -Path (Split-Path $runtimeJar),(Split-Path $gatewayJar) | Out-Null
    Copy-Item -LiteralPath $gatewaySource -Destination $gatewayJar -Force
    Copy-Item -LiteralPath $runtimeSource -Destination $runtimeJar -Force
    Start-PilotAdapter $Root
    Wait-Until 'Codex Adapter' {Test-Unauth 8090 '/v1/chat/completions'}
    Assert-AdapterIdentity
    & (Join-Path $Root 'local-pilot\codex-adapter\start-gateway.ps1')
    Wait-Until 'Model Gateway' {Test-Health 8188 '/actuator/health' 'UP'}
    $catalog=Request-Local 'http://127.0.0.1:8088/v1/models' 'GET' $env:SDD_GATEWAY_CHAT_TOKEN
    $actual=@($catalog.Json.data | Where-Object {$_.id -ceq 'reasoning'})
    if ($catalog.Code -ne 200 -or $actual.Count -ne 1 -or $actual[0].sha256 -cne $env:SDD_CODEX_PROFILE_SHA256 -or
        $actual[0].revision -cne $env:SDD_CODEX_PROFILE_REVISION) {throw 'Live gateway fingerprint mismatch.'}
    $candidate=New-RefreshManifest (Read-PilotManifest $Path) $Commit $actual[0]
    [IO.File]::WriteAllText($tempPath,($candidate | ConvertTo-Json -Depth 40),[Text.UTF8Encoding]::new($true))
}

function Save-VerifiedManifest([string]$Path,[string]$Candidate,[string]$OriginalHash) {
    if ((Get-FileHash -LiteralPath $Path).Hash -cne $OriginalHash) {throw 'Original manifest changed. No overwrite.'}
    $backup=$Path+'.'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff')+'.bak'
    [IO.File]::Replace($Candidate,$Path,$backup)
    return $backup
}
