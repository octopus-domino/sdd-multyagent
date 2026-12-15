[CmdletBinding()]
param([ValidateSet('operator','analyst','product','architect','lead','developer','peer','qa','sdet','devops','operations','security')][string]$Role='operator')
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'keycloak-session.ps1')
$name=if($Role -eq 'operator'){'operator'}else{$Role.ToLowerInvariant()+'-reviewer'}
$seed=Get-LocalRealmSeed
$key=New-Object byte[] 32
for($i=0;$i -lt 32;$i++){$key[$i]=[Convert]::ToByte($seed.Substring(2*$i,2),16)}
$hmac=New-Object Security.Cryptography.HMACSHA256
try{
    $hmac.Key=$key
    $bytes=$hmac.ComputeHash([Text.Encoding]::ASCII.GetBytes("password/$name"))
    Set-Clipboard -Value (([BitConverter]::ToString($bytes)).Replace('-','').ToLowerInvariant())
}finally{$hmac.Dispose()}
Write-Host "Local Keycloak login: $name. Password copied. Clear the clipboard after signing in."
