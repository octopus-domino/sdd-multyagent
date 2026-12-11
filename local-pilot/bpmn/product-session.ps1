# Separate local synthetic role identities. DPAPI protects tokens at rest; not corporate IAM.
function Get-BpmnProductSession {
    param([switch]$Create)
    $roles=@('product','architect','lead','developer','peer','qa','sdet','devops','operations','security')
    $dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
    $file=Join-Path $dir 'bpmn-product-session.dpapi'
    if(-not (Test-Path -LiteralPath $file -PathType Leaf)){
        if(-not $Create){throw 'Product role session has not been prepared.'}
        $tokens=@{}
        $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
        try{
            foreach($role in $roles){
                $bytes=New-Object byte[] 32
                $rng.GetBytes($bytes)
                $tokens[$role]=([BitConverter]::ToString($bytes)).Replace('-','').ToLowerInvariant()
            }
        }finally{$rng.Dispose()}
        $encrypted=ConvertFrom-SecureString (ConvertTo-SecureString ($tokens|ConvertTo-Json -Compress) -AsPlainText -Force)
        New-Item -ItemType Directory -Force -Path $dir|Out-Null
        $handle=[IO.File]::Open($file,[IO.FileMode]::CreateNew)
        try{$raw=[Text.Encoding]::ASCII.GetBytes($encrypted);$handle.Write($raw,0,$raw.Length)}finally{$handle.Dispose()}
    }
    try{
        $plain=(New-Object Net.NetworkCredential('',(ConvertTo-SecureString ((Get-Content -LiteralPath $file -Raw).Trim())))).Password
        $value=ConvertFrom-Json -InputObject $plain
        $tokens=@{}
        foreach($role in $roles){
            $token=[string]$value.$role
            if($token -cnotmatch '^[a-f0-9]{64}$'){throw 'Invalid token'}
            $tokens[$role]=$token
        }
        if(@($tokens.Values|Sort-Object -CaseSensitive -Unique).Count -ne $roles.Count){throw 'Duplicate identities'}
        return $tokens
    }catch{throw 'Product DPAPI session invalid; do not overwrite existing credentials.'}
}
