# Resume an existing synthetic deployment only. Never provision, seed, migrate or start workers.
[CmdletBinding()]
param([string]$ProductManifest)
$ErrorActionPreference='Stop'
$root=(Resolve-Path "$PSScriptRoot\..\..").Path
$dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
$secretFile=Join-Path $dir 'session.dpapi'
. "$PSScriptRoot\refresh-stack.ps1"
. "$PSScriptRoot\product-config.ps1"
. "$PSScriptRoot\..\windows\credentials.ps1"

function Resume-ExecutionPair($Product) {
    $gateway=Test-Port 8089
    $sandbox=Test-Port 8093
    if($gateway -ne $sandbox){throw 'Only one of Tool Gateway 8089 and Sandbox 8093 is up. No process replaced.'}
    if($gateway){return}
    $policy=(& python.exe -B local-pilot/orchestrator/policy-hash.py).Trim()
    if($LASTEXITCODE -ne 0 -or $policy -cnotmatch '^[a-f0-9]{64}$' -or $policy -cne $Product.admissionPolicySha256){
        throw 'Current validator does not match the existing product.'
    }
    # Keep the original admission and its exact Git revision. Never relabel an image for a new HEAD.
    $files=@(Get-ChildItem -Path "$dir\browser-*\admission.json","$dir\install\images-*.json" -File -ErrorAction SilentlyContinue)
    foreach($file in ($files | Sort-Object LastWriteTimeUtc -Descending)){
        $record=Get-Content -LiteralPath $file.FullName -Raw | ConvertFrom-Json
        $rev=$record.sourceCommit
        if($rev -cnotmatch '^[a-f0-9]{40}$' -or $record.javaImageId -cne $Product.sandboxImageId -or
           $record.policySha256 -cne $policy -or $record.validationImageId -cnotmatch '^sha256:[a-f0-9]{64}$'){continue}
        git.exe merge-base --is-ancestor $rev HEAD
        if($LASTEXITCODE -ne 0){continue}
        git.exe diff --quiet $rev HEAD -- platform/execution local-pilot/execution/start.ps1 local-pilot/execution/launch.py local-pilot/orchestrator/policy-hash.py
        if($LASTEXITCODE -ne 0){continue}
        $path=Join-Path $env:TEMP ('sdd-resume-'+[guid]::NewGuid().ToString('N'))
        git.exe worktree add --quiet --detach $path $rev
        if($LASTEXITCODE -ne 0){throw 'Cannot check out the admitted execution source.'}
        try {
            & "$path\local-pilot\execution\start.ps1" -AdmissionManifest $file.FullName
        } finally {
            git.exe worktree remove $path
            if($LASTEXITCODE -ne 0){Write-Warning "Inspect temporary worktree $path"}
        }
        return
    }
    throw '8089 and 8093 offline. No compatible original execution admission found. No images replaced.'
}

function Resume-Knowledge {
    if(Test-Port 8087){return}
    if(Test-Port 8187){throw 'Knowledge management port 8187 is already in use. No process replaced.'}
    $vault=Join-Path $dir 'install\database.dpapi'
    $legacy=Join-Path $root 'local-pilot\database\.env'
    if((Test-Path -LiteralPath $vault) -and (Test-Path -LiteralPath $legacy)){throw 'Multiple database credential sets found. Check the original installation.'}
    if(Test-Path -LiteralPath $vault){
        $password=(Read-PilotVault $vault).knowledge
    }else{
        $lines=@(Get-Content -LiteralPath $legacy | Where-Object {$_ -cmatch '^SDD_KNOWLEDGE_DB_PASSWORD=[a-f0-9]{64}$'})
        if($lines.Count -ne 1){throw 'Expected one original Knowledge database credential.'}
        $password=$lines[0].Split('=')[1]
    }
    if($password -cnotmatch '^[a-f0-9]{64}$'){throw 'Invalid saved Knowledge database credential.'}
    $env:SDD_KNOWLEDGE_JDBC_URL='jdbc:postgresql://127.0.0.1:55432/sdd_knowledge_test'
    $env:SDD_KNOWLEDGE_DB_USER='knowledge_app'
    $env:SDD_KNOWLEDGE_DB_PASSWORD=$password
    & .\local-pilot\knowledge\start.ps1
}

$knowledge=@('SDD_KNOWLEDGE_READ_TOKEN','SDD_KNOWLEDGE_WRITE_TOKEN','SDD_KNOWLEDGE_APPROVE_TOKEN','SDD_KNOWLEDGE_OTHER_TOKEN')
$execution=@('SDD_SANDBOX_TOKEN','SDD_TOOL_EXEC_TOKEN','SDD_TOOL_EVIDENCE_TOKEN','SDD_ARTIFACT_VALIDATE_TOKEN')
$saved=@{}
foreach($name in ($knowledge+$execution+@('SDD_CODEX_MODEL','SDD_ORCHESTRATOR_WORKER_ENABLED','SDD_LOCAL_INFRA',
    'SDD_KNOWLEDGE_JDBC_URL','SDD_KNOWLEDGE_DB_USER','SDD_KNOWLEDGE_DB_PASSWORD','SDD_VALIDATION_POLICY_SHA256',
    'SDD_SEMANTIC_ENABLED','SDD_EMBED_DIMENSIONS','SDD_EMBED_SHA256'))){
    $saved[$name]=[Environment]::GetEnvironmentVariable($name,'Process')
}
Push-Location $root
try {
    if(!$ProductManifest){$ProductManifest=[IO.File]::ReadAllText((Join-Path $dir 'last-product-manifest.txt')).Trim()}
    $product=Read-PilotManifest (Resolve-Path -LiteralPath $ProductManifest).Path
    Assert-BpmnProductTarget $product $product.teamId
    $env:SDD_LOCAL_INFRA='podman'
    $env:SDD_ORCHESTRATOR_WORKER_ENABLED='false'
    if(!(Test-Port 55432) -or !(Test-Port 8095)){
        cmd.exe /d /c 'python.exe -B local-pilot/infrastructure/resume.py 2>&1'
        if($LASTEXITCODE -ne 0){throw 'Existing Podman infrastructure could not be resumed. Do not reset volumes.'}
    }
    Wait-Until 'PostgreSQL' { Test-Port 55432 }
    Wait-Until 'Kaneo' { Test-Health 8095 '/api/health' 'ok' }
    Read-Session $execution
    foreach($name in $execution){Require-Token $name}
    Resume-ExecutionPair $product
    Wait-Until 'Sandbox and Tool Gateway' {
        (Test-ExecutionAuth 8093 '/internal/v1/execute' $env:SDD_SANDBOX_TOKEN) -and
        (Test-ExecutionAuth 8089 '/v1/tools/validate' $env:SDD_ARTIFACT_VALIDATE_TOKEN) -and
        (Test-ExecutionAuth 8089 '/v1/tools/execute' $env:SDD_TOOL_EXEC_TOKEN)
    }
    foreach($name in $execution){[Environment]::SetEnvironmentVariable($name,$null,'Process')}
    if(!(Test-Port 8087)){
        Read-Session $knowledge
        foreach($name in $knowledge){Require-Token $name}
        Resume-Knowledge
    }
    Wait-Until 'Knowledge Service' { (Test-Port 8087) -and (Test-Health 8187 '/actuator/health' 'UP') }
    Write-Host 'PASS: existing BPMN dependencies ready'
} finally {
    foreach($name in $saved.Keys){[Environment]::SetEnvironmentVariable($name,$saved[$name],'Process')}
    Pop-Location
}
