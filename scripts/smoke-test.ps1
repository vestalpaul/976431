param(
    [string]$ApkPath = "",
    [string]$PackageName = "com.schwabquant.app",
    [string]$ExpectedVersionName = "",
    [int]$ExpectedVersionCode = 0,
    [string]$DeviceSerial = "",
    [string]$TargetIp = "",
    [string]$IpLibraryPath = "",
    [int]$ScanPortStart = 30000,
    [int]$ScanPortEnd = 60999,
    [int]$ScanBatchSize = 512,
    [int]$ScanTimeoutMs = 250,
    [int]$SettleSeconds = 5
)

$ErrorActionPreference = "Continue"
$DefaultWirelessIp = "100.119.136.51"
if ([string]::IsNullOrWhiteSpace($IpLibraryPath)) {
    $IpLibraryPath = Join-Path $PSScriptRoot "adb-ip-library.json"
}

function Test-ValidIpv4 {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) { return $false }
    $trimmed = $Value.Trim()
    $parsed = $null
    if (-not [System.Net.IPAddress]::TryParse($trimmed, [ref]$parsed)) { return $false }
    return ($parsed.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork -and $parsed.ToString() -eq $trimmed)
}

function Read-IpLibrary {
    param([string]$Path, [string]$FallbackDefaultIp)
    $addresses = New-Object System.Collections.Generic.List[string]
    $lastKnownPorts = @{}
    $defaultIp = $FallbackDefaultIp

    if (Test-Path $Path) {
        try {
            $raw = Get-Content -Path $Path -Raw -Encoding UTF8
            $data = $raw | ConvertFrom-Json
            if ($data) {
                if ($data.PSObject.Properties["defaultIp"] -and (Test-ValidIpv4 ([string]$data.defaultIp))) {
                    $defaultIp = ([string]$data.defaultIp).Trim()
                }
                if ($data.PSObject.Properties["addresses"] -and $null -ne $data.addresses) {
                    foreach ($entry in @($data.addresses)) {
                        $candidate = ([string]$entry).Trim()
                        if ((Test-ValidIpv4 $candidate) -and -not $addresses.Contains($candidate)) {
                            $addresses.Add($candidate)
                        }
                    }
                }
                if ($data.PSObject.Properties["lastKnownPorts"] -and $null -ne $data.lastKnownPorts) {
                    foreach ($prop in $data.lastKnownPorts.PSObject.Properties) {
                        $keyIp = $prop.Name.Trim()
                        [int]$parsedPort = 0
                        if ((Test-ValidIpv4 $keyIp) -and [int]::TryParse([string]$prop.Value, [ref]$parsedPort) -and $parsedPort -ge 1 -and $parsedPort -le 65535) {
                            $lastKnownPorts[$keyIp] = $parsedPort
                        }
                    }
                }
            }
        }
        catch {
            Write-Host "      WARN: Failed to parse IP library '$Path' ($($_.Exception.Message)); falling back to default IP '$FallbackDefaultIp'." -ForegroundColor Yellow
        }
    }

    if (-not $addresses.Contains($defaultIp)) {
        $addresses.Insert(0, $defaultIp)
    }

    return [PSCustomObject]@{
        DefaultIp      = $defaultIp
        Addresses      = $addresses
        LastKnownPorts = $lastKnownPorts
    }
}

function Save-IpLibrary {
    param([string]$Path, $Library)
    $parentDir = Split-Path -Parent $Path
    if (-not [string]::IsNullOrWhiteSpace($parentDir) -and -not (Test-Path $parentDir)) {
        New-Item -ItemType Directory -Path $parentDir -Force | Out-Null
    }

    $orderedPorts = [ordered]@{}
    foreach ($key in ($Library.LastKnownPorts.Keys | Sort-Object)) {
        $orderedPorts[$key] = [int]$Library.LastKnownPorts[$key]
    }

    $payload = [ordered]@{
        defaultIp      = [string]$Library.DefaultIp
        addresses      = [string[]]@($Library.Addresses)
        lastKnownPorts = $orderedPorts
    }
    $json = ($payload | ConvertTo-Json -Depth 4) + "`n"
    [System.IO.File]::WriteAllText($Path, $json, [System.Text.UTF8Encoding]::new($false))
}

function Register-UsedIp {
    param([string]$Path, $Library, [string]$Ip, [int]$Port = 0)
    $trimmedIp = $Ip.Trim()
    if (-not (Test-ValidIpv4 $trimmedIp)) { return }

    $changed = $false
    if (-not $Library.Addresses.Contains($trimmedIp)) {
        $Library.Addresses.Add($trimmedIp)
        Write-Host "      Added new IP '$trimmedIp' to ADB library: $Path" -ForegroundColor Green
        $changed = $true
    }
    if ($Port -ge 1 -and $Port -le 65535) {
        if (-not $Library.LastKnownPorts.ContainsKey($trimmedIp) -or [int]$Library.LastKnownPorts[$trimmedIp] -ne $Port) {
            $Library.LastKnownPorts[$trimmedIp] = $Port
            $changed = $true
        }
    }
    if ($changed -or -not (Test-Path $Path)) {
        Save-IpLibrary -Path $Path -Library $Library
    }
}

function Get-CandidateIps {
    param($Library, [string]$PreferredIp)
    $ordered = New-Object System.Collections.Generic.List[string]
    if (-not [string]::IsNullOrWhiteSpace($PreferredIp) -and (Test-ValidIpv4 $PreferredIp)) {
        $ordered.Add($PreferredIp.Trim())
    }
    if ((Test-ValidIpv4 $Library.DefaultIp) -and -not $ordered.Contains($Library.DefaultIp)) {
        $ordered.Add($Library.DefaultIp)
    }
    foreach ($addr in $Library.Addresses) {
        if ((Test-ValidIpv4 $addr) -and -not $ordered.Contains($addr)) {
            $ordered.Add($addr)
        }
    }
    return @($ordered.ToArray())
}

function Get-AdbDeviceState {
    param([string]$AdbExe)
    $raw = @(& $AdbExe devices)
    $active = @($raw | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { $_.Split("`t")[0] })
    return [PSCustomObject]@{
        RawLines      = $raw
        ActiveSerials = $active
    }
}

function Get-MdnsAdbEndpoints {
    param([string]$AdbExe)
    $endpoints = New-Object System.Collections.Generic.List[object]
    $lines = @(& $AdbExe mdns services 2>$null)
    foreach ($line in $lines) {
        if ($line -match '_adb-tls-connect\._tcp\s+(\d{1,3}(?:\.\d{1,3}){3}):(\d+)\s*$') {
            $epIp = $Matches[1]
            $epPort = [int]$Matches[2]
            if ((Test-ValidIpv4 $epIp) -and $epPort -ge 1 -and $epPort -le 65535) {
                $endpoints.Add([PSCustomObject]@{
                    Ip       = $epIp
                    Port     = $epPort
                    Endpoint = "${epIp}:${epPort}"
                })
            }
        }
    }
    return @($endpoints.ToArray())
}

function Invoke-AdbConnectVerified {
    param([string]$AdbExe, [string]$Endpoint, [int]$TimeoutMs = 6000)
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $AdbExe
    $psi.Arguments = "connect $Endpoint"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true

    $proc = [System.Diagnostics.Process]::new()
    $proc.StartInfo = $psi
    $outText = ""
    $errText = ""
    $timedOut = $false

    try {
        [void]$proc.Start()
        $outTask = $proc.StandardOutput.ReadToEndAsync()
        $errTask = $proc.StandardError.ReadToEndAsync()
        if ($proc.WaitForExit($TimeoutMs)) {
            $outText = $outTask.GetAwaiter().GetResult()
            $errText = $errTask.GetAwaiter().GetResult()
        }
        else {
            $timedOut = $true
            try { $proc.Kill() } catch {}
        }
    }
    finally {
        $proc.Dispose()
    }

    $combined = ($outText + "`n" + $errText).Trim()
    $state = Get-AdbDeviceState -AdbExe $AdbExe
    if ($state.ActiveSerials -contains $Endpoint) {
        return [PSCustomObject]@{
            Connected    = $true
            Unauthorized = $false
            Output       = $combined
        }
    }

    $unauthorized = $false
    if (($state.RawLines | Where-Object { $_ -match "^$([regex]::Escape($Endpoint))\tunauthorized$" }) -or
        ($combined -match "failed to authenticate|unauthorized")) {
        $unauthorized = $true
    }
    elseif (-not $timedOut -and ($state.RawLines | Where-Object { $_ -match "^$([regex]::Escape($Endpoint))\toffline$" })) {
        & $AdbExe disconnect $Endpoint 2>$null | Out-Null
    }
    elseif ($timedOut) {
        & $AdbExe disconnect $Endpoint 2>$null | Out-Null
    }

    return [PSCustomObject]@{
        Connected    = $false
        Unauthorized = $unauthorized
        Output       = $combined
    }
}

function Test-TcpPortOpen {
    param([string]$Ip, [int]$Port, [int]$TimeoutMs = 250)
    $parsedIp = [System.Net.IPAddress]::Parse($Ip)
    $sock = [System.Net.Sockets.Socket]::new(
        [System.Net.Sockets.AddressFamily]::InterNetwork,
        [System.Net.Sockets.SocketType]::Stream,
        [System.Net.Sockets.ProtocolType]::Tcp
    )
    try {
        $ar = $sock.BeginConnect($parsedIp, $Port, $null, $null)
        if ($ar.AsyncWaitHandle.WaitOne($TimeoutMs, $false)) {
            $sock.EndConnect($ar)
            return $true
        }
        return $false
    }
    catch {
        return $false
    }
    finally {
        $sock.Dispose()
    }
}

function Find-AdbOnIp {
    param(
        [string]$AdbExe,
        [string]$Ip,
        [int]$LastKnownPort,
        [int]$PortStart,
        [int]$PortEnd,
        [int]$BatchSize,
        [int]$TimeoutMs
    )
    $probed = New-Object System.Collections.Generic.HashSet[int]
    $quickPorts = New-Object System.Collections.Generic.List[int]
    if ($LastKnownPort -ge 1 -and $LastKnownPort -le 65535) {
        $quickPorts.Add($LastKnownPort)
    }
    if (-not $quickPorts.Contains(5555)) {
        $quickPorts.Add(5555)
    }

    foreach ($qp in $quickPorts) {
        [void]$probed.Add($qp)
        if (Test-TcpPortOpen -Ip $Ip -Port $qp -TimeoutMs ([Math]::Max($TimeoutMs, 400))) {
            $ep = "${Ip}:${qp}"
            Write-Host "      Open port $ep detected; trying adb connect..." -ForegroundColor Gray
            $res = Invoke-AdbConnectVerified -AdbExe $AdbExe -Endpoint $ep
            if ($res.Connected) {
                return [PSCustomObject]@{ Found = $true; Endpoint = $ep; Port = $qp; Unauthorized = $false }
            }
            if ($res.Unauthorized) {
                Write-Host "      Device at $ep responded but is unauthorized (check phone prompt / re-pair)." -ForegroundColor Yellow
            }
        }
    }

    if ($PortStart -lt 1) { $PortStart = 1 }
    if ($PortEnd -gt 65535) { $PortEnd = 65535 }
    if ($PortStart -gt $PortEnd) {
        return [PSCustomObject]@{ Found = $false; Endpoint = ""; Port = 0; Unauthorized = $false }
    }
    if ($BatchSize -lt 1) { $BatchSize = 256 }
    if ($TimeoutMs -lt 50) { $TimeoutMs = 250 }

    Write-Host "      Scanning $Ip (ports $PortStart-$PortEnd)..." -ForegroundColor Gray
    $parsedIp = [System.Net.IPAddress]::Parse($Ip)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $sawUnauthorized = $false

    for ($base = $PortStart; $base -le $PortEnd; $base += $BatchSize) {
        $upper = [Math]::Min($base + $BatchSize - 1, $PortEnd)
        $pending = New-Object System.Collections.Generic.List[object]
        $openPorts = New-Object System.Collections.Generic.List[int]

        for ($port = $base; $port -le $upper; $port++) {
            if ($probed.Contains($port)) { continue }
            $sock = [System.Net.Sockets.Socket]::new(
                [System.Net.Sockets.AddressFamily]::InterNetwork,
                [System.Net.Sockets.SocketType]::Stream,
                [System.Net.Sockets.ProtocolType]::Tcp
            )
            try {
                $ar = $sock.BeginConnect($parsedIp, $port, $null, $null)
                $pending.Add(@{ Socket = $sock; Result = $ar; Port = $port })
            }
            catch {
                $sock.Dispose()
            }
        }

        $deadlineMs = $sw.ElapsedMilliseconds + $TimeoutMs
        $remaining = $pending
        while ($remaining.Count -gt 0 -and $sw.ElapsedMilliseconds -lt $deadlineMs) {
            $stillWaiting = New-Object System.Collections.Generic.List[object]
            foreach ($item in $remaining) {
                if ($item.Result.IsCompleted) {
                    try {
                        $item.Socket.EndConnect($item.Result)
                        $openPorts.Add($item.Port)
                    }
                    catch {}
                    finally {
                        $item.Socket.Dispose()
                    }
                }
                else {
                    $stillWaiting.Add($item)
                }
            }
            $remaining = $stillWaiting
            if ($remaining.Count -gt 0) {
                Start-Sleep -Milliseconds 10
            }
        }
        foreach ($item in $remaining) {
            $item.Socket.Dispose()
        }

        if ($openPorts.Count -gt 0) {
            $openPorts.Sort()
            foreach ($op in $openPorts) {
                $ep = "${Ip}:${op}"
                Write-Host "      Open port $ep detected; trying adb connect..." -ForegroundColor Gray
                $res = Invoke-AdbConnectVerified -AdbExe $AdbExe -Endpoint $ep
                if ($res.Connected) {
                    return [PSCustomObject]@{ Found = $true; Endpoint = $ep; Port = $op; Unauthorized = $false }
                }
                if ($res.Unauthorized) {
                    $sawUnauthorized = $true
                    Write-Host "      Device at $ep responded but is unauthorized (check phone prompt / re-pair)." -ForegroundColor Yellow
                }
            }
        }
    }

    return [PSCustomObject]@{ Found = $false; Endpoint = ""; Port = 0; Unauthorized = $sawUnauthorized }
}

function Get-InstalledVersion {
    param([string]$AdbExe, [string]$Serial, [string]$Pkg)
    $dump = & $AdbExe -s $Serial shell dumpsys package $Pkg 2>$null
    $vCode = ($dump | Select-String -Pattern "versionCode=(\d+)" | Select-Object -First 1)
    $vName = ($dump | Select-String -Pattern "versionName=([^\s]+)" | Select-Object -First 1)
    if ($vCode -and $vName) {
        return [PSCustomObject]@{
            Code = [int]$vCode.Matches[0].Groups[1].Value
            Name = $vName.Matches[0].Groups[1].Value
        }
    }
    return $null
}

# 0. Auto-resolve version from version.properties when omitted/blank/non-positive
if ([string]::IsNullOrWhiteSpace($ExpectedVersionName) -or $ExpectedVersionCode -le 0) {
    $verPropsPath = Join-Path $PSScriptRoot "..\version.properties"
    if (-not (Test-Path $verPropsPath)) {
        Write-Error "version.properties not found at '$verPropsPath'. Pass -ExpectedVersionName and -ExpectedVersionCode explicitly."
        exit 1
    }
    $verProps = @{}
    foreach ($line in Get-Content -Path $verPropsPath -Encoding UTF8) {
        if ($line -match '^\s*([A-Za-z0-9_]+)\s*=\s*(.+?)\s*$') {
            $verProps[$Matches[1]] = $Matches[2].Trim()
        }
    }
    foreach ($reqKey in @("VERSION_MAJOR", "VERSION_MINOR", "VERSION_PATCH", "VERSION_CODE")) {
        if (-not $verProps.ContainsKey($reqKey) -or [string]::IsNullOrWhiteSpace($verProps[$reqKey])) {
            Write-Error "Missing required key '$reqKey' in '$verPropsPath'."
            exit 1
        }
    }
    [int]$vMajor = 0
    [int]$vMinor = 0
    [int]$vPatch = 0
    [int]$vCode = 0
    if (-not ([int]::TryParse($verProps["VERSION_MAJOR"], [ref]$vMajor) -and
              [int]::TryParse($verProps["VERSION_MINOR"], [ref]$vMinor) -and
              [int]::TryParse($verProps["VERSION_PATCH"], [ref]$vPatch) -and
              [int]::TryParse($verProps["VERSION_CODE"], [ref]$vCode))) {
        Write-Error "Invalid integer value in '$verPropsPath'."
        exit 1
    }
    if ([string]::IsNullOrWhiteSpace($ExpectedVersionName)) {
        $ExpectedVersionName = if ($vPatch -eq 0) { "$vMajor.$vMinor" } else { "$vMajor.$vMinor.$vPatch" }
    }
    if ($ExpectedVersionCode -le 0) {
        $ExpectedVersionCode = $vCode
    }
}

# 1. Locate ADB
$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { $adb = $cmd.Source } else {
        Write-Error "adb.exe not found at '$adb' or on PATH."
        exit 1
    }
}

# 2. Resolve APK path (defaults to .\releases\debug\SchwabQuant-V<ExpectedVersionName>-debug.apk)
if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $candidate = Join-Path $PSScriptRoot "..\releases\debug\SchwabQuant-V$ExpectedVersionName-debug.apk"
    if (Test-Path $candidate) {
        $ApkPath = (Resolve-Path $candidate).Path
    }
    else {
        $latest = Get-ChildItem (Join-Path $PSScriptRoot "..\releases\debug\SchwabQuant-V*-debug.apk") -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($latest) { $ApkPath = $latest.FullName }
    }
}

if ([string]::IsNullOrWhiteSpace($ApkPath) -or -not (Test-Path $ApkPath)) {
    Write-Error "APK not found. Pass -ApkPath explicitly or verify .\releases\debug\ contains SchwabQuant-V$ExpectedVersionName-debug.apk."
    exit 1
}
$apkInfo = Get-Item $ApkPath
Write-Host "[1/6] APK verified: $($apkInfo.Name) ($([Math]::Round($apkInfo.Length / 1MB, 2)) MB, modified $($apkInfo.LastWriteTime))" -ForegroundColor Cyan

# 3. Verify connected, authorized device (with wireless offline recovery, mDNS, and IP-library port scanning)
if (-not [string]::IsNullOrWhiteSpace($TargetIp) -and -not (Test-ValidIpv4 $TargetIp)) {
    Write-Error "Invalid -TargetIp '$TargetIp'. Expected a valid IPv4 address (e.g. 100.119.136.51)."
    exit 1
}

$ipLibrary = Read-IpLibrary -Path $IpLibraryPath -FallbackDefaultIp $DefaultWirelessIp
$devState = Get-AdbDeviceState -AdbExe $adb
$rawDevices = $devState.RawLines
if (($rawDevices | Where-Object { $_ -match "\toffline$" }) -and -not ($devState.ActiveSerials.Count -gt 0)) {
    Write-Host "      Wireless ADB target is offline; attempting 'adb reconnect offline'..." -ForegroundColor Yellow
    & $adb reconnect offline | Out-Null
    Start-Sleep -Seconds 2
    $devState = Get-AdbDeviceState -AdbExe $adb
    $rawDevices = $devState.RawLines
}

$activeSerials = $devState.ActiveSerials
$targetSerial = ""

if (-not [string]::IsNullOrWhiteSpace($DeviceSerial)) {
    if (($activeSerials -notcontains $DeviceSerial) -and ($DeviceSerial -match '^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$')) {
        Write-Host "      Requested device '$DeviceSerial' is not active; attempting 'adb connect'..." -ForegroundColor Yellow
        [void](Invoke-AdbConnectVerified -AdbExe $adb -Endpoint $DeviceSerial)
        $devState = Get-AdbDeviceState -AdbExe $adb
        $activeSerials = $devState.ActiveSerials
    }
    if ($activeSerials -notcontains $DeviceSerial) {
        Write-Error "Requested -DeviceSerial '$DeviceSerial' is not connected. Active targets: $($activeSerials -join ', ')"
        exit 1
    }
    $targetSerial = $DeviceSerial
}
elseif ($activeSerials.Count -gt 0) {
    # Prefer wireless target if both USB and Wi-Fi are active
    $wireless = $activeSerials | Where-Object { $_ -match "_adb-tls-connect\._tcp|:\d+$" } | Select-Object -First 1
    $targetSerial = if ($wireless) { $wireless } else { $activeSerials[0] }
}
else {
    $candidateIps = @(Get-CandidateIps -Library $ipLibrary -PreferredIp $TargetIp)
    Write-Host "      No active device found. Searching via mDNS and IP library ($($candidateIps -join ', '))..." -ForegroundColor Yellow

    # 3a. Instant mDNS discovery (_adb-tls-connect._tcp)
    $mdnsEndpoints = @(Get-MdnsAdbEndpoints -AdbExe $adb)
    if ($mdnsEndpoints.Count -gt 0) {
        $orderedMdns = New-Object System.Collections.Generic.List[object]
        foreach ($candIp in $candidateIps) {
            foreach ($ep in ($mdnsEndpoints | Where-Object { $_.Ip -eq $candIp })) {
                $orderedMdns.Add($ep)
            }
        }
        foreach ($ep in ($mdnsEndpoints | Where-Object { $candidateIps -notcontains $_.Ip })) {
            $orderedMdns.Add($ep)
        }
        foreach ($ep in $orderedMdns) {
            Write-Host "      Trying mDNS Wireless Debugging endpoint $($ep.Endpoint)..." -ForegroundColor Gray
            $conn = Invoke-AdbConnectVerified -AdbExe $adb -Endpoint $ep.Endpoint
            if ($conn.Connected) {
                $targetSerial = $ep.Endpoint
                break
            }
            if ($conn.Unauthorized) {
                Write-Host "      Device at $($ep.Endpoint) responded but is unauthorized (check phone prompt / re-pair)." -ForegroundColor Yellow
            }
        }
    }

    # 3b. Scan each IP address in the library (default first, then previously used)
    if ([string]::IsNullOrWhiteSpace($targetSerial)) {
        for ($idx = 0; $idx -lt $candidateIps.Count; $idx++) {
            $candIp = $candidateIps[$idx]
            $lastPort = if ($ipLibrary.LastKnownPorts.ContainsKey($candIp)) { [int]$ipLibrary.LastKnownPorts[$candIp] } else { 0 }
            $label = if ($candIp -eq $ipLibrary.DefaultIp) { "default" } elseif ($candIp -eq $TargetIp) { "target" } else { "saved" }
            Write-Host "      [$($idx + 1)/$($candidateIps.Count)] Checking $candIp ($label)..." -ForegroundColor Cyan

            $scan = Find-AdbOnIp -AdbExe $adb -Ip $candIp -LastKnownPort $lastPort -PortStart $ScanPortStart -PortEnd $ScanPortEnd -BatchSize $ScanBatchSize -TimeoutMs $ScanTimeoutMs
            if ($scan.Found) {
                $targetSerial = $scan.Endpoint
                break
            }
            if ($idx -lt ($candidateIps.Count - 1)) {
                Write-Host "      No authorized ADB device found at $candIp; trying next IP in library..." -ForegroundColor Yellow
            }
        }
    }

    if ([string]::IsNullOrWhiteSpace($targetSerial)) {
        $rawDevices = @(& $adb devices)
        Write-Host "Current adb devices output:" -ForegroundColor Yellow
        $rawDevices | ForEach-Object { Write-Host "      $_" }
        Write-Error "No authorized device found across IP library ($($candidateIps -join ', ')). Toggle Wireless Debugging on your phone, pass -TargetIp <ip>, or run 'adb connect <ip>:<port>'."
        exit 1
    }
}

# Persist newly used IP addresses and active port into the library
if ($targetSerial -match '^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$') {
    Register-UsedIp -Path $IpLibraryPath -Library $ipLibrary -Ip $Matches[1] -Port ([int]$Matches[2])
}

$transport = if ($targetSerial -match "_adb-tls-connect\._tcp|:\d+$") { "Wireless ADB" } else { "USB ADB" }
Write-Host "[2/6] Device connected ($transport): $targetSerial" -ForegroundColor Cyan

# 4. Capture pre-update version
$before = Get-InstalledVersion -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
if ($before) {
    Write-Host "[3/6] Existing install: V$($before.Name) (versionCode=$($before.Code))" -ForegroundColor Gray
}
else {
    Write-Host "[3/6] No existing install detected (fresh install)." -ForegroundColor Gray
}

# 5. Install as in-place update (-r preserves Room DB & Tink vault)
Write-Host "[4/6] Installing update over $transport (adb install -r)..." -ForegroundColor Cyan
$installOut = & $adb -s $targetSerial install -r "$ApkPath" 2>&1
$installExit = $LASTEXITCODE
$installOut | ForEach-Object { Write-Host "      $_" }
if ($installExit -ne 0 -or -not ($installOut -match "Success")) {
    Write-Error "APK update failed (exit=$installExit). Check Wi-Fi stability or uninstall if signing keys differ."
    exit 1
}

$after = Get-InstalledVersion -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
if (-not $after -or $after.Name -ne $ExpectedVersionName -or $after.Code -ne $ExpectedVersionCode) {
    Write-Error "Version mismatch after install! Expected V$ExpectedVersionName ($ExpectedVersionCode), got V$($after.Name) ($($after.Code))."
    exit 1
}
Write-Host "      Verified installed version: V$($after.Name) (versionCode=$($after.Code))" -ForegroundColor Green

# 6. Cold-start smoke test
Write-Host "[5/6] Running cold-start smoke test (${SettleSeconds}s settle)..." -ForegroundColor Cyan
& $adb -s $targetSerial shell am force-stop $PackageName | Out-Null
& $adb -s $targetSerial logcat -c | Out-Null
$launchOut = & $adb -s $targetSerial shell monkey -p $PackageName -c android.intent.category.LAUNCHER 1 2>&1
if ($LASTEXITCODE -ne 0) {
    $launchOut | ForEach-Object { Write-Host "      $_" -ForegroundColor Yellow }
    Write-Error "Failed to launch $PackageName."
    exit 1
}

Start-Sleep -Seconds $SettleSeconds

# 7. Process liveness + crash/ANR log inspection
Write-Host "[6/6] Checking process liveness and crash logs..." -ForegroundColor Cyan
$pidOut = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
$crashLog = (& $adb -s $targetSerial logcat -d -b crash 2>$null) -join "`n"
$appErrorLines = $null
if (-not [string]::IsNullOrWhiteSpace($pidOut)) {
    $pidTokens = @($pidOut -split '\s+' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($pidTokens.Count -gt 0) {
        $pidArgs = @($pidTokens | ForEach-Object { "--pid=$_" })
        $appErrorLines = (& $adb -s $targetSerial logcat -d @pidArgs *:E 2>$null) |
        Select-String -Pattern "FATAL EXCEPTION|ANR in $PackageName|SQLiteException|IllegalStateException.*Room|UnsatisfiedLinkError"
    }
}

$failed = $false
if ([string]::IsNullOrWhiteSpace($pidOut)) {
    Write-Host "FAIL: Process $PackageName is not running after ${SettleSeconds}s (likely crashed on startup)." -ForegroundColor Red
    $failed = $true
}
else {
    Write-Host "      Process alive (PID: $pidOut)" -ForegroundColor Green
}

if ($crashLog -match [regex]::Escape($PackageName) -or $crashLog -match "FATAL EXCEPTION") {
    Write-Host "FAIL: Crash buffer contains fatal entries:" -ForegroundColor Red
    Write-Host $crashLog -ForegroundColor Red
    $failed = $true
}
else {
    Write-Host "      Crash buffer clean (0 fatal crashes)" -ForegroundColor Green
}

if ($appErrorLines) {
    Write-Host "WARN/FAIL: High-severity error lines detected in logcat:" -ForegroundColor Yellow
    $appErrorLines | ForEach-Object { Write-Host "      $_" -ForegroundColor Yellow }
    $failed = $true
}

if ($failed) {
    Write-Host "`nSMOKE TEST FAILED for V$ExpectedVersionName (Build $ExpectedVersionCode)." -ForegroundColor Red
    exit 1
}

Write-Host "`nSMOKE TEST PASSED: SchwabQuant V$ExpectedVersionName (Build $ExpectedVersionCode) updated and launched cleanly." -ForegroundColor Green
exit 0