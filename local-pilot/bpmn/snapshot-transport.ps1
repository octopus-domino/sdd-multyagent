# The same reviewed component digests are packaged in the orchestrator.
function Assert-SnapshotTarget([string]$Root) {
    $path=Join-Path $Root 'platform/orchestrator/src/main/resources/practice/snapshot-transport.json'
    $allowed=Get-Content -Raw -LiteralPath $path | ConvertFrom-Json
    $paths=@{adapter='local-pilot/codex-adapter/adapter.py';direct='local-pilot/codex-adapter/direct.py';gateway='local-pilot/codex-adapter/gateway.yml';protocol='platform/execution/protocol.py'}
    foreach ($key in $paths.Keys) {
        $hash=(Get-FileHash -LiteralPath (Join-Path $Root $paths[$key]) -Algorithm SHA256).Hash
        if ($hash -cnotin $allowed.$key) { throw "Unrecognized target $key. No services stopped." }
    }
    return $allowed
}

function Assert-SnapshotTransport([string]$Root, $Manifest, [string]$Model) {
    if ($Model -cnotmatch '^[A-Za-z0-9._-]{0,100}$') { throw 'Invalid Codex model name.' }
    $allowed=Assert-SnapshotTarget $Root
    $sha=[Security.Cryptography.SHA256]::Create()
    $known=@{}
    try {
        foreach ($kind in @('previousAdapter','mcpAdapter')) {
            foreach ($adapter in $allowed.$kind) {
                foreach ($gateway in $allowed.gateway) {
                    foreach ($protocol in $allowed.previousProtocol) {
                        $parts=@($adapter,$gateway,$protocol,'codex-cli-0.170.0-pilot1',$Model) -join '|'
                        $digest=([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($parts)))).Replace('-','').ToLowerInvariant()
                        $known[$digest]=$kind
                    }
                }
            }
        }
    } finally { $sha.Dispose() }
    $roles=@('analyst','architect','lead','developer','qa','sdet','devops','operations')
    $pins=@($Manifest.modelPins.PSObject.Properties)
    if ($pins.Count -ne $roles.Count) { throw 'Unexpected role count. No services stopped.' }
    $old=$null
    foreach ($role in $roles) {
        $pin=$Manifest.modelPins.$role
        if ($pin.profile -cne 'reasoning' -or $pin.revision -cne 'codex-cli-0.170.0-pilot1' -or $pin.sha256 -cnotmatch '^[a-f0-9]{64}$') {
            throw "Unexpected model pin for $role. No services stopped."
        }
        if ($old -and $pin.sha256 -cne $old) { throw "Mixed model fingerprints at $role. No services stopped." }
        $old=$pin.sha256
    }
    if (!$known.ContainsKey($old)) {
        $mode=if ($Model) {'explicit'} else {'default'}
        throw "Unknown predecessor. Source=$($Manifest.sourceCommit.Substring(0,12)) pin=$($old.Substring(0,12)) model=$mode. No services stopped."
    }
    Write-Host "PASS: snapshot predecessor $($known[$old]), 8 matching role pins. Target transport verified."
}
