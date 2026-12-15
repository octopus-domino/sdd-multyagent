$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'snapshot-transport.ps1')
$root=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$data=Get-Content -Raw -LiteralPath (Join-Path $PSScriptRoot 'product-manifest.example.json') | ConvertFrom-Json
$data.sourceCommit='1e0afbc'+'0'*33
function Set-TestPins([string]$Digest) {
    foreach ($entry in $data.modelPins.PSObject.Properties) {
        $entry.Value.profile='reasoning'
        $entry.Value.revision='codex-cli-0.170.0-pilot1'
        $entry.Value.sha256=$Digest
    }
}
function Expect-Rejection([string]$Reason,[string]$Model) {
    try { Assert-SnapshotTransport $root $data $Model }
    catch {
        if (!$_.Exception.Message.StartsWith($Reason)) { throw }
        return
    }
    throw "Expected rejection: $Reason"
}
foreach ($pin in @(
    '32b6387e749f8d65e0077bb915abaf94be030b7e6b53994a9a719d0e0d89d93e',
    'c8a49c6cc736996e3724e759cbe66d52c00f4f1f9ad42a9285da188e4938be90',
    '2c41453b82e4c0814fc67d5952c1301297e6fd3b65f2387f877031a1e01aa2e8'
)) {
    Set-TestPins $pin
    Assert-SnapshotTransport $root $data ''
    Expect-Rejection 'Unknown predecessor' 'changed'
}
$data.modelPins.qa.sha256='f'*64
Expect-Rejection 'Mixed model' ''
Set-TestPins ('a'*64)
Expect-Rejection 'Unknown predecessor' ''
$data.modelPins.qa.revision='other'
Expect-Rejection 'Unexpected model pin' ''
Write-Host 'PASS: predecessor compatibility and fail-closed checks'
