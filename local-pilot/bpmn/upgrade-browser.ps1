# Synthetic pilot. Rebuild and verify before stopping any service. Keep the original passport intact.
[CmdletBinding()]
param([string]$ProductManifest='', [switch]$RebuildValidatorBase, [switch]$ReuseJavaBase, [switch]$ValidatorOnly)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
$secretFile=Join-Path $dir 'session.dpapi'
$names=@('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
$saved=@{}
foreach($name in ($names+@('SDD_LOCAL_INFRA','SDD_ORCHESTRATOR_WORKER_ENABLED','SDD_CODEX_MODEL'))){
    $saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process')
}
function Invoke-VerifiedListener([string]$Role,[string]$Action,[string]$Fingerprint) {
    $user=if($Role -eq 'gateway'){'sddgateway'}else{'sddpilot'}
    if($Fingerprint -cnotmatch '^(sha256:)?[a-f0-9]{64}$'){throw 'Invalid fingerprint'}
    cmd.exe /d /c "wsl.exe -d Ubuntu-24.04 -u $user --cd / --exec /usr/bin/python3 -B - $Role upgrade-$Action $Fingerprint < local-pilot\execution\stop-verified.py 2>&1"
    if($LASTEXITCODE -ne 0){throw "Unconfirmed $Role $Action. Inspect the listener before retry."}
}
try {
    . (Join-Path $PSScriptRoot 'refresh-stack.ps1')
    . (Join-Path $PSScriptRoot 'product-config.ps1')
    $env:SDD_LOCAL_INFRA='podman'
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED='false'
    if(!$ProductManifest){$ProductManifest=[IO.File]::ReadAllText((Join-Path $dir 'last-product-manifest.txt')).Trim()}
    $ProductManifest=(Resolve-Path -LiteralPath $ProductManifest).Path
    $data=Read-PilotManifest $ProductManifest
    Assert-BpmnProductTarget $data $data.teamId
    $oldPolicy=$data.admissionPolicySha256
    $oldJava=$data.sandboxImageId
    $head=(git rev-parse HEAD).Trim()
    $branch=(git branch --show-current).Trim()
    $changes=@(git status --porcelain --untracked-files=no -- platform local-pilot schemas standards)
    if($LASTEXITCODE -ne 0 -or $changes.Count -or $branch -cnotin @('main','candidate/bpmn-product-runtime-p0')){throw 'Use a clean admitted branch.'}
    if($ValidatorOnly){throw 'Snapshot transport requires rebuilding both images. Use -ReuseJavaBase.'}
    if($oldPolicy -cne '242473931f03c82282e7e085f2008729d461b8cb2bf3ca31c8ef3f51f66c521b'){throw 'Upgrade requires an admitted object workspace. No changes made.'}
    Read-Session $names
    foreach($name in $names){Require-Token $name}
    Get-Command java.exe,mvn.cmd,node.exe,npm.cmd,python.exe,wsl.exe -ErrorAction Stop|Out-Null
    Assert-RefreshIdle
    $adapterHash=(Get-FileHash .\local-pilot\codex-adapter\adapter.py -Algorithm SHA256).Hash
    $gatewayHash=(Get-FileHash .\local-pilot\codex-adapter\gateway.yml -Algorithm SHA256).Hash
    $oldHashes=@("E3F8FB4DB28712E81FD477AEDC2E9FF51DC711938589DF4C6361246E1B81FF04","96D85BBE90E6CD3DFDA78142AB533F72911941EA9E752E21A918233C4436D9E1") | ForEach-Object {
        $parts=@($adapterHash,$gatewayHash,$_,'codex-cli-0.170.0-pilot1',[string]$env:SDD_CODEX_MODEL) -join '|'
        $sha=[Security.Cryptography.SHA256]::Create()
        try { ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($parts)))).Replace('-','').ToLowerInvariant() }
        finally { $sha.Dispose() }
    }
    foreach($pin in $data.modelPins.PSObject.Properties){
        if($pin.Value.sha256 -cnotin $oldHashes){throw 'Adapter/model fingerprint differs from the admitted predecessor. No services stopped.'}
    }
    $exportPolicy = & python.exe -B .\local-pilot\orchestrator\policy-hash.py --check-export
    if($LASTEXITCODE -ne 0 -or $exportPolicy -cnotmatch '^[a-f0-9]{64}$'){throw 'Validator Git export check failed before build.'}
    Write-Host "PASS: validator Git export matches committed policy $exportPolicy"
    if($exportPolicy -cne 'e3ee33656359390ed661b561f6bef0f7c1c91985f17db56a3f08b8e8df8acb18'){throw 'Unexpected target validator policy.'}
    $prefix=if($ValidatorOnly){'validator-'}else{'browser-'}
    $state=Join-Path $dir ($prefix+$head.Substring(0,12))
    New-Item -ItemType Directory -Force -Path $state|Out-Null
    $admission=Join-Path $state 'admission.json'
    if(!(Test-Path -LiteralPath $admission)){
        $javaId=$oldJava
        if(!$ValidatorOnly){
            & .\local-pilot\sandbox\build-java.ps1 -ReuseBase:$ReuseJavaBase | Tee-Object -Variable build
            $ids=@($build|Where-Object {$_ -cmatch '^SDD_SANDBOX_IMAGE_ID=sha256:[a-f0-9]{64}$'})
            if($ids.Count -ne 1){throw 'Browser acceptance missing.'}
            $javaId=$ids[0].Split('=')[1]
        }
        & .\local-pilot\sandbox\build-validation.ps1 -ReuseBase:(!$RebuildValidatorBase) -AdmissionManifest $admission -JavaImageId $javaId
    }
    $new=Get-Content -Raw -LiteralPath $admission|ConvertFrom-Json
    $policy=(& python.exe -B .\local-pilot\orchestrator\policy-hash.py).Trim()
    if($LASTEXITCODE -ne 0 -or $head -cne (git rev-parse HEAD).Trim() -or $new.sourceCommit -cne $head -or $policy -cne $new.policySha256 -or
       $new.javaImageId -cnotmatch '^sha256:[a-f0-9]{64}$' -or $new.validationImageId -cnotmatch '^sha256:[a-f0-9]{64}$' -or
       (($new.javaImageId -ceq $oldJava) -ne [bool]$ValidatorOnly) -or $new.javaImageId -ceq $new.validationImageId){throw 'Build admission mismatch.'}
    $data|Add-Member -NotePropertyName snapshotUpgradeFrom -NotePropertyValue $oldJava
    $data.sandboxImageId=$new.javaImageId
    $data.admissionPolicySha256=$policy
    $next=Join-Path $state ('product-'+[guid]::NewGuid().ToString('N')+'.json')
    [IO.File]::WriteAllText($next,($data|ConvertTo-Json -Depth 30),[Text.UTF8Encoding]::new($false))
    Assert-RefreshIdle
    if((Test-Port 8089) -and (Test-Port 8093)){
        if(!(Test-ExecutionAuth 8089 '/v1/tools/execute' $env:SDD_TOOL_EXEC_TOKEN) -or
           !(Test-ExecutionAuth 8093 '/internal/v1/execute' $env:SDD_SANDBOX_TOKEN)){throw 'Service identity check failed.'}
        Invoke-VerifiedListener gateway check $oldPolicy
        Invoke-VerifiedListener sandbox check $oldJava
        & .\local-pilot\bpmn\stop-bpmn-pilot.ps1 -ConfirmStop
        Assert-RefreshIdle
        Invoke-VerifiedListener gateway stop $oldPolicy
        Invoke-VerifiedListener sandbox stop $oldJava
        Start-Sleep -Seconds 2
    }
    if((Test-Port 8089) -or (Test-Port 8093)){throw 'Execution listeners still present. Inspect before starting.'}
    & .\local-pilot\execution\start.ps1 -AdmissionManifest $admission
    Write-Host "Verified images started. Product manifest for restart: $next"
    cmd.exe /d /c "python.exe -B local-pilot\execution\smoke-http.py `"$admission`" 2>&1"
    if($LASTEXITCODE -ne 0){throw 'HTTP evidence not confirmed. Inspect Sandbox and Tool Gateway before restarting.'}
    & .\local-pilot\bpmn\restart-bpmn-pilot.ps1 -ProductManifest $next
} finally {
    foreach($name in $saved.Keys){[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
    Pop-Location
}
