# Re-run the complete read-only acceptance of the already launched candidate.
# No Maven/npm build, schema migration, token creation, model invocation or restart.
[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$ProductManifest)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Push-Location $root
$names=@('SDD_BPMN_OPERATOR_TOKEN','SDD_BPMN_ANALYST_TOKEN','SPRING_APPLICATION_JSON','SDD_BPMN_ACCEPTANCE_TEAM')
$old=@{}
foreach($name in $names){$old[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
try{
    $m=Get-Content -LiteralPath (Resolve-Path -LiteralPath $ProductManifest).Path -Raw|ConvertFrom-Json
    if($m.sourceCommit -cnotmatch '^[a-f0-9]{40}$' -or $m.scope -cne 'demo' -or $m.service -cne 'calculator' -or $m.teamId -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$'){
        throw 'Invalid original product manifest.'
    }
    # Only acceptance-only changes after the admitted deployment are permitted.
    $allow=@('local-pilot/bpmn/check-bpmn-runtime.py','local-pilot/bpmn/recheck-bpmn-pilot.ps1','local-pilot/bpmn/HTTP-ACCEPTANCE.md')
    git merge-base --is-ancestor $m.sourceCommit HEAD
    if($LASTEXITCODE -ne 0){throw 'Admitted source is not an ancestor of current HEAD.'}
    $changed=@(git diff --name-only $m.sourceCommit HEAD)
    if($LASTEXITCODE -ne 0 -or @($changed|Where-Object {$_ -cnotin $allow}).Count){throw 'Runtime source changed after admission. Recheck-only not permitted.'}
    $dirty=@(git status --porcelain --untracked-files=no)
    if($LASTEXITCODE -ne 0 -or $dirty.Count){throw 'Tracked sources differ.'}
    $ports=@(Get-NetTCPConnection -LocalPort 5180,5181 -State Listen -ErrorAction SilentlyContinue)
    if(@($ports.LocalPort|Sort-Object -Unique).Count -ne 2 -or @($ports.OwningProcess|Sort-Object -Unique).Count -ne 1){
        throw 'Existing candidate listeners not confirmed.'
    }
    & (Join-Path $PSScriptRoot 'stop-bpmn-pilot.ps1') # verification only; NO -ConfirmStop
    . (Join-Path $PSScriptRoot 'session.ps1')
    . (Join-Path $PSScriptRoot 'product-session.ps1')
    $s=Get-BpmnSession
    $roles=Get-BpmnProductSession
    $clients=@(
        @{id='operator';token=[string]$s.operator;permissions=@('read','process:edit')},
        @{id='analyst-reviewer';token=[string]$s.analyst;permissions=@('read','approve:analyst')}
    )
    foreach($role in $roles.Keys){
        $clients+=@{id="$role-reviewer";token=[string]$roles[$role];permissions=@('read',"approve:$role")}
    }
    # Reconstruct the expected grants from the same existing local configuration as deployment.
    # No secrets beyond the existing local reviewer credentials are required by the read-only check.
    $knowledge=$env:SDD_KNOWLEDGE_READ_TOKEN
    if(-not $knowledge){throw 'Use the same PowerShell session that launched the product runtime.'}
    $editor=$env:SDD_KNOWLEDGE_WRITE_TOKEN
    $approver=$env:SDD_KNOWLEDGE_APPROVE_TOKEN
    $hasEditor=$editor -cmatch '^[!-~]{32,1024}$' -and $editor -cne $knowledge
    $hasApprover=$approver -cmatch '^[!-~]{32,1024}$' -and $approver -cne $knowledge
    foreach($identity in $clients){
        $identity.permissions+=@('roles:read','knowledge:read')
        if($hasEditor -and $identity.id -ceq 'operator'){$identity.permissions+=@('knowledge:write')}
        if($hasApprover -and $identity.id -ceq 'architect-reviewer'){$identity.permissions+=@('knowledge:activate')}
    }
    $env:SDD_BPMN_OPERATOR_TOKEN=[string]$s.operator
    $env:SDD_BPMN_ANALYST_TOKEN=[string]$s.analyst
    $env:SDD_BPMN_ACCEPTANCE_TEAM=[string]$m.teamId
    $env:SPRING_APPLICATION_JSON=(@{
        pilot=@{access=@{clients=$clients}}
        sdd=@{bpmn=@{product=@{enabled=$true}}}
    }|ConvertTo-Json -Compress -Depth 10)
    & python.exe -B (Join-Path $PSScriptRoot 'check-bpmn-runtime.py')
    if($LASTEXITCODE -ne 0){throw 'Candidate HTTP acceptance failed. Do not migrate or begin a product run.'}
    Set-Clipboard -Value ([string]$s.operator)
    Write-Host 'PASS: full HTTP acceptance repeated on the existing candidate; operator token copied.'
    Write-Host 'No services rebuilt/restarted, no process mutation or model call performed by this check.'
}finally{
    foreach($name in $names){[Environment]::SetEnvironmentVariable($name,$old[$name],'Process')}
    Pop-Location
}
