# Transfer only committed public source into the isolated Linux filesystem.
# Do not remount Windows disks or copy .env, Maven settings, or credentials.
param([switch]$ReuseBase, [ValidatePattern('^sha256:[a-f0-9]{64}$')][string]$ProbeImage)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$archive = Join-Path ([IO.Path]::GetTempPath()) ('sdd-source-' + [guid]::NewGuid().ToString('N') + '.tar')
try {
    $sha = (git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $sha -notmatch '^[a-f0-9]{40}$') { throw 'Cannot identify Git revision.' }
    $dest = '/home/sddpilot/sdd-src-' + $sha.Substring(0,12) + '-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    git archive --format=tar "--output=$archive" $sha platform/execution local-pilot/sandbox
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
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec python3 local-pilot/sandbox/prepare-source.py 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Linux shell source preparation failed.' }
    if ($PSBoundParameters.ContainsKey('ProbeImage')) {
        if ($ReuseBase -or $ProbeImage -cnotmatch '\Asha256:[a-f0-9]{64}\z') { throw 'Supply only the candidate image digest for diagnostics.' }
        cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec python3 -B local-pilot/sandbox/smoke-java.py $ProbeImage --probe-only 2>&1"
        if ($LASTEXITCODE -ne 0) { throw 'Java probe failed. No image was admitted.' }
        Write-Host 'Diagnostic only. Full acceptance still required.'
        return
    }
    $buildOption = if ($ReuseBase) { "--reuse-base" } else { "" }
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u sddpilot --cd $dest --exec bash local-pilot/sandbox/build-java.sh $buildOption 2>&1"
    if ($LASTEXITCODE -ne 0) { throw 'Java Sandbox build or smoke failed; do not activate agents.' }
} finally {
    Remove-Item -LiteralPath $archive -ErrorAction SilentlyContinue
    Pop-Location
}
