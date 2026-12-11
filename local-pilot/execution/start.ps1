# Local synthetic pilot only. Run from the existing PowerShell token session.
param([string]$AdmissionManifest='')
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$archive = Join-Path ([IO.Path]::GetTempPath()) ('sdd-http-' + [guid]::NewGuid().ToString('N') + '.tar')
try {
    if ($env:SDD_ORCHESTRATOR_WORKER_ENABLED -ne 'false') { throw 'Worker must remain disabled.' }
    $policy = (& python.exe .\local-pilot\orchestrator\policy-hash.py).Trim()
    if($LASTEXITCODE -ne 0 -or $policy -cnotmatch '^[a-f0-9]{64}
    $env:SDD_VALIDATION_POLICY_SHA256 = $policy
    $names = @('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
    $tokens = @{}
    foreach ($name in $names) {
        $value = [Environment]::GetEnvironmentVariable($name,'Process')
        if ($value -cnotmatch '^[!-~]{32,1024}$') { throw ('Missing or invalid token: ' + $name) }
        $tokens[$name] = $value
    }
    if (@($tokens.Values | Sort-Object -CaseSensitive -Unique).Count -ne 4) { throw 'Distinct service credentials required.' }
    if (Get-NetTCPConnection -LocalPort 8089,8093 -State Listen -ErrorAction SilentlyContinue) { throw 'Windows execution port already occupied.' }
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify source revision.' }
    git archive --format=tar "--output=$archive" $sha platform/execution local-pilot/execution/launch.py
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    $suffix = $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $dirs = @{}
    foreach ($user in @('sddpilot','sddgateway')) {
        $dest = "/home/$user/sdd-http-$suffix"
        $dirs[$user] = $dest
        & wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec /usr/bin/mkdir -m 700 $dest
        if ($LASTEXITCODE -ne 0) { throw ('Cannot create source directory for ' + $user) }
        $cmd = "wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
        cmd.exe /d /c $cmd
        if ($LASTEXITCODE -ne 0) { throw ('Source transfer failed for ' + $user) }
    }
    $gatewayDir = $dirs['sddgateway'] + '/platform/execution'
    # unittest writes ordinary progress to stderr; Windows PowerShell 5.1
    # treats native stderr as an error under Stop. Merge streams in cmd.exe,
    # then enforce the actual native exit code without weakening error handling.
    $testCmd = "wsl.exe -d Ubuntu-24.04 -u sddgateway --cd $gatewayDir --exec /usr/bin/python3 -B -m unittest -v test_execution 2>&1"
    cmd.exe /d /c $testCmd
    if ($LASTEXITCODE -ne 0) { throw 'Execution unit tests failed.' }
    foreach ($role in @('sandbox','gateway')) {
        $user = if ($role -eq 'sandbox') { 'sddpilot' } else { 'sddgateway' }
        $payload = if ($role -eq 'sandbox') { @{SDD_SANDBOX_TOKEN=$tokens['SDD_SANDBOX_TOKEN']} } else { $tokens }
        if($admission){$payload=@{credentials=$payload;admission=$admission}}
        $dest = $dirs[$user]
        $payload | ConvertTo-Json -Compress -Depth 8 | & wsl.exe -d Ubuntu-24.04 -u $user --cd $dest --exec /usr/bin/python3 -B local-pilot/execution/launch.py $role
        if ($LASTEXITCODE -ne 0) { throw ($role + ' launch unconfirmed; inspect existing processes before retry.') }
    }
    Write-Host ('Source revision: ' + $sha)
    Write-Host 'HTTP service readiness confirmed inside WSL. Run smoke-http.py from Windows next. Worker remains disabled.'
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
){throw 'Cannot determine committed policy.'}
    $admission=$null
    if($AdmissionManifest){
        $admission=Get-Content -LiteralPath $AdmissionManifest -Raw|ConvertFrom-Json
        $head=(git rev-parse HEAD).Trim()
        if($LASTEXITCODE -ne 0 -or $admission.sourceCommit -cne $head -or $admission.policySha256 -cne $policy -or
           $admission.javaImageId -cnotmatch '^sha256:[a-f0-9]{64}
    $env:SDD_VALIDATION_POLICY_SHA256 = $policy
    $names = @('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
    $tokens = @{}
    foreach ($name in $names) {
        $value = [Environment]::GetEnvironmentVariable($name,'Process')
        if ($value -cnotmatch '^[!-~]{32,1024}$') { throw ('Missing or invalid token: ' + $name) }
        $tokens[$name] = $value
    }
    if (@($tokens.Values | Sort-Object -CaseSensitive -Unique).Count -ne 4) { throw 'Distinct service credentials required.' }
    if (Get-NetTCPConnection -LocalPort 8089,8093 -State Listen -ErrorAction SilentlyContinue) { throw 'Windows execution port already occupied.' }
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify source revision.' }
    git archive --format=tar "--output=$archive" $sha platform/execution local-pilot/execution/launch.py
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    $suffix = $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $dirs = @{}
    foreach ($user in @('sddpilot','sddgateway')) {
        $dest = "/home/$user/sdd-http-$suffix"
        $dirs[$user] = $dest
        & wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec /usr/bin/mkdir -m 700 $dest
        if ($LASTEXITCODE -ne 0) { throw ('Cannot create source directory for ' + $user) }
        $cmd = "wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
        cmd.exe /d /c $cmd
        if ($LASTEXITCODE -ne 0) { throw ('Source transfer failed for ' + $user) }
    }
    $gatewayDir = $dirs['sddgateway'] + '/platform/execution'
    # unittest writes ordinary progress to stderr; Windows PowerShell 5.1
    # treats native stderr as an error under Stop. Merge streams in cmd.exe,
    # then enforce the actual native exit code without weakening error handling.
    $testCmd = "wsl.exe -d Ubuntu-24.04 -u sddgateway --cd $gatewayDir --exec /usr/bin/python3 -B -m unittest -v test_execution 2>&1"
    cmd.exe /d /c $testCmd
    if ($LASTEXITCODE -ne 0) { throw 'Execution unit tests failed.' }
    foreach ($role in @('sandbox','gateway')) {
        $user = if ($role -eq 'sandbox') { 'sddpilot' } else { 'sddgateway' }
        $payload = if ($role -eq 'sandbox') { @{SDD_SANDBOX_TOKEN=$tokens['SDD_SANDBOX_TOKEN']} } else { $tokens }
        $dest = $dirs[$user]
        $payload | ConvertTo-Json -Compress | & wsl.exe -d Ubuntu-24.04 -u $user --cd $dest --exec /usr/bin/python3 -B local-pilot/execution/launch.py $role
        if ($LASTEXITCODE -ne 0) { throw ($role + ' launch unconfirmed; inspect existing processes before retry.') }
    }
    Write-Host ('Source revision: ' + $sha)
    Write-Host 'HTTP service readiness confirmed inside WSL. Run smoke-http.py from Windows next. Worker remains disabled.'
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
 -or
           $admission.validationImageId -cnotmatch '^sha256:[a-f0-9]{64}
    $env:SDD_VALIDATION_POLICY_SHA256 = $policy
    $names = @('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
    $tokens = @{}
    foreach ($name in $names) {
        $value = [Environment]::GetEnvironmentVariable($name,'Process')
        if ($value -cnotmatch '^[!-~]{32,1024}$') { throw ('Missing or invalid token: ' + $name) }
        $tokens[$name] = $value
    }
    if (@($tokens.Values | Sort-Object -CaseSensitive -Unique).Count -ne 4) { throw 'Distinct service credentials required.' }
    if (Get-NetTCPConnection -LocalPort 8089,8093 -State Listen -ErrorAction SilentlyContinue) { throw 'Windows execution port already occupied.' }
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify source revision.' }
    git archive --format=tar "--output=$archive" $sha platform/execution local-pilot/execution/launch.py
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    $suffix = $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $dirs = @{}
    foreach ($user in @('sddpilot','sddgateway')) {
        $dest = "/home/$user/sdd-http-$suffix"
        $dirs[$user] = $dest
        & wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec /usr/bin/mkdir -m 700 $dest
        if ($LASTEXITCODE -ne 0) { throw ('Cannot create source directory for ' + $user) }
        $cmd = "wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
        cmd.exe /d /c $cmd
        if ($LASTEXITCODE -ne 0) { throw ('Source transfer failed for ' + $user) }
    }
    $gatewayDir = $dirs['sddgateway'] + '/platform/execution'
    # unittest writes ordinary progress to stderr; Windows PowerShell 5.1
    # treats native stderr as an error under Stop. Merge streams in cmd.exe,
    # then enforce the actual native exit code without weakening error handling.
    $testCmd = "wsl.exe -d Ubuntu-24.04 -u sddgateway --cd $gatewayDir --exec /usr/bin/python3 -B -m unittest -v test_execution 2>&1"
    cmd.exe /d /c $testCmd
    if ($LASTEXITCODE -ne 0) { throw 'Execution unit tests failed.' }
    foreach ($role in @('sandbox','gateway')) {
        $user = if ($role -eq 'sandbox') { 'sddpilot' } else { 'sddgateway' }
        $payload = if ($role -eq 'sandbox') { @{SDD_SANDBOX_TOKEN=$tokens['SDD_SANDBOX_TOKEN']} } else { $tokens }
        $dest = $dirs[$user]
        $payload | ConvertTo-Json -Compress | & wsl.exe -d Ubuntu-24.04 -u $user --cd $dest --exec /usr/bin/python3 -B local-pilot/execution/launch.py $role
        if ($LASTEXITCODE -ne 0) { throw ($role + ' launch unconfirmed; inspect existing processes before retry.') }
    }
    Write-Host ('Source revision: ' + $sha)
    Write-Host 'HTTP service readiness confirmed inside WSL. Run smoke-http.py from Windows next. Worker remains disabled.'
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
 -or $admission.javaImageId -ceq $admission.validationImageId){
            throw 'Admission manifest does not match exact candidate source and policy.'
        }
    }elseif($policy -cne '650aff32a017da8ef12c38614799bf4e9a97ebe8e2d688c2c9a0bb67966563bd'){throw 'New policy requires an explicit verified admission manifest.'}
    $env:SDD_VALIDATION_POLICY_SHA256 = $policy
    $names = @('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
    $tokens = @{}
    foreach ($name in $names) {
        $value = [Environment]::GetEnvironmentVariable($name,'Process')
        if ($value -cnotmatch '^[!-~]{32,1024}$') { throw ('Missing or invalid token: ' + $name) }
        $tokens[$name] = $value
    }
    if (@($tokens.Values | Sort-Object -CaseSensitive -Unique).Count -ne 4) { throw 'Distinct service credentials required.' }
    if (Get-NetTCPConnection -LocalPort 8089,8093 -State Listen -ErrorAction SilentlyContinue) { throw 'Windows execution port already occupied.' }
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify source revision.' }
    git archive --format=tar "--output=$archive" $sha platform/execution local-pilot/execution/launch.py
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    $suffix = $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $dirs = @{}
    foreach ($user in @('sddpilot','sddgateway')) {
        $dest = "/home/$user/sdd-http-$suffix"
        $dirs[$user] = $dest
        & wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec /usr/bin/mkdir -m 700 $dest
        if ($LASTEXITCODE -ne 0) { throw ('Cannot create source directory for ' + $user) }
        $cmd = "wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
        cmd.exe /d /c $cmd
        if ($LASTEXITCODE -ne 0) { throw ('Source transfer failed for ' + $user) }
    }
    $gatewayDir = $dirs['sddgateway'] + '/platform/execution'
    # unittest writes ordinary progress to stderr; Windows PowerShell 5.1
    # treats native stderr as an error under Stop. Merge streams in cmd.exe,
    # then enforce the actual native exit code without weakening error handling.
    $testCmd = "wsl.exe -d Ubuntu-24.04 -u sddgateway --cd $gatewayDir --exec /usr/bin/python3 -B -m unittest -v test_execution 2>&1"
    cmd.exe /d /c $testCmd
    if ($LASTEXITCODE -ne 0) { throw 'Execution unit tests failed.' }
    foreach ($role in @('sandbox','gateway')) {
        $user = if ($role -eq 'sandbox') { 'sddpilot' } else { 'sddgateway' }
        $payload = if ($role -eq 'sandbox') { @{SDD_SANDBOX_TOKEN=$tokens['SDD_SANDBOX_TOKEN']} } else { $tokens }
        $dest = $dirs[$user]
        $payload | ConvertTo-Json -Compress | & wsl.exe -d Ubuntu-24.04 -u $user --cd $dest --exec /usr/bin/python3 -B local-pilot/execution/launch.py $role
        if ($LASTEXITCODE -ne 0) { throw ($role + ' launch unconfirmed; inspect existing processes before retry.') }
    }
    Write-Host ('Source revision: ' + $sha)
    Write-Host 'HTTP service readiness confirmed inside WSL. Run smoke-http.py from Windows next. Worker remains disabled.'
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
