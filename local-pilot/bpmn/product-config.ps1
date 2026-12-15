# Loaded only for explicitly admitted, synthetic product execution.
function Get-BpmnProductSecret {
    param([string]$Name,[switch]$Prompt,[int]$Minimum=32)
    $value=[Environment]::GetEnvironmentVariable($Name,'Process')
    if(-not $value -and $Prompt){
        $secure=Read-Host $Name -AsSecureString
        $value=(New-Object Net.NetworkCredential('', $secure)).Password
    }
    if(-not $value -or $value.Length -lt $Minimum -or $value.Length -gt 1024 -or $value -cnotmatch '^[!-~]+$'){throw "Missing or invalid credential: $Name"}
    return $value
}
function Assert-BpmnProductTarget($manifest,[string]$TeamId) {
    if($manifest.scope -cne 'demo' -or $manifest.service -cne 'calculator' -or $manifest.teamId -cne $TeamId -or
       $manifest.projectId -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$' -or
       $manifest.kaneo.teamId -cne $TeamId -or $manifest.kaneo.projectId -cne $manifest.projectId -or
       $manifest.sandboxImageId -cnotmatch '^sha256:[a-f0-9]{64}$' -or
       $manifest.github.repository -ieq 'octopus-domino/sdd-multyagent' -or
       $manifest.github.baseSha -cnotmatch '^[a-f0-9]{40}$' -or
       $manifest.github.repository -cnotmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$' -or
       [long]$manifest.github.repositoryId -le 0 -or
       $manifest.github.acceptance -cnotin @('REVIEW','MERGE','SINGLE_OPERATOR_PILOT') -or
       $manifest.query -isnot [string] -or -not $manifest.query.Trim()){throw 'Manifest must identify a dedicated synthetic Kaneo project and admitted GitHub repository.'}
    if($null -ne $manifest.github.allowPublicSynthetic -and $manifest.github.allowPublicSynthetic -isnot [bool]){throw 'allowPublicSynthetic must be a JSON boolean.'}
    if($manifest.github.allowPublicSynthetic -eq $true -and ($manifest.github.repository -ine 'octopus-domino/sdd-calculator-pilot' -or [long]$manifest.github.repositoryId -ne 1492867049)){throw 'Public repository not allowlisted for synthetic CALC.'}
    if($manifest.github.acceptance -ceq 'SINGLE_OPERATOR_PILOT' -and ($manifest.github.allowPublicSynthetic -ne $true -or @($manifest.github.reviewers).Count -ne 1 -or $manifest.github.reviewers[0] -cne 'octopus-domino')){throw 'Single operator mode requires explicitly admitted public CALC and its owner.'}
}
function Get-BpmnProductConfig {
    param([string]$ManifestPath,[string]$Root,[string]$TeamId,$Session)
    $manifest=[IO.File]::ReadAllText($ManifestPath,[Text.Encoding]::UTF8) | ConvertFrom-Json
    $sha=(git rev-parse HEAD).Trim()
    if($LASTEXITCODE -ne 0 -or $manifest.sourceCommit -cne $sha){throw 'Manifest must explicitly admit this exact candidate commit.'}
    Assert-BpmnProductTarget $manifest $TeamId
    $policy=(& python.exe -B (Join-Path $Root 'local-pilot\orchestrator\policy-hash.py')).Trim()
    if($LASTEXITCODE -ne 0 -or $policy -cnotmatch '^[a-f0-9]{64}$' -or $manifest.admissionPolicySha256 -cne $policy -or
        $env:SDD_VALIDATION_POLICY_SHA256 -cne $policy){throw 'Validator policy admission does not match the candidate. Rebuild and verify the validator/tool gateway first.'}
    $gateway=Get-BpmnProductSecret 'SDD_GATEWAY_CHAT_TOKEN'
    $knowledge=Get-BpmnProductSecret 'SDD_KNOWLEDGE_READ_TOKEN'
    $toolEvidence=Get-BpmnProductSecret 'SDD_TOOL_EVIDENCE_TOKEN'
    $validator=Get-BpmnProductSecret 'SDD_ARTIFACT_VALIDATE_TOKEN'
    $toolExec=Get-BpmnProductSecret 'SDD_TOOL_EXEC_TOKEN'
    $kaneo=Get-BpmnProductSecret 'SDD_BPMN_KANEO_WRITE_TOKEN' -Prompt -Minimum 16
    $github=Get-BpmnProductSecret 'SDD_BPMN_GITHUB_TOKEN' -Prompt -Minimum 20
    if(@($gateway,$knowledge,$toolEvidence,$validator,$toolExec,$kaneo,$github|Sort-Object -CaseSensitive -Unique).Count -ne 7){throw 'Distinct service credentials are required.'}
    foreach($port in @(8087,8088,8089,8095)){
        if(-not (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue)){throw "Local dependency port $port unavailable."}
    }
    $request=[Net.HttpWebRequest][Net.WebRequest]::Create('http://127.0.0.1:8088/v1/models')
    $request.Proxy=$null;$request.AllowAutoRedirect=$false;$request.Timeout=15000
    $request.Headers.Add('Authorization','Bearer '+$gateway)
    try{
        $response=$request.GetResponse()
        try{$reader=New-Object IO.StreamReader($response.GetResponseStream());try{$catalog=$reader.ReadToEnd()|ConvertFrom-Json}finally{$reader.Dispose()}}finally{$response.Dispose()}
    }catch{throw 'Model catalog could not be independently confirmed.'}
    $agentRoles=@('analyst','architect','lead','developer','qa','sdet','devops','operations')
    $pins=@{};$profiles=@{}
    $maxTokens=[int]$manifest.maxOutputTokens
    if($maxTokens -lt 1024 -or $maxTokens -gt 8192){throw 'maxOutputTokens must be explicitly admitted (1024–8192).'}
    foreach($role in $agentRoles){
        $pin=$manifest.modelPins.$role
        $actual=@($catalog.data|Where-Object {$_.id -ceq $pin.profile})
        if($actual.Count -ne 1 -or $actual[0].capability -cne 'CHAT' -or $actual[0].revision -cne $pin.revision -or
           $actual[0].sha256 -cne $pin.sha256 -or [int]$actual[0].maxOutputTokens -lt $maxTokens){throw "Model admission mismatch for role $role"}
        $profiles[$role]=[string]$pin.profile
        $pins[$role]=@{profile=[string]$pin.profile;revision=[string]$pin.revision;sha256=[string]$pin.sha256}
    }
    . (Join-Path $PSScriptRoot 'product-session.ps1')
    $roleTokens=Get-BpmnProductSession -Create
    $humans=@{analyst='analyst-reviewer'}
    $grants=@{operator=@($TeamId);'analyst-reviewer'=@($TeamId)}
    $clients=@(
        @{id='operator';token=[string]$Session.operator;scope='demo';permissions=@('read','process:edit','projects:manage')},
        @{id='analyst-reviewer';token=[string]$Session.analyst;scope='demo';permissions=@('read','approve:analyst')}
    )
    foreach($role in $roleTokens.Keys){
        $id="$role-reviewer";$humans[$role]=$id;$grants[$id]=@($TeamId)
        $clients+=@{id=$id;token=[string]$roleTokens[$role];scope='demo';permissions=@('read',"approve:$role")}
    }
    # Restore the prior workspace knowledge duties, using existing separate service credentials.
    # Missing optional credentials leave the knowledge workspace readable, not editable.
    $editor=$env:SDD_KNOWLEDGE_WRITE_TOKEN
    $approver=$env:SDD_KNOWLEDGE_APPROVE_TOKEN
    $hasEditor=$editor -cmatch '^[!-~]{32,1024}$' -and $editor -cne $knowledge
    $hasApprover=$approver -cmatch '^[!-~]{32,1024}$' -and $approver -cne $knowledge
    if($hasEditor -and $hasApprover -and $editor -ceq $approver){throw 'Knowledge editor and approver credentials must be distinct.'}
    foreach($identity in $clients){
        $identity.permissions+=@('roles:read','knowledge:read')
        if($hasEditor -and $identity.id -ceq 'operator'){$identity.permissions+=@('knowledge:write')}
        if($hasApprover -and $identity.id -ceq 'architect-reviewer'){$identity.permissions+=@('knowledge:activate')}
    }
    if(@($clients.token|Sort-Object -CaseSensitive -Unique).Count -ne $clients.Count){throw 'Role credentials must be distinct.'}
    $product=@{
        scope='demo';teamId=$TeamId;projectId=[string]$manifest.projectId;service='calculator';query=[string]$manifest.query
        sandboxImageId=[string]$manifest.sandboxImageId;kaneo=$manifest.kaneo;github=$manifest.github;humans=$humans
        admissionPolicySha256=$policy;automaticDispatch=$true;modelPins=$pins
    }
    if($manifest.snapshotUpgradeFrom){
        if($manifest.snapshotUpgradeFrom -cnotmatch '^sha256:[a-f0-9]{64}$'){throw 'Invalid snapshot upgrade fingerprint.'}
        $product.snapshotUpgradeFrom=[string]$manifest.snapshotUpgradeFrom
        $product.snapshotModel=[string]$env:SDD_CODEX_MODEL
    }
    if($manifest.browserUpgradeFrom){
        if($manifest.browserUpgradeFrom -cnotmatch '^sha256:[a-f0-9]{64}$'){throw 'Invalid browser upgrade fingerprint.'}
        $product.browserUpgradeFrom=[string]$manifest.browserUpgradeFrom
    }
    return (@{
        orchestrator=@{
            scope='demo';'knowledge-endpoint'='http://127.0.0.1:8087';'knowledge-token'=$knowledge
            'gateway-endpoint'='http://127.0.0.1:8088';'gateway-token'=$gateway
            'tool-endpoint'='http://127.0.0.1:8089';'tool-evidence-token'=$toolEvidence;'artifact-validate-token'=$validator
            'validation-policy-sha256'=$policy;'search-mode'='lexical';'max-output-tokens'=$maxTokens;'timeout-seconds'=150
            'worker-enabled'=$false;profiles=$profiles
        }
        pilot=@{access=@{clients=$clients}}
        sdd=@{bpmn=@{authoring=@{'team-grants'=($grants|ConvertTo-Json -Compress -Depth 5)};product=@{
            enabled=$true;'source-commit'=$sha;config=($product|ConvertTo-Json -Compress -Depth 15);'kaneo-write-token'=$kaneo;'github-token'=$github;'sandbox-token'=$toolExec
        }}}
    }|ConvertTo-Json -Compress -Depth 20)
}
