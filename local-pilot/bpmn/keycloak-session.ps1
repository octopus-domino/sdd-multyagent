# Windows PowerShell 5.1. This file is dot-sourced only by local pilot scripts.
function Get-LocalRealmSeed {
    param([switch]$Create)
    $path=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\keycloak-local.dpapi'
    if(!(Test-Path -LiteralPath $path)){
        if(!$Create){throw 'Local Keycloak has not been provisioned.'}
        New-Item -ItemType Directory -Force -Path (Split-Path $path)|Out-Null
        $bytes=New-Object byte[] 32
        $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
        try{$rng.GetBytes($bytes)}finally{$rng.Dispose()}
        $raw=([BitConverter]::ToString($bytes)).Replace('-','').ToLowerInvariant()
        $secure=ConvertTo-SecureString $raw -AsPlainText -Force
        $data=[Text.Encoding]::ASCII.GetBytes((ConvertFrom-SecureString $secure))
        $handle=[IO.File]::Open($path,[IO.FileMode]::CreateNew)
        try{$handle.Write($data,0,$data.Length)}finally{$handle.Dispose()}
    }
    $secret=ConvertTo-SecureString ([IO.File]::ReadAllText($path))
    $seed=(New-Object System.Net.NetworkCredential('', $secret)).Password
    if($seed -cnotmatch '^[a-f0-9]{64}$'){throw 'Invalid DPAPI seed for the local realm.'}
    return $seed
}

function Test-LocalRealmInput {
    # Use a public test vector before building, without reading or creating any DPAPI file.
    $OutputEncoding=[Text.Encoding]::ASCII
    $result=('0123456789abcdef' * 4) | & python.exe -B (Join-Path $PSScriptRoot 'local_keycloak.py') check-input
    if($LASTEXITCODE -ne 0 -or $result -cne 'PASS: Keycloak input transport'){throw 'Keycloak stdin check failed before build.'}
    Write-Host $result
}

function Start-LocalRealm {
    param([switch]$CheckOnly)
    $OutputEncoding=[Text.Encoding]::ASCII
    $seed=Get-LocalRealmSeed -Create
    $result=$seed | & python.exe -B (Join-Path $PSScriptRoot 'local_keycloak.py') start
    if($LASTEXITCODE -ne 0 -or !$result){throw 'Keycloak preflight failed. Existing runtime not stopped.'}
    $settings=$result|ConvertFrom-Json
    if(@($settings.bindings.Split(',')).Count -ne 12 -or $settings.publicKey -cnotmatch '^[a-zA-Z0-9+/]{300,1024}={0,2}$'){
        throw 'Invalid local Keycloak bootstrap response.'
    }
    if($CheckOnly){
        Write-Host 'PASS: Keycloak PKCE login, subjects and API roles for all 12 local accounts.'
        return
    }
    $env:SDD_KEYCLOAK_ISSUER='http://127.0.0.1:5190/realms/sdd'
    $env:SDD_KEYCLOAK_BINDINGS=$settings.bindings
    $env:SDD_KEYCLOAK_LOCAL_KEY=$settings.publicKey
    $env:SDD_KEYCLOAK_LOCAL='true'
    Write-Host 'PASS: local Keycloak discovery and authorization code flow with PKCE.'
}

function Test-LocalRuntime {
    $check=Join-Path $PSScriptRoot 'check-bpmn-runtime.py'
    if($env:SDD_KEYCLOAK_LOCAL -ceq 'true'){
        $OutputEncoding=[Text.Encoding]::ASCII
        Get-LocalRealmSeed | & python.exe -B $check
    }else{
        & python.exe -B $check
    }
    if($LASTEXITCODE -ne 0){throw 'BPMN HTTP acceptance failed. Do not start a product run.'}
}
