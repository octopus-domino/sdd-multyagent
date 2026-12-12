function New-PilotKey {
    $random=[Security.Cryptography.RandomNumberGenerator]::Create()
    try{
        $data=New-Object byte[] 32
        $random.GetBytes($data)
        return ([BitConverter]::ToString($data)).Replace('-','').ToLowerInvariant()
    }finally{$random.Dispose()}
}
function Read-PilotKey([string]$Label,[int]$Minimum){
    $secure=Read-Host $Label -AsSecureString
    try {
        $value=(New-Object Net.NetworkCredential('', $secure)).Password
        if($value.Length -lt $Minimum -or $value -cnotmatch '^[!-~]{1,1024}$'){throw "Invalid credential for $Label"}
        return $value
    }finally{$secure.Dispose()}
}
function Save-PilotVault([string]$Path,[hashtable]$Values,[switch]$Replace){
    if(!$Replace -and (Test-Path -LiteralPath $Path)){throw 'Existing credentials must not be overwritten.'}
    $plain=$Values | ConvertTo-Json -Compress
    $secret=ConvertTo-SecureString $plain -AsPlainText -Force
    try{
        $encrypted=ConvertFrom-SecureString $secret
        $tmp="$Path.$([Guid]::NewGuid().ToString('N'))"
        [IO.File]::WriteAllText($tmp,$encrypted,[Text.Encoding]::ASCII)
        if($Replace -and (Test-Path -LiteralPath $Path)){[IO.File]::Replace($tmp,$Path,"$tmp.bak")}
        else{[IO.File]::Move($tmp,$Path)}
    }finally{$secret.Dispose()}
}
function Read-PilotVault([string]$Path){
    $secret=ConvertTo-SecureString ([IO.File]::ReadAllText($Path).Trim())
    try{return ((New-Object Net.NetworkCredential('', $secret)).Password|ConvertFrom-Json)}
    finally{$secret.Dispose()}
}
