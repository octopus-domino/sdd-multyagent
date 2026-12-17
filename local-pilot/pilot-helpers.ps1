# Shared by the Windows pilot and its BPMN update. No service is started on import.
function Test-Port([int]$Port) {
    $tcp = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $tcp.ConnectAsync('127.0.0.1', $Port)
        if (-not $task.Wait(600)) { return $false }
        return $tcp.Connected
    } catch { return $false }
    finally { $tcp.Dispose() }
}

# Loopback only, no redirect or proxy. Never print HTTP bodies or credentials.
function Request-Local([string]$Url, [string]$Method = 'GET', [string]$Token = '', [string]$Body = '') {
    $response = $null
    try {
        $uri = [Uri]$Url
        if ($uri.Scheme -ne 'http' -or $uri.Host -ne '127.0.0.1') { throw 'Loopback required.' }
        $request = [System.Net.HttpWebRequest][System.Net.WebRequest]::Create($uri)
        $request.Proxy = $null
        $request.KeepAlive = $false
        $request.AllowAutoRedirect = $false
        $request.Timeout = 4000
        $request.ReadWriteTimeout = 4000
        $request.Method = $Method
        if ($Token) { $request.Headers['Authorization'] = 'Bearer ' + $Token }
        if ($Method -eq 'POST') {
            $bytes = [Text.Encoding]::UTF8.GetBytes($Body)
            $request.ContentType = 'application/json'
            $request.ContentLength = $bytes.Length
            $stream = $request.GetRequestStream()
            try { $stream.Write($bytes, 0, $bytes.Length) } finally { $stream.Dispose() }
        }
        try { $response = $request.GetResponse() }
        catch [System.Net.WebException] {
            $response = $_.Exception.Response
            if ($null -eq $response) { return @{Code=0; Json=$null} }
        }
        $json = $null
        $reader = [System.IO.StreamReader]::new($response.GetResponseStream(), [Text.Encoding]::UTF8)
        try {
            $raw = $reader.ReadToEnd()
            try { $json = ConvertFrom-Json -InputObject $raw -ErrorAction Stop } catch {}
        } finally { $reader.Dispose() }
        return @{Code=[int]$response.StatusCode; Json=$json}
    } catch { return @{Code=0; Json=$null} }
    finally { if ($null -ne $response) { $response.Dispose() } }
}

function Test-Health([int]$Port, [string]$Path, [string]$Expected) {
    $r = Request-Local "http://127.0.0.1:$Port$Path"
    return ($r.Code -eq 200 -and $r.Json.status -ceq $Expected)
}

function Wait-Until([string]$Name, [scriptblock]$Probe) {
    $deadline = (Get-Date).AddSeconds(120)
    do {
        if (& $Probe) { Write-Host "PASS: $Name"; return }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $deadline)
    throw "$Name readiness not confirmed. Inspect logs; no automatic restart."
}

function Require-Token([string]$Name) {
    $v = [Environment]::GetEnvironmentVariable($Name, 'Process')
    if ($v -cnotmatch '^[!-~]{32,1024}$') { throw "Missing or invalid session token: $Name" }
}

function Test-Unauth([int]$Port, [string]$Path) {
    return ((Request-Local "http://127.0.0.1:$Port$Path" 'POST' '' '{}').Code -eq 401)
}

function Test-ExecutionAuth([int]$Port, [string]$Path, [string]$Token) {
    # Empty object is rejected before any execution, receipt or container creation.
    return ((Request-Local "http://127.0.0.1:$Port$Path" 'POST' $Token '{}').Code -eq 400)
}

function Read-Session([string[]]$Names) {
    if (-not (Test-Path -LiteralPath $secretFile -PathType Leaf)) { return }
    try {
        $secure = ConvertTo-SecureString (Get-Content -LiteralPath $secretFile -Raw).Trim()
        $plain = (New-Object System.Net.NetworkCredential('', $secure)).Password
        $saved = ConvertFrom-Json -InputObject $plain
        foreach ($name in $Names) {
            $value = $saved.$name
            if ($value -cnotmatch '^[!-~]{32,1024}$') { throw 'Invalid stored token.' }
            $current = [Environment]::GetEnvironmentVariable($name, 'Process')
            if ($current -and $current -cne $value) { throw "Token mismatch: $name" }
        }
        $model = [string]$saved.SDD_CODEX_MODEL
        if ($env:SDD_CODEX_MODEL -and $env:SDD_CODEX_MODEL -cne $model) { throw 'Model override mismatch.' }
        foreach ($name in $Names) {
            [Environment]::SetEnvironmentVariable($name, [string]$saved.$name, 'Process')
        }
        if ($model) { $env:SDD_CODEX_MODEL = $model }
    } catch { throw 'Saved session is invalid, belongs to another Windows user, or conflicts with current tokens. Do not rotate live credentials.' }
    finally { $plain = $null; $saved = $null; $secure = $null }
}

function Start-PilotAdapter([string]$root) {
        # Explicit opt-in under the previously admitted isolated Windows identity.
        # Do not inherit unrelated application credentials into the adapter process.
        $env:SDD_CODEX_PILOT_CONFIRM = 'PUBLIC_SYNTHETIC_ONLY'
        $info = New-Object System.Diagnostics.ProcessStartInfo
        $info.FileName = (Get-Command python.exe).Source
        $info.Arguments = '-u local-pilot\codex-adapter\adapter.py'
        $info.WorkingDirectory = $root
        $info.UseShellExecute = $false
        $info.EnvironmentVariables.Clear()
        foreach ($name in @('PATH','PATHEXT','SYSTEMROOT','WINDIR','COMSPEC','TEMP','TMP','TMPDIR',
                'USERPROFILE','APPDATA','LOCALAPPDATA','HOMEDRIVE','HOMEPATH','HOME','USERNAME','USER',
                'LOGNAME','LANG','LC_ALL','CODEX_HOME','SDD_CODEX_PILOT_CONFIRM','SDD_CODEX_ADAPTER_TOKEN','SDD_CODEX_MODEL')) {
            $value = [Environment]::GetEnvironmentVariable($name,'Process')
            if ($null -ne $value) { $info.EnvironmentVariables[$name] = $value }
        }
        if ($env:SDD_CODEX_MODEL -cmatch '^direct-[a-f0-9]{64}$') {
            foreach ($name in @('SDD_DIRECT_MODEL','SDD_DIRECT_SHA256','SDD_DIRECT_PORT','SDD_DIRECT_TOKEN')) {
                $value = [Environment]::GetEnvironmentVariable($name,'Process')
                if ($null -ne $value) { $info.EnvironmentVariables[$name] = $value }
            }
        }
        $process = [System.Diagnostics.Process]::Start($info)
        if ($null -eq $process) { throw 'Adapter launch not confirmed.' }
        Write-Host ('Codex Adapter PID: ' + $process.Id)
        $process.Dispose()
}
