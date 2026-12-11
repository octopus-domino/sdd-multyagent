# Offline tests. No real process, database, token or model required.
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'refresh-stack.ps1')
function Assert-Fails([scriptblock]$Action) {
    try { $null=& $Action } catch {return}
    throw 'Expected rejection.'
}
$dir=Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $dir | Out-Null
try {
    $old=Join-Path $dir 'prior.json'
    $next=Join-Path $dir 'next.json'
    $data=Get-Content (Join-Path $PSScriptRoot 'product-manifest.example.json') -Raw | ConvertFrom-Json
    $data.sourceCommit='1'*40
    $data.maxOutputTokens=4096
    $data.github.repository='owner/pilot'
    $data | ConvertTo-Json -Depth 40 | Set-Content -LiteralPath $old -Encoding UTF8
    $before=(Get-FileHash $old).Hash
    $profile=@{id='reasoning';capability='CHAT';revision='v2';sha256='a'*64;maxOutputTokens=8192;maxInputBytes=262144}
    $fresh=New-RefreshManifest (Read-PilotManifest $old) ('2'*40) $profile
    if($fresh.sourceCommit -cne ('2'*40) -or $fresh.maxOutputTokens -ne 8192 -or $fresh.github.repository -cne 'owner/pilot'){throw 'Manifest data mismatch.'}
    foreach($p in $fresh.modelPins.PSObject.Properties){
        if($p.Value.revision -cne 'v2' -or $p.Value.sha256 -cne $profile.sha256){throw 'Pin mismatch.'}
    }
    $fresh | ConvertTo-Json -Depth 40 | Set-Content -LiteralPath $next -Encoding UTF8
    Assert-Fails {Save-VerifiedManifest $old $next 'changed'}
    $backup=Save-VerifiedManifest $old $next $before
    if((Get-FileHash $backup).Hash -cne $before -or (Read-PilotManifest $old).maxOutputTokens -ne 8192){throw 'Backup mismatch.'}
    $profile.maxOutputTokens=4096
    Assert-Fails {New-RefreshManifest $fresh ('3'*40) $profile}
    $fresh.modelPins.qa.profile='unexpected'
    $fresh | ConvertTo-Json -Depth 40 | Set-Content -LiteralPath $next -Encoding UTF8
    Assert-Fails {Read-PilotManifest $next}
    function Get-NetTCPConnection { @([pscustomobject]@{OwningProcess=1;LocalPort=8088},[pscustomobject]@{OwningProcess=2;LocalPort=8188}) }
    Assert-Fails {Get-PilotListener @(8088,8188) 'java.exe' @('fake')}
    Write-Host 'PASS: model pins, limits, target preservation, backup, conflict and ambiguous listener.'
} finally {Remove-Item -LiteralPath $dir -Recurse -Force}

# Exercise a staged cutover in an isolated directory with stubbed services.
& {
    $oldRevision=$env:SDD_CODEX_PROFILE_REVISION
    $oldSha=$env:SDD_CODEX_PROFILE_SHA256
    $root=Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString('N'))
    $source=(Resolve-Path (Join-Path $PSScriptRoot '..')).Path
    $local=Join-Path $root 'local-pilot'
    $bp=Join-Path $local 'bpmn'
    $codex=Join-Path $local 'codex-adapter'
    try{
     New-Item -ItemType Directory -Force -Path $bp,$codex|Out-Null
     Copy-Item "$source/pilot-helpers.ps1" $local
     Copy-Item "$source/bpmn/refresh-stack.ps1" $bp
     Set-Content "$bp/stop-bpmn-pilot.ps1" 'param([switch]$ConfirmStop);if(!$ConfirmStop){throw "no confirm"}; $steps.Add("stop")'
     Set-Content "$codex/start-gateway.ps1" '$steps.Add("gateway")'
     $steps=[Collections.Generic.List[string]]::new()
     foreach($m in @('orchestrator','model-gateway')){
      $stage=Join-Path $root "platform/$m/target/staged"
      New-Item -ItemType Directory -Force -Path $stage|Out-Null
      Set-Content "$stage/$m-0.1.0-SNAPSHOT.jar" 'build'
     }
     . "$bp/refresh-stack.ps1"
     function Get-PilotListener {}
     function Get-NetTCPConnection {}
     function python.exe {
         if ($args[-1] -notlike '*check-idle.py') {throw 'Unexpected Python call.'}
         $steps.Add("idle")
         $global:LASTEXITCODE=0
         'PASS: no running or queued automatic BPMN work.'
     }
     function Start-PilotAdapter {$steps.Add("adapter")}
     function Assert-AdapterIdentity {$steps.Add('adapterProbe')}
     function Wait-Until {}
     function Request-Local {return @{Code=200;Json=@{data=@(@{id='reasoning';sha256='a'*64;revision='r';capability='CHAT';maxOutputTokens=8192;maxInputBytes=262144})}}}
     $env:SDD_CODEX_PROFILE_SHA256='a'*64
     $env:SDD_CODEX_PROFILE_REVISION='r'
     $head=(git rev-parse HEAD).Trim()
     $m=Get-Content "$source/bpmn/product-manifest.example.json" -Raw|ConvertFrom-Json
     $m.sourceCommit='2'*40
     $m | ConvertTo-Json -Depth 40 | Set-Content "$root/manifest.json"
     $temp=Restart-PilotComponents $root 'target/staged' "$root/manifest.json" $head (Get-FileHash "$root/manifest.json").Hash
     if ($temp -isnot [string] -or !(Test-Path -LiteralPath $temp -PathType Leaf)) {
         throw 'Expected one candidate path without command output.'
     }
     if ($steps -join ',' -ne 'idle,stop,idle,adapter,adapterProbe,gateway'){throw "Sequence mismatch $steps"}
     if((Read-PilotManifest $temp).sourceCommit -ne $head){throw 'Candidate mismatch'}
     $original=Join-Path $root 'manifest.json'
     $backup=Save-VerifiedManifest $original $temp (Get-FileHash $original).Hash
     if ((Read-PilotManifest $original).sourceCommit -ne $head -or
         (Read-PilotManifest $backup).sourceCommit -ne ('2'*40)) {throw 'Candidate promotion mismatch.'}
     Write-Host "PASS: $steps, single manifest path, promotion and backup"
     $steps.Clear()
     function python.exe {$steps.Add("busy"); $global:LASTEXITCODE=1}
     $hash=(Get-FileHash $original).Hash
     Assert-Fails {Restart-PilotComponents $root 'target/staged' $original $head $hash}
     if (($steps -join ',') -ne 'busy' -or (Get-FileHash $original).Hash -cne $hash) {
         throw 'Busy runtime must block cutover.'
     }
     Write-Host 'PASS: busy runtime blocks shutdown and manifest replacement.'
    }finally{
        $env:SDD_CODEX_PROFILE_REVISION=$oldRevision
        $env:SDD_CODEX_PROFILE_SHA256=$oldSha
        Remove-Item $root -Force -Recurse
    }
}

# Simulate Windows process snapshots without stopping any services.
& {
    $oldRoot=$env:SystemRoot
    try {
        $env:SystemRoot='C:\Windows'
        $adapter=[pscustomobject]@{Id=42;HasExited=$false}
        $console=[pscustomobject]@{Name='conhost.exe';ProcessId=43;ExecutablePath='C:\WINDOWS\system32\conhost.exe'}
        $cli=[pscustomobject]@{Name='node.exe';ProcessId=44;ExecutablePath='C:\Tools\node.exe'}
        $samples=New-Object System.Collections.Queue
        function Get-CimInstance($ClassName,$Filter,$ErrorAction) {
            if ($Filter -ne 'ParentProcessId=42') {throw 'Wrong parent.'}
            $samples.Dequeue()
        }
        function Start-Sleep($Seconds) {}
        $samples.Enqueue(@($console,$cli))
        $samples.Enqueue($console)
        Wait-AdapterIdle $adapter
        if ($samples.Count) {throw 'CLI did not drain.'}
        $samples.Enqueue($cli)
        try {Wait-AdapterIdle $adapter 0;throw 'Missed active call.'}
        catch {if ("$_" -notmatch 'node.exe .*PID 44'){throw}}
        foreach ($path in @('C:\Other\conhost.exe','')) {
            $console.ExecutablePath=$path
            $samples.Enqueue($console)
            Assert-Fails {Wait-AdapterIdle $adapter 0}
            if ($samples.Count) {throw 'Missing process check.'}
        }
        Write-Host 'PASS: console path, draining CLI, active call and unknown child.'
    } finally {$env:SystemRoot=$oldRoot}
}
