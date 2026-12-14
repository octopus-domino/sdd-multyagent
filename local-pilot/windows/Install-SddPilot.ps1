#requires -Version 5.1
# Standalone Windows entry point for a clean synthetic pilot.
[CmdletBinding()]
param([string]$Directory = "$env:USERPROFILE\sdd-multyagent",
      [switch]$CheckOnly, [switch]$ChangeKeys)
$ErrorActionPreference='Stop'
if($env:OS -ne 'Windows_NT' -or ![Environment]::Is64BitProcess){throw 'Use 64-bit Windows PowerShell 5.1 or later.'}
$base=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
$state=Join-Path $base 'install'
$marker=Join-Path $state 'installation.json'
$source=Join-Path $PSScriptRoot '..\..'
if(Test-Path (Join-Path $source 'local-pilot\windows\fresh.py')){$Directory=(Resolve-Path $source).Path}
$Directory=[IO.Path]::GetFullPath($Directory)
function Refresh-PilotPath {
    $env:Path="$state\apache-maven-3.9.9\bin;$env:APPDATA\npm;"+[Environment]::GetEnvironmentVariable('Path','Machine')+';'+[Environment]::GetEnvironmentVariable('Path','User')+';'+$env:Path
    $env:Path=[Environment]::ExpandEnvironmentVariables($env:Path)
}
function Install-PilotTool([string]$Exe,[string]$Id){
    if(Get-Command $Exe -ErrorAction SilentlyContinue){return}
    if(!(Get-Command winget.exe -ErrorAction SilentlyContinue)){throw "Install Microsoft App Installer (winget) or install $Id manually and repeat."}
    & winget.exe install --exact --id $Id --source winget
    if($LASTEXITCODE -ne 0){throw "Installation of $Id failed. Fix the installation or restart Windows and repeat."}
    Refresh-PilotPath
    if(!(Get-Command $Exe -ErrorAction SilentlyContinue)){throw "Restart PowerShell to use $Exe and run the installer again."}
}
function Get-PilotDistros {
    $rows=(& wsl.exe --list --quiet 2>$null)
    if($LASTEXITCODE -ne 0){return}
    foreach($row in $rows){$row.Replace([string][char]0,'').Trim()}
}
function Test-PilotTools {
    foreach($exe in @('git.exe','python.exe','java.exe','javac.exe','node.exe','npm.cmd','mvn.cmd','codex.cmd','wsl.exe','winget.exe')){
        $tool=Get-Command $exe -ErrorAction SilentlyContinue
        if($tool){Write-Host "FOUND $exe $($tool.Source)"}else{Write-Host "MISSING $exe"}
    }
    Write-Host "Target $Directory"
    Write-Host "Installer record $(Test-Path $marker)"
    Write-Host "Previously configured pilot $(Test-Path (Join-Path $base 'session.dpapi'))"
    Write-Host 'Check only. No packages installed, no secrets requested.'
}
Refresh-PilotPath
if($CheckOnly){Test-PilotTools;return}
if($Directory -match '[&|<>^%!]'){throw 'Choose a simple local folder name without shell metacharacters.'}
if(!(Test-Path $marker)){
    if((Get-Command wsl.exe -ErrorAction SilentlyContinue) -and (@(Get-PilotDistros) -contains 'Ubuntu-24.04')){
        & wsl.exe -d Ubuntu-24.04 -u root --cd / --exec /bin/sh -c 'for u in sddpilot sddinfra sddgateway; do if id "$u" >/dev/null 2>&1; then exit 23; fi; done'
        if($LASTEXITCODE -ne 0){throw 'Existing service users or unavailable WSL. No changes made. Use a clean Ubuntu-24.04 distribution.'}
    }
    foreach($f in @('session.dpapi','bpmn-session.dpapi','last-product-manifest.txt','install')){
        if(Test-Path (Join-Path $base $f)){throw 'Existing pilot detected. Use a separate Windows user and a clean, dedicated Ubuntu-24.04 distribution.'}
    }
    foreach($f in @('.env','.env.orchestrator','.env.fresh')){
        if(Test-Path (Join-Path $Directory "local-pilot\database\$f")){throw 'Existing database configuration detected. No changes made.'}
    }
    foreach($port in @(5180,5181,8086,8087,8088,8089,8090,8093,8095,8187,8188,55432)){
        if(Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue){throw "Port $port is in use. Existing services will not be stopped."}
    }
    Write-Host 'Only use a dedicated Windows profile and Ubuntu-24.04 for the public synthetic Calculator.'
    Write-Host 'Installs missing tools, enables systemd, disables Windows mounts and interop in THIS Ubuntu distribution, creates service users and databases.'
    Write-Host 'The pilot uses cloud Codex, GitHub and local Kaneo. Never provide company data or production credentials.'
    if((Read-Host 'Type INSTALL CALCULATOR to continue') -cne 'INSTALL CALCULATOR'){return}
    New-Item -ItemType Directory -Force -Path $state|Out-Null
    $sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $state /inheritance:r /grant:r "*${sid}:(OI)(CI)F" '*S-1-5-18:(OI)(CI)F' | Out-Null
    if($LASTEXITCODE -ne 0){throw 'Cannot restrict the installer directory.'}
    [IO.File]::WriteAllText($marker,(@{root=$Directory;id=[Guid]::NewGuid().ToString('N')}|ConvertTo-Json))
}
$record=Get-Content -Raw -LiteralPath $marker -Encoding UTF8|ConvertFrom-Json
if($record.root -ne $Directory){throw "Repeat with -Directory pointing to $($record.root)."}
$lock=[IO.File]::Open((Join-Path $state 'install.lock'),'OpenOrCreate','ReadWrite','None')
try{
    if(!(Get-Command wsl.exe -ErrorAction SilentlyContinue)){
        foreach($feature in @('Microsoft-Windows-Subsystem-Linux','VirtualMachinePlatform')){
            $setup=Start-Process -Verb RunAs -Wait -PassThru -FilePath "$env:SystemRoot\System32\dism.exe" -ArgumentList @('/online','/enable-feature',"/featurename:$feature",'/all','/norestart')
            if($setup.ExitCode -notin @(0,3010)){throw "Failed to enable $feature."}
        }
        Write-Host 'Restart Windows, then run this same script again.'
        return
    }
    if(@(Get-PilotDistros) -notcontains 'Ubuntu-24.04'){
        Write-Host 'WSL2 installation may ask for elevation, a restart and first Ubuntu login.'
        $setup=Start-Process -Verb RunAs -Wait -PassThru -FilePath "$env:SystemRoot\System32\wsl.exe" -ArgumentList @('--install','-d','Ubuntu-24.04')
        if($setup.ExitCode -notin @(0,3010)){throw 'WSL installation needs attention. Check virtualization and Windows updates.'}
        Write-Host 'Finish Ubuntu setup. Restart Windows if requested, then run this same script again.'
        return
    }
    $kernel=& wsl.exe -d Ubuntu-24.04 -u root --cd / --exec /bin/uname -r
    if($LASTEXITCODE -ne 0 -or $kernel -notmatch 'WSL2'){throw 'WSL2 is required. Run wsl.exe --set-version Ubuntu-24.04 2 and repeat.'}
    Install-PilotTool 'git.exe' 'Git.Git'
    if(!(Get-Command python.exe -ErrorAction SilentlyContinue) -or (Get-Command python.exe).Source -like '*\WindowsApps\python.exe'){
        & winget.exe install --id Python.Python.3.12 --exact --source winget
        if($LASTEXITCODE -ne 0){throw 'Install Python 3.12 x64 with PATH and disable the Store alias.'}
        Refresh-PilotPath
    }
    $pythonDir=Join-Path $env:LOCALAPPDATA 'Programs\Python\Python312'
    if(Test-Path "$pythonDir\python.exe"){$env:Path="$pythonDir;$env:Path"}
    & python.exe -c "import sys; sys.exit(int(sys.version_info < (3,10)))"
    if($LASTEXITCODE -ne 0){throw 'Python 3.10+ required.'}
    Install-PilotTool 'javac.exe' 'EclipseAdoptium.Temurin.21.JDK'
    $env:JAVA_HOME=Split-Path (Split-Path (Get-Command javac.exe).Source)
    $env:Path="$env:JAVA_HOME\bin;$env:Path"
    $v=& javac.exe -version
    if($v -notmatch '^javac 21[. ]'){throw 'Select a Java 21 JDK on PATH and repeat.'}
    Install-PilotTool 'node.exe' 'OpenJS.NodeJS.LTS'
    if([version](& node.exe -p 'process.versions.node') -lt [version]'22.20.0'){throw 'Upgrade Node.js to 22.20.0+ and repeat.'}
    if(!(Get-Command mvn.cmd -ErrorAction SilentlyContinue)){
        $zip=Join-Path $state 'maven.zip'
        [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
        Invoke-WebRequest -UseBasicParsing -Uri 'https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip' -OutFile $zip
        if((Get-FileHash $zip -Algorithm SHA512).Hash -ne '8beac8d11ef208f1e2a8df0682b9448a9a363d2ad13ca74af43705549e72e74c9378823bf689287801cbbfc2f6ea9596201d19ccacfdfb682ee8a2ff4c4418ba'){throw 'Maven checksum mismatch.'}
        Expand-Archive -LiteralPath $zip -DestinationPath $state
        Refresh-PilotPath
    }
    if(!(Test-Path (Join-Path $Directory '.git'))){
        & git.exe clone --branch feature/windows-bootstrap https://github.com/octopus-domino/sdd-multyagent.git $Directory
        if($LASTEXITCODE -ne 0){throw 'Clone failed. Sign in with Git Credential Manager and repeat.'}
    }
    Push-Location $Directory
    try {
        $origin=& git.exe remote get-url origin
        if($origin -notmatch '^(https://github.com/|git@github.com:)octopus-domino/sdd-multyagent(\.git)?$'){throw 'Unexpected platform remote.'}
        if(@(& git.exe status --porcelain --untracked-files=no).Count -or $LASTEXITCODE -ne 0){throw 'Modified tracked sources. Nothing will be reset.'}
        $branch=& git.exe branch --show-current
        if($branch -eq 'feature/windows-bootstrap'){
            & git.exe switch -c candidate/bpmn-product-runtime-p0
            if($LASTEXITCODE -ne 0){throw 'Cannot create candidate branch. Existing branches are preserved.'}
        }elseif($branch -notin @('main','candidate/bpmn-product-runtime-p0')){throw 'Use the dedicated pilot checkout.'}
        $env:SDD_LOCAL_INFRA='podman'
        $env:SDD_FRESH_ID=$record.id
        & python.exe -B local-pilot/windows/fresh.py wsl
        if($LASTEXITCODE -eq 42){
            Write-Host 'Save work in Ubuntu-24.04. Run wsl.exe --terminate Ubuntu-24.04 and repeat the same installer.'
            return
        }
        if($LASTEXITCODE -ne 0){throw 'WSL setup failed. Check WSL2, systemd and cgroup v2.'}
        & .\local-pilot\windows\stack.ps1 -StateDir $state -ChangeKeys:$ChangeKeys
    } finally {Pop-Location}
} finally {$lock.Dispose()}
