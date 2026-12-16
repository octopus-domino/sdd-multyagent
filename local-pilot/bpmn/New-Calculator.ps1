#requires -Version 5.1
[CmdletBinding()]
param(
    [ValidatePattern('^[A-Z][A-Z0-9]{2,7}$')][string]$Key='CALC7',
    [ValidateSet('Preview','Prepare','Start','Restore')][string]$Action='Preview',
    [string]$ProductManifest=''
)
$ErrorActionPreference='Stop'
$Key=$Key.ToUpperInvariant()
$root=(Resolve-Path "$PSScriptRoot\..\..").Path
$base=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
$pointer=Join-Path $base 'last-product-manifest.txt'
$folder=Join-Path $base "calculator-runs\$Key"
$candidate=Join-Path $folder 'product.json'
$journal=Join-Path $folder 'run.json'
$program=Join-Path $PSScriptRoot 'calculator_run.py'
. "$PSScriptRoot\product-config.ps1"
. "$PSScriptRoot\session.ps1"
. "$PSScriptRoot\refresh-stack.ps1"
function Invoke-CalculatorPhase([string]$Phase) {
    & python.exe -I -B -X utf8 $program $Phase $folder $Key $source
    if($LASTEXITCODE -ne 0){throw "Calculator $Phase failed. Resume with the same -Key $Key."}
}
function Invoke-CalculatorOperator([string]$Phase) {
    $auth=Invoke-RestMethod -Uri 'http://127.0.0.1:5180/v1/auth/config' -MaximumRedirection 0 -TimeoutSec 5
    if($auth.mode -ceq 'keycloak'){
        if($auth.issuer -cne 'http://127.0.0.1:5190/realms/sdd' -or $auth.clientId -cne 'sdd-workspace'){
            throw 'Unexpected Keycloak configuration.'
        }
        . "$PSScriptRoot\keycloak-session.ps1"
        $OutputEncoding=[Text.Encoding]::ASCII
        Get-LocalRealmSeed | & python.exe -I -B -X utf8 $program $Phase $folder $Key $source --local-sso
        if($LASTEXITCODE -ne 0){throw "Calculator $Phase failed. Resume with the same -Key $Key."}
        Write-Host 'Open http://127.0.0.1:5180/bpmn-pilot.html and sign in as operator.'
        return
    }
    if($auth.mode -cne 'pilot'){throw 'Unknown authentication mode.'}
    $operatorSession=Get-BpmnSession
    $env:SDD_BPMN_OPERATOR_TOKEN=[string]$operatorSession.operator
    try { Invoke-CalculatorPhase $Phase }
    finally { Remove-Item Env:SDD_BPMN_OPERATOR_TOKEN -ErrorAction SilentlyContinue }
    & "$PSScriptRoot\copy-bpmn-token.ps1" -Role operator
    Write-Host 'Open http://127.0.0.1:5180/bpmn-pilot.html'
}
$prior=@{}
foreach($name in @('SDD_LOCAL_INFRA','KANEO_API_KEY','SDD_BPMN_KANEO_WRITE_TOKEN','SDD_BPMN_GITHUB_TOKEN','SDD_BPMN_OPERATOR_TOKEN')){
    $prior[$name]=[Environment]::GetEnvironmentVariable($name,'Process')
}
Push-Location $root
$lock=$null
try{
    $current=if(Test-Path -LiteralPath $pointer){[IO.File]::ReadAllText($pointer).Trim()}else{$ProductManifest}
    if(!$current){throw 'Use -ProductManifest with your existing pilot manifest path.'}
    if($Action -ne 'Preview'){
        $lock=[IO.File]::Open((Join-Path $base 'calculator-run.lock'),'OpenOrCreate','ReadWrite','None')
    }
    $source=if(Test-Path -LiteralPath $journal){([IO.File]::ReadAllText($journal)|ConvertFrom-Json).source}elseif($ProductManifest){$ProductManifest}else{$current}
    $source=(Resolve-Path -LiteralPath $source).Path
    if($current -ne $source -and $current -ne $candidate){throw 'Another pilot is selected. Restore it first.'}
    $config=Read-PilotManifest $source
    Assert-BpmnProductTarget $config $config.teamId
    if($Action -eq 'Start'){
        if($current -ne $candidate){throw 'Run Prepare first.'}
        Invoke-CalculatorOperator 'start'
        return
    }
    $env:SDD_LOCAL_INFRA='podman'
    if($Action -ne 'Preview'){
        $branch=(& git.exe branch --show-current)
        if($LASTEXITCODE -ne 0 -or $branch -cnotin @('candidate/bpmn-product-runtime-p0','main','feature/independent-sdlc-controls')){throw 'Use the pilot candidate, independent SDLC controls or main checkout.'}
        if(@(& git.exe status --porcelain --untracked-files=no).Count -or $LASTEXITCODE -ne 0){throw 'Tracked sources changed.'}
        Get-Command python.exe,mvn.cmd,java.exe,node.exe,npm.cmd,codex.cmd | Out-Null
        Assert-RefreshIdle
    }
    if($Action -eq 'Restore'){
        if(!(Test-Path -LiteralPath $journal) -or !(Test-Path -LiteralPath $candidate)){throw 'No matching active pilot to restore.'}
        & "$PSScriptRoot\restart-bpmn-pilot.ps1" -ProductManifest $source
        Write-Host 'Previous pilot profile restored. Both runs retained.'
        return
    }
    if($Action -eq 'Prepare' -and $current -eq $candidate -and (Test-Port 5180)){
        Invoke-CalculatorOperator 'passport'
        return
    }
    foreach($name in @('KANEO_API_KEY','SDD_BPMN_KANEO_WRITE_TOKEN','SDD_BPMN_GITHUB_TOKEN')){
        [Environment]::SetEnvironmentVariable($name,(Get-BpmnProductSecret $name -Prompt -Minimum 16),'Process')
    }
    if($env:KANEO_API_KEY -ceq $env:SDD_BPMN_KANEO_WRITE_TOKEN){throw 'Use separate read and write keys.'}
    if($Action -eq 'Preview'){Invoke-CalculatorPhase 'preview';return}
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    Invoke-CalculatorPhase 'prepare'
    & "$PSScriptRoot\restart-bpmn-pilot.ps1" -ProductManifest $candidate
    Invoke-CalculatorOperator 'passport'
    Write-Host "Prepared. Start agents with -Action Start -Key $Key"
} finally {
    foreach($name in $prior.Keys){[Environment]::SetEnvironmentVariable($name,$prior[$name],'Process')}
    if($lock){$lock.Dispose()}
    Pop-Location
}
