# Local public verification keys only. Keep both signing keys off the pilot.
function Read-ApprovalKey([string]$Encoded) {
    $bytes=[Convert]::FromBase64String($Encoded)
    if($bytes.Length -ne 44 -or [BitConverter]::ToString($bytes,0,12) -cne '30-2A-30-05-06-03-2B-65-70-03-21-00'){
        throw 'Expected Ed25519 public key in DER SPKI Base64.'
    }
    return [Convert]::ToBase64String($bytes)
}

function Initialize-HandoffPolicy {
    $file=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot\approval-keys.json'
    if(Test-Path -LiteralPath $file -PathType Leaf){
        $policy=[IO.File]::ReadAllText($file,[Text.Encoding]::UTF8)|ConvertFrom-Json
        foreach($key in $policy.PSObject.Properties.Name){
            if($key -cnotin @('ci','external')){throw 'Only ci and external public keys are permitted.'}
        }
        $env:SDD_HANDOFF_PUBLIC_KEY=Read-ApprovalKey $policy.ci
        $env:SDD_HANDOFF_EXTERNAL_KEY=if($policy.external){Read-ApprovalKey $policy.external}else{$null}
    }
    if($env:SDD_HANDOFF_PUBLIC_KEY){$env:SDD_HANDOFF_PUBLIC_KEY=Read-ApprovalKey $env:SDD_HANDOFF_PUBLIC_KEY}
    if($env:SDD_HANDOFF_EXTERNAL_KEY){
        $env:SDD_HANDOFF_EXTERNAL_KEY=Read-ApprovalKey $env:SDD_HANDOFF_EXTERNAL_KEY
        if(!$env:SDD_HANDOFF_PUBLIC_KEY -or $env:SDD_HANDOFF_EXTERNAL_KEY -ceq $env:SDD_HANDOFF_PUBLIC_KEY){
            throw 'External review requires a second, independent public key.'
        }
    }
    if($env:SDD_HANDOFF_REQUIRED_RUNS -and !$env:SDD_HANDOFF_PUBLIC_KEY){throw 'Required handoff has no CI public key.'}
    if(!$env:SDD_HANDOFF_PUBLIC_KEY){
        Write-Host 'Git handoff disabled. No CI verification key configured.'
    }elseif($env:SDD_HANDOFF_EXTERNAL_KEY){
        Write-Host 'Git handoff and independent external approval keys loaded.'
    }else{
        Write-Host 'Git handoff enabled. External approval key not configured.'
    }
}
