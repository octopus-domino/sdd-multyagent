# Shared helper. Dedicated BPMN tokens are stored encrypted by Windows DPAPI.
function Get-BpmnSession {
    param([switch]$Create)
    $dir=Join-Path $env:LOCALAPPDATA 'SDD-LocalPilot'
    $file=Join-Path $dir 'bpmn-session.dpapi'
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) {
        if (-not $Create) { throw 'BPMN session not prepared. Run deploy-bpmn-pilot.ps1 first.' }
        $rng=[System.Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $bytes=New-Object byte[] 32
            $rng.GetBytes($bytes)
            $operator=([BitConverter]::ToString($bytes)).Replace('-','').ToLowerInvariant()
            $rng.GetBytes($bytes)
            $analyst=([BitConverter]::ToString($bytes)).Replace('-','').ToLowerInvariant()
        } finally { $rng.Dispose() }
        $json=@{operator=$operator;analyst=$analyst}|ConvertTo-Json -Compress
        $secure=ConvertTo-SecureString $json -AsPlainText -Force
        $encrypted=ConvertFrom-SecureString $secure
        New-Item -ItemType Directory -Force -Path $dir|Out-Null
        $handle=[IO.File]::Open($file,[IO.FileMode]::CreateNew)
        try {
            $raw=[Text.Encoding]::ASCII.GetBytes($encrypted)
            $handle.Write($raw,0,$raw.Length)
        } finally {$handle.Dispose()}
    }
    try {
        $secure=ConvertTo-SecureString ((Get-Content -LiteralPath $file -Raw).Trim())
        $plain=(New-Object System.Net.NetworkCredential('', $secure)).Password
        $value=ConvertFrom-Json -InputObject $plain
        if ($value.operator -cnotmatch '^[a-f0-9]{64}$' -or $value.analyst -cnotmatch '^[a-f0-9]{64}$' -or $value.operator -ceq $value.analyst) {
            throw 'Invalid session'
        }
        return $value
    } catch {throw 'BPMN DPAPI session invalid. Do not overwrite credentials.'}
}
