# Isolated BPMN authoring preview. No Java/DB/Podman restart and no model call.
[CmdletBinding()]
param([switch]$InstallDependencies,[switch]$BuildOnly)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
try {
    if ((git branch --show-current).Trim() -cnotin @('main','candidate/bpmn-modeler-m1')) { throw 'Use main or the dedicated BPMN candidate branch.' }
    $dirty=@(git status --porcelain --untracked-files=no -- platform/workspace architecture/bpmn local-pilot/bpmn)
    if ($LASTEXITCODE -ne 0 -or $dirty.Count -ne 0) { throw 'Tracked preview sources differ. Inspect changes before building.' }
    if (-not $BuildOnly -and (Get-NetTCPConnection -LocalPort 5174 -State Listen -ErrorAction SilentlyContinue)) { throw 'Preview port 5174 is already occupied. Do not stop unknown processes.' }
    if ((Get-PSDrive -Name ([IO.Path]::GetPathRoot($root).Substring(0,1))).Free -lt 1GB) { throw 'Less than 1 GiB free before npm preparation.' }
    Get-Command node.exe,npm.cmd,python.exe -ErrorAction Stop | Out-Null
    cmd.exe /d /c 'python.exe -B local-pilot/bpmn/check-templates.py 2>&1'
    if ($LASTEXITCODE -ne 0) { throw 'Draft template structural check failed.' }
    Push-Location (Join-Path $root 'platform\workspace')
    try {
        $manifest='node_modules\bpmn-js\package.json'
        $ready=(Test-Path $manifest) -and (Test-Path 'node_modules\.bin\vite.cmd') -and (Test-Path 'node_modules\.bin\tsc.cmd')
        if ($ready) { $ready=((Get-Content $manifest -Raw | ConvertFrom-Json).version -ceq '18.33.1') }
        if (-not $ready) {
            if (-not $InstallDependencies) { throw 'Missing preview dependencies. In this synthetic, internet-enabled environment use -InstallDependencies explicitly.' }
            # Uses pinned direct package versions. No lifecycle scripts, audit/fund calls or package upgrades by command.
            cmd.exe /d /c 'npm.cmd install --ignore-scripts --no-audit --no-fund --prefer-offline 2>&1'
            if ($LASTEXITCODE -ne 0) { throw 'npm preparation failed. Running v3 is unchanged.' }
        }
        if ((Get-Content $manifest -Raw | ConvertFrom-Json).version -cne '18.33.1') { throw 'Unexpected bpmn-js version.' }
        cmd.exe /d /c 'npm.cmd test 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Workspace unit tests failed.' }
        cmd.exe /d /c 'npm.cmd run bpmn:build 2>&1'
        if ($LASTEXITCODE -ne 0) { throw 'Preview TypeScript/build failed. Running v3 is unchanged.' }
        if (-not (Test-Path 'dist-bpmn-preview\bpmn-preview.html')) { throw 'Preview HTML missing.' }
        Write-Host 'PASS: BPMN preview build and tests. Existing dist/JAR/services unchanged.'
        if ($BuildOnly) { return }
        Write-Host 'Open http://127.0.0.1:5174/bpmn-preview.html after the preview server starts.'
        Write-Host 'Only synthetic authoring. No publishing or execution; Ctrl+C stops only this preview server.'
        & npm.cmd run bpmn:serve
        if ($LASTEXITCODE -ne 0) { throw 'Preview server exited with an error.' }
    } finally { Pop-Location }
} finally { Pop-Location }
