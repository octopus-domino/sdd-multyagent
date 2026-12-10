
# Explicit read-only probe against Kaneo v2.50.0 documented API. No model or task updates.
param([Parameter(Mandatory=$true)][string]$TaskId)
$ErrorActionPreference = 'Stop'
if ($TaskId -notmatch '^[A-Za-z0-9_-]{1,128}$') { throw 'Invalid task ID.' }
if (-not $env:KANEO_API_KEY) { throw 'Set KANEO_API_KEY locally. Do not share it.' }
$params = @{
    Uri = "http://127.0.0.1:8095/api/task/$TaskId"
    Method = 'Get'
    Headers = @{Authorization = 'Bearer ' + $env:KANEO_API_KEY}
    TimeoutSec = 20
    MaximumRedirection = 0
}
$raw = Invoke-WebRequest -UseBasicParsing @params
$result = [System.Text.Encoding]::UTF8.GetString($raw.RawContentStream.ToArray()) | ConvertFrom-Json
$result | ConvertTo-Json -Depth 20
