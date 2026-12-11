# Transfer only committed public source into the isolated Linux filesystem.
# Do not remount Windows disks or copy .env, Maven settings, or credentials.
param([switch]$ReuseBase,[string]$AdmissionManifest='',[string]$JavaImageId='')
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$archive = Join-Path ([IO.Path]::GetTempPath()) ('sdd-source-' + [guid]::NewGuid().ToString('N') + '.tar')
try {
    if($AdmissionManifest -and ($JavaImageId -cnotmatch '^sha256:[a-f0-9]{64}
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify Git revision.' }
    $dest = '/home/sddpilot/sdd-src-' + $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    git archive --format=tar "--output=$archive" $sha platform/execution platform/artifact-validation local-pilot/sandbox schemas standards/validation examples/US-DEMO-001/typed
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec mkdir -p $dest 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create Linux source directory.' }
    # cmd redirection preserves binary tar bytes (Windows PowerShell pipelines do not).
    $cmd = "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
    cmd.exe /d /c $cmd
    if ($LASTEXITCODE -ne 0) { throw 'Source transfer failed.' }
    $env:SDD_PILOT_LINUX_SOURCE = $dest
    Write-Host "Source revision: $sha"
    Write-Host "Linux source: $dest"
    # Git for Windows can export CRLF when core.autocrlf is enabled. Validate Linux source first.
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec python3 local-pilot/sandbox/prepare-source.py build-validation.sh 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Linux shell source preparation failed.' }
    $buildOption = if ($ReuseBase) { "--reuse-base" } else { "" }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec bash local-pilot/sandbox/build-validation.sh $buildOption 2>&1" | Tee-Object -Variable buildOutput
    if ($LASTEXITCODE -ne 0) { throw 'Artifact Validation build or smoke failed; do not activate agents.' }
    if($AdmissionManifest){
        $images=@($buildOutput|Where-Object {$_ -cmatch '^SDD_ARTIFACT_VALIDATION_IMAGE_ID=sha256:[a-f0-9]{64}
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
 -or (Test-Path -LiteralPath $AdmissionManifest))){throw 'Use a new admission manifest path and the independently admitted Java image ID.'}
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify Git revision.' }
    $dest = '/home/sddpilot/sdd-src-' + $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    git archive --format=tar "--output=$archive" $sha platform/execution platform/artifact-validation local-pilot/sandbox schemas standards/validation examples/US-DEMO-001/typed
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec mkdir -p $dest 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create Linux source directory.' }
    # cmd redirection preserves binary tar bytes (Windows PowerShell pipelines do not).
    $cmd = "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
    cmd.exe /d /c $cmd
    if ($LASTEXITCODE -ne 0) { throw 'Source transfer failed.' }
    $env:SDD_PILOT_LINUX_SOURCE = $dest
    Write-Host "Source revision: $sha"
    Write-Host "Linux source: $dest"
    # Git for Windows can export CRLF when core.autocrlf is enabled. Validate Linux source first.
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec python3 local-pilot/sandbox/prepare-source.py build-validation.sh 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Linux shell source preparation failed.' }
    $buildOption = if ($ReuseBase) { "--reuse-base" } else { "" }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec bash local-pilot/sandbox/build-validation.sh $buildOption 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Artifact Validation build or smoke failed; do not activate agents.' }
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
})
        $policies=@($buildOutput|Where-Object {$_ -cmatch '^SDD_VALIDATION_POLICY_SHA256=[a-f0-9]{64}
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
 -or (Test-Path -LiteralPath $AdmissionManifest))){throw 'Use a new admission manifest path and the independently admitted Java image ID.'}
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify Git revision.' }
    $dest = '/home/sddpilot/sdd-src-' + $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    git archive --format=tar "--output=$archive" $sha platform/execution platform/artifact-validation local-pilot/sandbox schemas standards/validation examples/US-DEMO-001/typed
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec mkdir -p $dest 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create Linux source directory.' }
    # cmd redirection preserves binary tar bytes (Windows PowerShell pipelines do not).
    $cmd = "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
    cmd.exe /d /c $cmd
    if ($LASTEXITCODE -ne 0) { throw 'Source transfer failed.' }
    $env:SDD_PILOT_LINUX_SOURCE = $dest
    Write-Host "Source revision: $sha"
    Write-Host "Linux source: $dest"
    # Git for Windows can export CRLF when core.autocrlf is enabled. Validate Linux source first.
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec python3 local-pilot/sandbox/prepare-source.py build-validation.sh 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Linux shell source preparation failed.' }
    $buildOption = if ($ReuseBase) { "--reuse-base" } else { "" }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec bash local-pilot/sandbox/build-validation.sh $buildOption 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Artifact Validation build or smoke failed; do not activate agents.' }
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
})
        $expected=(& python.exe -B .\local-pilot\orchestrator\policy-hash.py).Trim()
        if($LASTEXITCODE -ne 0 -or $images.Count -ne 1 -or $policies.Count -ne 1 -or $policies[0].Split('=')[1] -cne $expected){throw 'Validator admission evidence is incomplete.'}
        $admission=@{sourceCommit=$sha;javaImageId=$JavaImageId;validationImageId=$images[0].Split('=')[1];policySha256=$expected}
        $path=[IO.Path]::GetFullPath($AdmissionManifest)
        $stream=[IO.File]::Open($path,[IO.FileMode]::CreateNew)
        try{$bytes=[Text.Encoding]::UTF8.GetBytes(($admission|ConvertTo-Json -Compress));$stream.Write($bytes,0,$bytes.Length)}finally{$stream.Dispose()}
        Write-Host "Candidate validator admission recorded: $path"
    }
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
 -or (Test-Path -LiteralPath $AdmissionManifest))){throw 'Use a new admission manifest path and the independently admitted Java image ID.'}
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify Git revision.' }
    $dest = '/home/sddpilot/sdd-src-' + $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    git archive --format=tar "--output=$archive" $sha platform/execution platform/artifact-validation local-pilot/sandbox schemas standards/validation examples/US-DEMO-001/typed
    if ($LASTEXITCODE -ne 0) { throw 'Git archive failed.' }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec mkdir -p $dest 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot create Linux source directory.' }
    # cmd redirection preserves binary tar bytes (Windows PowerShell pipelines do not).
    $cmd = "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd / --exec tar -xf - -C $dest < ""$archive"" 2>&1"
    cmd.exe /d /c $cmd
    if ($LASTEXITCODE -ne 0) { throw 'Source transfer failed.' }
    $env:SDD_PILOT_LINUX_SOURCE = $dest
    Write-Host "Source revision: $sha"
    Write-Host "Linux source: $dest"
    # Git for Windows can export CRLF when core.autocrlf is enabled. Validate Linux source first.
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec python3 local-pilot/sandbox/prepare-source.py build-validation.sh 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Linux shell source preparation failed.' }
    $buildOption = if ($ReuseBase) { "--reuse-base" } else { "" }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec bash local-pilot/sandbox/build-validation.sh $buildOption 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Artifact Validation build or smoke failed; do not activate agents.' }
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
