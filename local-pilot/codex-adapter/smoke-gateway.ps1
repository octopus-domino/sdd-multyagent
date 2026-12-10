
# Only for synthetic cloud pilot.
$ErrorActionPreference = 'Stop'
if (-not $env:SDD_GATEWAY_CHAT_TOKEN) { throw 'Set SDD_GATEWAY_CHAT_TOKEN in this session.' }
$headers = @{ Authorization = 'Bearer ' + $env:SDD_GATEWAY_CHAT_TOKEN }
$body = @{
    model = 'reasoning'
    stream = $false
    max_tokens = 1024
    messages = @(
        @{ role = 'system'; content = 'Return only valid JSON with title and requirements, no Markdown. Use Russian.' },
        @{ role = 'user'; content = 'Write five functional requirements for a toy calculator.' }
    )
} | ConvertTo-Json -Depth 10 -Compress
$params = @{
    Uri = 'http://127.0.0.1:8088/v1/chat/completions'
    Method = 'Post'
    Headers = $headers
    ContentType = 'application/json; charset=utf-8'
    Body = [System.Text.Encoding]::UTF8.GetBytes($body)
    TimeoutSec = 145
}
$raw = Invoke-WebRequest -UseBasicParsing @params
$response = [System.Text.Encoding]::UTF8.GetString($raw.RawContentStream.ToArray()) | ConvertFrom-Json
if ($response.choices[0].finish_reason -ne 'stop') { throw 'Unconfirmed completion.' }
$result = $response.choices[0].message.content | ConvertFrom-Json
if (-not $result.title -or $result.requirements.Count -ne 5) { throw 'Unexpected result structure.' }
$result | ConvertTo-Json -Depth 10
$revision = $raw.Headers['X-Model-Revision']
$digest = $raw.Headers['X-Model-Sha256']
if ($revision -ne $env:SDD_CODEX_PROFILE_REVISION -or $digest -ne $env:SDD_CODEX_PROFILE_SHA256) { throw 'Gateway profile metadata mismatch.' }
Write-Host ('Profile revision: ' + $revision)
Write-Host 'Usage is logged by the adapter, not returned by the existing Java gateway.'
Write-Host 'PASS: Model Gateway + real Codex Adapter + JSON + profile metadata'
