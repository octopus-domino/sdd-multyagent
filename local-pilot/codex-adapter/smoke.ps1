
# Only for synthetic cloud pilot.
$ErrorActionPreference = 'Stop'
if (-not $env:SDD_CODEX_ADAPTER_TOKEN) { throw 'Set SDD_CODEX_ADAPTER_TOKEN in this session.' }
$headers = @{ Authorization = 'Bearer ' + $env:SDD_CODEX_ADAPTER_TOKEN }
$body = @{
    model = 'codex-chatgpt-pilot'
    stream = $false
    max_tokens = 1024
    messages = @(
        @{ role = 'system'; content = 'Return only valid JSON with title and requirements, no Markdown. Use Russian.' },
        @{ role = 'user'; content = 'Write five functional requirements for a toy calculator.' }
    )
} | ConvertTo-Json -Depth 10 -Compress
$params = @{
    Uri = 'http://127.0.0.1:8090/v1/chat/completions'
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
$response.usage | ConvertTo-Json
Write-Host 'PASS: actual adapter HTTP + Codex result + JSON parsing'
