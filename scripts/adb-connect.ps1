# Shared ADB connection, IP-library, port-scan, and read-only diagnostic helpers
# Dot-sourced by smoke-test-extended.ps1 and smoke-test-deep.ps1.
# Original scripts/smoke-test.ps1 is intentionally left untouched.

function Resolve-AdbExe {
    $adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (-not (Test-Path $adb)) {
        $cmd = Get-Command adb -ErrorAction SilentlyContinue
        if ($cmd) {
            $adb = $cmd.Source
        }
        else {
            throw "adb.exe not found at '$adb' or on PATH."
        }
    }
    return $adb
}

function Resolve-AppVersionInfo {
    param(
        [string]$ProjectRoot,
        [string]$ExpectedVersionName,
        [int]$ExpectedVersionCode
    )
    $name = $ExpectedVersionName
    $code = $ExpectedVersionCode
    if ([string]::IsNullOrWhiteSpace($name) -or $code -le 0) {
        $verPropsPath = Join-Path $ProjectRoot "version.properties"
        if (-not (Test-Path $verPropsPath)) {
            throw "version.properties not found at '$verPropsPath'. Pass -ExpectedVersionName and -ExpectedVersionCode explicitly."
        }
        $verProps = @{}
        foreach ($line in Get-Content -Path $verPropsPath -Encoding UTF8) {
            if ($line -match '^\s*([A-Za-z0-9_]+)\s*=\s*(.+?)\s*$') {
                $verProps[$Matches[1]] = $Matches[2].Trim()
            }
        }
        foreach ($reqKey in @("VERSION_MAJOR", "VERSION_MINOR", "VERSION_PATCH", "VERSION_CODE")) {
            if (-not $verProps.ContainsKey($reqKey) -or [string]::IsNullOrWhiteSpace($verProps[$reqKey])) {
                throw "Missing required key '$reqKey' in '$verPropsPath'."
            }
        }
        [int]$vMajor = 0; [int]$vMinor = 0; [int]$vPatch = 0; [int]$vCode = 0
        if (-not ([int]::TryParse($verProps["VERSION_MAJOR"], [ref]$vMajor) -and
                  [int]::TryParse($verProps["VERSION_MINOR"], [ref]$vMinor) -and
                  [int]::TryParse($verProps["VERSION_PATCH"], [ref]$vPatch) -and
                  [int]::TryParse($verProps["VERSION_CODE"], [ref]$vCode))) {
            throw "Invalid integer value in '$verPropsPath'."
        }
        if ([string]::IsNullOrWhiteSpace($name)) {
            $name = if ($vPatch -eq 0) { "$vMajor.$vMinor" } else { "$vMajor.$vMinor.$vPatch" }
        }
        if ($code -le 0) {
            $code = $vCode
        }
    }
    return [PSCustomObject]@{
        VersionName = $name
        VersionCode = $code
    }
}

function Resolve-ApkPath {
    param(
        [string]$ProjectRoot,
        [string]$ApkPath,
        [string]$ExpectedVersionName,
        [ValidateSet("debug", "release")]
        [string]$Variant = "debug"
    )
    if (-not [string]::IsNullOrWhiteSpace($ApkPath)) {
        if (-not (Test-Path $ApkPath)) {
            throw "APK not found at '$ApkPath'."
        }
        return (Resolve-Path $ApkPath).Path
    }

    $dir = Join-Path $ProjectRoot "releases\$Variant"
    $exactPattern = if ($Variant -eq "debug") {
        "SchwabQuant-V$ExpectedVersionName-debug.apk"
    }
    else {
        "SchwabQuant-V$ExpectedVersionName-release*.apk"
    }
    $exact = Get-ChildItem -Path $dir -Filter $exactPattern -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($exact) { return $exact.FullName }

    $fallback = Get-ChildItem -Path $dir -Filter "SchwabQuant-V*-$Variant*.apk" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($fallback) { return $fallback.FullName }

    throw "APK not found under '$dir'. Pass -ApkPath explicitly."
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

function Test-ValidIpv4 {
    param([string]$Value)
    if ([string]::IsNullOrWhiteSpace($Value)) { return $false }
    $trimmed = $Value.Trim()
    $parsed = $null
    if (-not [System.Net.IPAddress]::TryParse($trimmed, [ref]$parsed)) { return $false }
    return ($parsed.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork -and $parsed.ToString() -eq $trimmed)
}

function Read-IpLibrary {
    param([string]$Path, [string]$FallbackDefaultIp = "100.119.136.51")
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
            Write-Host "      WARN: Failed to parse IP library '$Path' ($($_.Exception.Message)); falling back to '$FallbackDefaultIp'." -ForegroundColor Yellow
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
        addresses      = [string[]]@($Library.Addresses.ToArray())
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
        return [PSCustomObject]@{ Connected = $true; Unauthorized = $false; Output = $combined }
    }

    $unauthorized = $false
    if (($state.RawLines | Where-Object { $_ -match "^$([regex]::Escape($Endpoint))\tunauthorized$" }) -or
        ($combined -match "failed to authenticate|unauthorized")) {
        $unauthorized = $true
    }
    elseif ($timedOut -or ($state.RawLines | Where-Object { $_ -match "^$([regex]::Escape($Endpoint))\toffline$" })) {
        & $AdbExe disconnect $Endpoint 2>$null | Out-Null
    }

    return [PSCustomObject]@{ Connected = $false; Unauthorized = $unauthorized; Output = $combined }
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
    if ($LastKnownPort -ge 1 -and $LastKnownPort -le 65535) { $quickPorts.Add($LastKnownPort) }
    if (-not $quickPorts.Contains(5555)) { $quickPorts.Add(5555) }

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
                    finally { $item.Socket.Dispose() }
                }
                else {
                    $stillWaiting.Add($item)
                }
            }
            $remaining = $stillWaiting
            if ($remaining.Count -gt 0) { Start-Sleep -Milliseconds 10 }
        }
        foreach ($item in $remaining) { $item.Socket.Dispose() }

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

function Connect-AdbTarget {
    param(
        [string]$AdbExe,
        [string]$DeviceSerial,
        [string]$TargetIp,
        [string]$IpLibraryPath,
        [string]$DefaultWirelessIp = "100.119.136.51",
        [int]$ScanPortStart = 30000,
        [int]$ScanPortEnd = 60999,
        [int]$ScanBatchSize = 512,
        [int]$ScanTimeoutMs = 250
    )
    if (-not [string]::IsNullOrWhiteSpace($TargetIp) -and -not (Test-ValidIpv4 $TargetIp)) {
        throw "Invalid -TargetIp '$TargetIp'. Expected a valid IPv4 address (e.g. 100.119.136.51)."
    }

    $ipLibrary = Read-IpLibrary -Path $IpLibraryPath -FallbackDefaultIp $DefaultWirelessIp
    $devState = Get-AdbDeviceState -AdbExe $AdbExe
    $rawDevices = $devState.RawLines
    if (($rawDevices | Where-Object { $_ -match "\toffline$" }) -and -not ($devState.ActiveSerials.Count -gt 0)) {
        Write-Host "      Wireless ADB target is offline; attempting 'adb reconnect offline'..." -ForegroundColor Yellow
        & $AdbExe reconnect offline | Out-Null
        Start-Sleep -Seconds 2
        $devState = Get-AdbDeviceState -AdbExe $AdbExe
    }

    $activeSerials = $devState.ActiveSerials
    $targetSerial = ""

    if (-not [string]::IsNullOrWhiteSpace($DeviceSerial)) {
        if (($activeSerials -notcontains $DeviceSerial) -and ($DeviceSerial -match '^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$')) {
            Write-Host "      Requested device '$DeviceSerial' is not active; attempting 'adb connect'..." -ForegroundColor Yellow
            [void](Invoke-AdbConnectVerified -AdbExe $AdbExe -Endpoint $DeviceSerial)
            $devState = Get-AdbDeviceState -AdbExe $AdbExe
            $activeSerials = $devState.ActiveSerials
        }
        if ($activeSerials -notcontains $DeviceSerial) {
            throw "Requested -DeviceSerial '$DeviceSerial' is not connected. Active targets: $($activeSerials -join ', ')"
        }
        $targetSerial = $DeviceSerial
    }
    elseif ($activeSerials.Count -gt 0) {
        $wireless = $activeSerials | Where-Object { $_ -match "_adb-tls-connect\._tcp|:\d+$" } | Select-Object -First 1
        $targetSerial = if ($wireless) { $wireless } else { $activeSerials[0] }
    }
    else {
        $candidateIps = @(Get-CandidateIps -Library $ipLibrary -PreferredIp $TargetIp)
        Write-Host "      No active device found. Searching via mDNS and IP library ($($candidateIps -join ', '))..." -ForegroundColor Yellow

        $mdnsEndpoints = @(Get-MdnsAdbEndpoints -AdbExe $AdbExe)
        if ($mdnsEndpoints.Count -gt 0) {
            $orderedMdns = New-Object System.Collections.Generic.List[object]
            foreach ($candIp in $candidateIps) {
                foreach ($ep in ($mdnsEndpoints | Where-Object { $_.Ip -eq $candIp })) { $orderedMdns.Add($ep) }
            }
            foreach ($ep in ($mdnsEndpoints | Where-Object { $candidateIps -notcontains $_.Ip })) { $orderedMdns.Add($ep) }
            foreach ($ep in $orderedMdns) {
                Write-Host "      Trying mDNS Wireless Debugging endpoint $($ep.Endpoint)..." -ForegroundColor Gray
                $conn = Invoke-AdbConnectVerified -AdbExe $AdbExe -Endpoint $ep.Endpoint
                if ($conn.Connected) {
                    $targetSerial = $ep.Endpoint
                    break
                }
                if ($conn.Unauthorized) {
                    Write-Host "      Device at $($ep.Endpoint) responded but is unauthorized (check phone prompt / re-pair)." -ForegroundColor Yellow
                }
            }
        }

        if ([string]::IsNullOrWhiteSpace($targetSerial)) {
            for ($idx = 0; $idx -lt $candidateIps.Count; $idx++) {
                $candIp = $candidateIps[$idx]
                $lastPort = if ($ipLibrary.LastKnownPorts.ContainsKey($candIp)) { [int]$ipLibrary.LastKnownPorts[$candIp] } else { 0 }
                $label = if ($candIp -eq $ipLibrary.DefaultIp) { "default" } elseif ($candIp -eq $TargetIp) { "target" } else { "saved" }
                Write-Host "      [$($idx + 1)/$($candidateIps.Count)] Checking $candIp ($label)..." -ForegroundColor Cyan
                $scan = Find-AdbOnIp -AdbExe $AdbExe -Ip $candIp -LastKnownPort $lastPort -PortStart $ScanPortStart -PortEnd $ScanPortEnd -BatchSize $ScanBatchSize -TimeoutMs $ScanTimeoutMs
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
            $rawDevices = @(& $AdbExe devices)
            Write-Host "Current adb devices output:" -ForegroundColor Yellow
            $rawDevices | ForEach-Object { Write-Host "      $_" }
            throw "No authorized device found across IP library ($($candidateIps -join ', ')). Toggle Wireless Debugging on your phone, pass -TargetIp <ip>, or run 'adb connect <ip>:<port>'."
        }
    }

    if ($targetSerial -match '^(\d{1,3}(?:\.\d{1,3}){3}):(\d+)$') {
        Register-UsedIp -Path $IpLibraryPath -Library $ipLibrary -Ip $Matches[1] -Port ([int]$Matches[2])
    }

    $transport = if ($targetSerial -match "_adb-tls-connect\._tcp|:\d+$") { "Wireless ADB" } else { "USB ADB" }
    return [PSCustomObject]@{
        Serial    = $targetSerial
        Transport = $transport
    }
}

# --- Shared Read-Only Runtime Diagnostics Helpers ---

function Resolve-LaunchComponent {
    param([string]$AdbExe, [string]$Serial, [string]$Pkg)
    $lines = @(& $AdbExe -s $Serial shell cmd package resolve-activity --brief $Pkg 2>$null)
    $comp = $lines | Where-Object { $_ -match "^$([regex]::Escape($Pkg))/" } | Select-Object -Last 1
    if ($comp) { return $comp.Trim() }
    return "$Pkg/.MainActivity"
}

function Invoke-AppLaunchTimed {
    param([string]$AdbExe, [string]$Serial, [string]$Pkg, [string]$Component, [switch]$ClearTask)
    $argsList = @("-s", $Serial, "shell", "am", "start", "-W")
    if ($ClearTask) { $argsList += @("-S") }
    $argsList += @("-n", $Component)
    $outLines = @(& $AdbExe @argsList 2>&1)
    $exitCode = $LASTEXITCODE
    $joined = $outLines -join "`n"

    $status = if ($joined -match "Status:\s*(\S+)") { $Matches[1] } else { "" }
    [int]$totalTime = if ($joined -match "TotalTime:\s*(\d+)") { [int]$Matches[1] } else { -1 }
    [int]$waitTime = if ($joined -match "WaitTime:\s*(\d+)") { [int]$Matches[1] } else { -1 }
    $activity = if ($joined -match "Activity:\s*(\S+)") { $Matches[1] } else { $Component }

    $ok = ($exitCode -eq 0 -and ($status -eq "ok" -or $joined -match "Complete"))
    return [PSCustomObject]@{
        Ok          = $ok
        Status      = $status
        TotalTimeMs = $totalTime
        WaitTimeMs  = $waitTime
        Activity    = $activity
        RawOutput   = $joined
    }
}

function Get-FocusedWindow {
    param([string]$AdbExe, [string]$Serial)
    $win = @(& $AdbExe -s $Serial shell dumpsys window 2>$null)
    $focus = ($win | Select-String -Pattern "mCurrentFocus=|mFocusedApp=" | Select-Object -First 2)
    if ($focus) {
        return (($focus | ForEach-Object { $_.Line.Trim() }) -join " | ")
    }
    return ""
}

function Get-ProcessStats {
    param([string]$AdbExe, [string]$Serial, [string]$Pkg)
    $pidOut = ((& $AdbExe -s $Serial shell pidof $Pkg 2>$null) -join " ").Trim()
    $primaryPid = if ($pidOut) { ($pidOut -split '\s+')[0] } else { "" }

    [double]$totalPssMb = -1
    [int]$totalFrames = -1
    [int]$jankyFrames = -1
    [double]$jankyPct = -1
    [int]$threadCount = -1
    [int]$fdCount = -1

    if (-not [string]::IsNullOrWhiteSpace($primaryPid)) {
        $mem = @(& $AdbExe -s $Serial shell dumpsys meminfo $Pkg 2>$null)
        $pssLine = $mem | Select-String -Pattern "TOTAL PSS:\s*(\d+)|^\s*TOTAL\s+(\d+)\s+" | Select-Object -First 1
        if ($pssLine) {
            $kb = if ($pssLine.Matches[0].Groups[1].Success) { [int]$pssLine.Matches[0].Groups[1].Value } else { [int]$pssLine.Matches[0].Groups[2].Value }
            $totalPssMb = [Math]::Round($kb / 1024.0, 2)
        }

        $gfx = @(& $AdbExe -s $Serial shell dumpsys gfxinfo $Pkg 2>$null)
        $tfLine = $gfx | Select-String -Pattern "Total frames rendered:\s*(\d+)" | Select-Object -First 1
        $jfLine = $gfx | Select-String -Pattern "Janky frames:\s*(\d+)\s*\(([\d.]+)%\)" | Select-Object -First 1
        if ($tfLine) { $totalFrames = [int]$tfLine.Matches[0].Groups[1].Value }
        if ($jfLine) {
            $jankyFrames = [int]$jfLine.Matches[0].Groups[1].Value
            $jankyPct = [double]$jfLine.Matches[0].Groups[2].Value
        }

        $threads = @(& $AdbExe -s $Serial shell "ps -T -p $primaryPid" 2>$null | Where-Object { $_ -match "\S" })
        if ($threads.Count -gt 1) { $threadCount = $threads.Count - 1 }

        $fdOut = @(& $AdbExe -s $Serial shell "run-as $Pkg ls /proc/$primaryPid/fd 2>/dev/null || ls /proc/$primaryPid/fd 2>/dev/null" 2>$null)
        $validFds = @($fdOut | Where-Object { $_ -match "^\d+$" })
        if ($validFds.Count -gt 0) { $fdCount = $validFds.Count }
    }

    return [PSCustomObject]@{
        PidString   = $pidOut
        PrimaryPid  = $primaryPid
        TotalPssMb  = $totalPssMb
        TotalFrames = $totalFrames
        JankyFrames = $jankyFrames
        JankyPct    = $jankyPct
        ThreadCount = $threadCount
        FdCount     = $fdCount
    }
}

function Get-RecentExitInfo {
    param([string]$AdbExe, [string]$Serial, [string]$Pkg)
    $lines = @(& $AdbExe -s $Serial shell dumpsys activity exit-info $Pkg 2>$null)
    $interesting = @($lines | Select-String -Pattern "reason=(ANR|CRASH|CRASH_NATIVE|LOW_MEMORY|INITIALIZATION_FAILURE|SIGNALED)" | Select-Object -First 5)
    return @($interesting | ForEach-Object { $_.Line.Trim() })
}

function Get-LogcatDiagnostics {
    param(
        [string]$AdbExe,
        [string]$Serial,
        [string]$Pkg,
        [string]$PidString
    )
    $failPattern = "FATAL EXCEPTION|ANR in $([regex]::Escape($Pkg))|SQLiteException|IllegalStateException.*Room|UnsatisfiedLinkError|VerifyError|NoSuchMethodError|AbstractMethodError|ClassNotFoundException|OutOfMemoryError|KeyStoreException|GeneralSecurityException"
    $warnPattern = 'SerializationException|MissingFieldException|JsonDecodingException|IllegalStateException|InvalidKeyException|Choreographer.*Skipped \d+ frames|StrictMode|OpenGLRenderer.*(error|fail|lost|Unable)|SSLHandshakeException|CertificateException|UnknownHostException|SocketTimeoutException|CursorWindow|Resource.*not.*closed|LeakCanary|HTTP 401|HTTP 403|Resources\$NotFoundException'

    $crashBuf = @(& $AdbExe -s $Serial logcat -d -b crash 2>$null)
    $crashHits = @($crashBuf | Where-Object { $_ -match [regex]::Escape($Pkg) -or $_ -match "FATAL EXCEPTION" })

    $pidLines = @()
    if (-not [string]::IsNullOrWhiteSpace($PidString)) {
        $pidTokens = @($PidString -split '\s+' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
        if ($pidTokens.Count -gt 0) {
            $pidArgs = @($pidTokens | ForEach-Object { "--pid=$_" })
            $pidLines = @(& $AdbExe -s $Serial logcat -d @pidArgs *:W 2>$null)
        }
    }

    # System-wide pass catches ActivityManager kills, ANRs, WindowManager errors, and prior-PID events
    $sysLines = @(& $AdbExe -s $Serial logcat -d -b main,system,events *:W 2>$null | Where-Object { $_ -match [regex]::Escape($Pkg) })

    $seen = New-Object System.Collections.Generic.HashSet[string]
    $failHits = New-Object System.Collections.Generic.List[string]
    $warnHits = New-Object System.Collections.Generic.List[string]

    foreach ($line in (@($pidLines) + @($sysLines))) {
        $t = ([string]$line).Trim()
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        if (-not $seen.Add($t)) { continue }
        if ($t -match $failPattern) {
            $failHits.Add($t)
        }
        elseif ($t -match $warnPattern) {
            $warnHits.Add($t)
        }
    }

    return [PSCustomObject]@{
        CrashHits = @($crashHits | ForEach-Object { ([string]$_).Trim() })
        FailHits  = @($failHits.ToArray())
        WarnHits  = @($warnHits.ToArray())
    }
}

function Get-UiDumpSummary {
    param(
        [string]$AdbExe,
        [string]$Serial,
        [string[]]$SafeTabLabels = @("Portfolio", "Scanner", "Regime", "Sentinel", "Settings")
    )
    $remoteDump = "/sdcard/sq_window_dump.xml"
    $raw = ((& $AdbExe -s $Serial shell "uiautomator dump --compressed $remoteDump >/dev/null 2>&1 && cat $remoteDump; rm -f $remoteDump" 2>$null) -join "`n")
    $xmlStart = $raw.IndexOf("<?xml")
    $xmlEnd = $raw.IndexOf("</hierarchy>")
    if ($xmlStart -lt 0 -or $xmlEnd -lt $xmlStart) {
        return [PSCustomObject]@{
            Success        = $false
            NodeCount      = 0
            HasShadowBadge = $false
            CrashDialog    = $false
            SafeTabs       = @()
            ClippedCount   = 0
            VisibleTexts   = @()
            RawXml         = ""
        }
    }

    $xmlText = $raw.Substring($xmlStart, ($xmlEnd - $xmlStart) + "</hierarchy>".Length)
    try {
        [xml]$doc = $xmlText
    }
    catch {
        return [PSCustomObject]@{
            Success        = $false
            NodeCount      = 0
            HasShadowBadge = $false
            CrashDialog    = $false
            SafeTabs       = @()
            ClippedCount   = 0
            VisibleTexts   = @()
            RawXml         = $xmlText
        }
    }

    $nodes = @($doc.SelectNodes("//node"))
    $texts = New-Object System.Collections.Generic.List[string]
    $safeTabsFound = New-Object System.Collections.Generic.List[object]
    $seenTabLabels = New-Object System.Collections.Generic.HashSet[string]
    $denyPattern = "\b(order|submit|buy|sell|execute|place|trade|live|confirm|biometric|logout|sign out|delete|clear|reset|revoke|disconnect)\b"
    $crashDialog = $false
    $hasShadow = $false
    $clippedCount = 0

    foreach ($node in $nodes) {
        $txt = [string]$node.GetAttribute("text")
        $desc = [string]$node.GetAttribute("content-desc")
        $label = if (-not [string]::IsNullOrWhiteSpace($txt)) { $txt.Trim() } else { $desc.Trim() }
        $bounds = [string]$node.GetAttribute("bounds")

        if (-not [string]::IsNullOrWhiteSpace($label)) {
            $texts.Add($label)
            if ($label -match "\bSHADOW\b") { $hasShadow = $true }
            if ($label -match "has stopped|keeps stopping|isn't responding|Close app") { $crashDialog = $true }
        }

        if ($bounds -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            $x1 = [int]$Matches[1]; $y1 = [int]$Matches[2]
            $x2 = [int]$Matches[3]; $y2 = [int]$Matches[4]
            if (-not [string]::IsNullOrWhiteSpace($label) -and ($x2 -le $x1 -or $y2 -le $y1)) {
                $clippedCount++
            }
            if ($SafeTabLabels -contains $label -and -not ($label -match $denyPattern)) {
                $cx = [int](($x1 + $x2) / 2)
                $cy = [int](($y1 + $y2) / 2)
                if ($cy -gt 0 -and $cx -gt 0) {
                    $existing = $safeTabsFound | Where-Object { $_.Label -eq $label } | Select-Object -First 1
                    if ($null -eq $existing) {
                        $safeTabsFound.Add([PSCustomObject]@{ Label = $label; X = $cx; Y = $cy })
                    }
                    elseif ($cy -gt $existing.Y) {
                        # Prefer the bottom-most match (bottom navigation bar) over top headers
                        $existing.X = $cx
                        $existing.Y = $cy
                    }
                }
            }
        }
    }

    return [PSCustomObject]@{
        Success        = ($nodes.Count -gt 0)
        NodeCount      = $nodes.Count
        HasShadowBadge = $hasShadow
        CrashDialog    = $crashDialog
        SafeTabs       = @($safeTabsFound.ToArray())
        ClippedCount   = $clippedCount
        VisibleTexts   = @($texts.ToArray() | Select-Object -Unique)
        RawXml         = $xmlText
    }
}

function Find-UiNode {
    param(
        [string]$RawXml,
        [string]$TextPattern = "",
        [string]$DescPattern = "",
        [switch]$PreferBottom
    )
    if ([string]::IsNullOrWhiteSpace($RawXml)) { return $null }
    try {
        [xml]$doc = $RawXml
    }
    catch {
        return $null
    }
    $best = $null
    foreach ($node in @($doc.SelectNodes("//node"))) {
        $txt = ([string]$node.GetAttribute("text")).Trim()
        $desc = ([string]$node.GetAttribute("content-desc")).Trim()
        $bounds = [string]$node.GetAttribute("bounds")
        $matchText = [string]::IsNullOrWhiteSpace($TextPattern) -or ($txt -match $TextPattern)
        $matchDesc = [string]::IsNullOrWhiteSpace($DescPattern) -or ($desc -match $DescPattern)
        if (-not ($matchText -and $matchDesc)) { continue }
        if ($bounds -match '^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$') {
            $x1 = [int]$Matches[1]; $y1 = [int]$Matches[2]
            $x2 = [int]$Matches[3]; $y2 = [int]$Matches[4]
            if ($x2 -le $x1 -or $y2 -le $y1) { continue }
            $cand = [PSCustomObject]@{
                Text = $txt
                Desc = $desc
                X    = [int](($x1 + $x2) / 2)
                Y    = [int](($y1 + $y2) / 2)
            }
            if ($null -eq $best) {
                $best = $cand
            }
            elseif ($PreferBottom -and $cand.Y -gt $best.Y) {
                $best = $cand
            }
        }
    }
    return $best
}

function Invoke-ChartAndThinkScriptCheck {
    param(
        [string]$AdbExe,
        [string]$Serial,
        [string]$Pkg,
        [string]$Symbol = "SPY",
        [string]$ScreenshotDir = ""
    )
    $warns = New-Object System.Collections.Generic.List[string]
    $fails = New-Object System.Collections.Generic.List[string]
    $notes = New-Object System.Collections.Generic.List[string]

    $checkAlive = {
        $p = ((& $AdbExe -s $Serial shell pidof $Pkg 2>$null) -join " ").Trim()
        return (-not [string]::IsNullOrWhiteSpace($p))
    }

    $dumpRetry = {
        $res = $null
        for ($attempt = 1; $attempt -le 3; $attempt++) {
            $res = Get-UiDumpSummary -AdbExe $AdbExe -Serial $Serial
            if ($res.Success) { return $res }
            Start-Sleep -Milliseconds 700
        }
        return $res
    }

    # 1. Open TickerPickerSheet from top bar search icon
    $ui0 = & $dumpRetry
    $searchBtn = Find-UiNode -RawXml $ui0.RawXml -DescPattern "Open Chart & Options Chain"
    if (-not $searchBtn) {
        $searchBtn = Find-UiNode -RawXml $ui0.RawXml -TextPattern "^Ticker$"
    }
    if (-not $searchBtn) {
        $searchBtn = Find-UiNode -RawXml $ui0.RawXml -TextPattern "Chart"
    }
    if (-not $searchBtn) {
        $warns.Add("Chart search button ('Open Chart & Options Chain') not found in UI dump; skipped Chart/thinkScript walkthrough.")
        return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
    }

    & $AdbExe -s $Serial shell input tap $searchBtn.X $searchBtn.Y | Out-Null
    Start-Sleep -Milliseconds 1200

    # 2. Pick ticker (prefer quick chip matching $Symbol, fallback to text input + Open)
    $uiPicker = & $dumpRetry
    $chip = Find-UiNode -RawXml $uiPicker.RawXml -TextPattern "^$([regex]::Escape($Symbol))$"
    if ($chip) {
        & $AdbExe -s $Serial shell input tap $chip.X $chip.Y | Out-Null
        $notes.Add("Opened $Symbol via TickerPicker quick chip.")
    }
    else {
        $field = Find-UiNode -RawXml $uiPicker.RawXml -TextPattern "Ticker \(e\.g\."
        if (-not $field) {
            $warns.Add("Could not find '$Symbol' chip or ticker input field in TickerPickerSheet.")
            & $AdbExe -s $Serial shell input keyevent KEYCODE_BACK | Out-Null
            return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
        }
        & $AdbExe -s $Serial shell input tap $field.X $field.Y | Out-Null
        Start-Sleep -Milliseconds 400
        & $AdbExe -s $Serial shell input text $Symbol | Out-Null
        Start-Sleep -Milliseconds 500
        $uiTyped = & $dumpRetry
        $openBtn = Find-UiNode -RawXml $uiTyped.RawXml -TextPattern "^Open$"
        if ($openBtn) {
            & $AdbExe -s $Serial shell input tap $openBtn.X $openBtn.Y | Out-Null
            $notes.Add("Opened $Symbol via TickerPicker text entry + Open.")
        }
        else {
            & $AdbExe -s $Serial shell input keyevent KEYCODE_ENTER | Out-Null
            $notes.Add("Opened $Symbol via TickerPicker text entry + Enter.")
        }
    }

    # Wait up to ~6s for LightweightChartWebView and candle data to finish loading
    Start-Sleep -Seconds 5
    if (-not (& $checkAlive)) {
        $fails.Add("App crashed opening MarketDetailScreen ($Symbol).")
        return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
    }

    # 3. Verify Chart tab (LightweightChartWebView) & WebView logcat
    $uiChart = & $dumpRetry
    $studiesBtn = Find-UiNode -RawXml $uiChart.RawXml -TextPattern "^Studies"
    if (-not $studiesBtn) {
        $studiesBtn = Find-UiNode -RawXml $uiChart.RawXml -DescPattern "Manage Studies"
    }
    if (-not $studiesBtn) {
        $chartTab = Find-UiNode -RawXml $uiChart.RawXml -TextPattern "^Chart$"
        if ($chartTab) {
            & $AdbExe -s $Serial shell input tap $chartTab.X $chartTab.Y | Out-Null
            Start-Sleep -Seconds 2
            $uiChart = & $dumpRetry
            $studiesBtn = Find-UiNode -RawXml $uiChart.RawXml -TextPattern "^Studies"
            if (-not $studiesBtn) {
                $studiesBtn = Find-UiNode -RawXml $uiChart.RawXml -DescPattern "Manage Studies"
            }
        }
    }

    if (-not [string]::IsNullOrWhiteSpace($ScreenshotDir)) {
        $chartShot = Save-SmokeScreenshot -AdbExe $AdbExe -Serial $Serial -OutputPath (Join-Path $ScreenshotDir "02-chart-$Symbol.png")
        if ($chartShot.Ok) {
            $notes.Add("Chart screenshot OK: 02-chart-$Symbol.png ($($chartShot.UniqueSamples) unique colors).")
        }
        else {
            $warns.Add("Chart screenshot looks blank or failed ($($chartShot.UniqueSamples) unique colors).")
        }
    }

    # Filter out benign Android OS WebView variations seed signature noise
    $webViewErrors = @(
        & $AdbExe -s $Serial logcat -d -b main *:E 2>$null |
        Select-String -Pattern "chromium|WebView|Uncaught (SyntaxError|ReferenceError|TypeError)|sqSetChartData|sqSetStudiesPayload|sqApplyTheme" |
        Where-Object { $_.Line -notmatch "variations_seed_loader\.cc.*Seed missing signature" }
    )
    if ($webViewErrors.Count -gt 0) {
        $warns.Add("WebView/Chromium error lines detected during Chart load ($($webViewErrors.Count)).")
        $webViewErrors | Select-Object -First 8 | ForEach-Object { $notes.Add("  WebView: $($_.Line.Trim())") }
    }
    else {
        $notes.Add("Chart WebView/Chromium error log clean (0 errors).")
    }

    # 4. Open StudiesManagerSheet -> ToS (38) -> Scripts -> New Script -> Validate -> Cancel -> Done
    if (-not $studiesBtn) {
        $warns.Add("Could not locate 'Studies' button on Chart screen; skipped thinkScript editor check.")
        & $AdbExe -s $Serial shell input keyevent KEYCODE_BACK | Out-Null
        return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
    }

    & $AdbExe -s $Serial shell input tap $studiesBtn.X $studiesBtn.Y | Out-Null
    Start-Sleep -Milliseconds 1800
    if (-not (& $checkAlive)) {
        $fails.Add("App crashed opening StudiesManagerSheet.")
        return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
    }

    $uiStudies = & $dumpRetry
    $tosTab = Find-UiNode -RawXml $uiStudies.RawXml -TextPattern "^ToS"
    if ($tosTab) {
        & $AdbExe -s $Serial shell input tap $tosTab.X $tosTab.Y | Out-Null
        Start-Sleep -Milliseconds 800
        $notes.Add("Studies 'ToS (38)' tab rendered cleanly.")
        $uiStudies = & $dumpRetry
    }

    $scriptsTab = Find-UiNode -RawXml $uiStudies.RawXml -TextPattern "^Scripts"
    if (-not $scriptsTab) {
        $sampleLabels = ($uiStudies.VisibleTexts | Select-Object -First 10) -join ", "
        $warns.Add("Could not locate 'Scripts (N)' tab inside StudiesManagerSheet (visible: $sampleLabels).")
    }
    else {
        & $AdbExe -s $Serial shell input tap $scriptsTab.X $scriptsTab.Y | Out-Null
        Start-Sleep -Milliseconds 1100
        if (-not (& $checkAlive)) {
            $fails.Add("App crashed switching to Scripts tab.")
            return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
        }
        if (-not [string]::IsNullOrWhiteSpace($ScreenshotDir)) {
            $scriptsShot = Save-SmokeScreenshot -AdbExe $AdbExe -Serial $Serial -OutputPath (Join-Path $ScreenshotDir "03-thinkscript-scripts.png")
            if ($scriptsShot.Ok) { $notes.Add("Scripts tab screenshot OK: 03-thinkscript-scripts.png ($($scriptsShot.UniqueSamples) unique colors).") }
        }

        $uiScripts = & $dumpRetry
        $newScriptBtn = Find-UiNode -RawXml $uiScripts.RawXml -TextPattern "^New Script$"
        if (-not $newScriptBtn) {
            $sampleLabels = ($uiScripts.VisibleTexts | Select-Object -First 10) -join ", "
            $warns.Add("Could not locate 'New Script' button in Scripts tab (visible: $sampleLabels).")
        }
        else {
            & $AdbExe -s $Serial shell input tap $newScriptBtn.X $newScriptBtn.Y | Out-Null
            Start-Sleep -Milliseconds 1300
            if (-not (& $checkAlive)) {
                $fails.Add("App crashed opening ThinkScriptEditorDialog.")
                return [PSCustomObject]@{ Ok = $false; Notes = @($notes.ToArray()); Warnings = @($warns.ToArray()); Failures = @($fails.ToArray()) }
            }

            $uiEditor = & $dumpRetry
            $hasSandbox = ($uiEditor.VisibleTexts | Where-Object { $_ -match "Sandboxed" }).Count -gt 0
            $validateBtn = Find-UiNode -RawXml $uiEditor.RawXml -TextPattern "^Validate$"
            if (-not $hasSandbox) {
                $warns.Add("ThinkScriptEditorDialog opened without visible 'Sandboxed' status header.")
            }
            if ($validateBtn) {
                & $AdbExe -s $Serial shell input tap $validateBtn.X $validateBtn.Y | Out-Null
                Start-Sleep -Milliseconds 1000
                $uiVal = & $dumpRetry
                $validMsg = $uiVal.VisibleTexts | Where-Object { $_ -match "^Valid \(" } | Select-Object -First 1
                if ($validMsg) {
                    $notes.Add("thinkScript Validate OK: '$validMsg' (read-only, not saved).")
                }
                else {
                    $warns.Add("thinkScript Validate did not display expected 'Valid (...)' result.")
                }
                if (-not [string]::IsNullOrWhiteSpace($ScreenshotDir)) {
                    $edShot = Save-SmokeScreenshot -AdbExe $AdbExe -Serial $Serial -OutputPath (Join-Path $ScreenshotDir "04-thinkscript-editor.png")
                    if ($edShot.Ok) { $notes.Add("Editor screenshot OK: 04-thinkscript-editor.png ($($edShot.UniqueSamples) unique colors).") }
                }
                $cancelBtn = Find-UiNode -RawXml $uiVal.RawXml -TextPattern "^Cancel$"
                if ($cancelBtn) {
                    & $AdbExe -s $Serial shell input tap $cancelBtn.X $cancelBtn.Y | Out-Null
                    Start-Sleep -Milliseconds 600
                }
                else {
                    & $AdbExe -s $Serial shell input keyevent KEYCODE_BACK | Out-Null
                    Start-Sleep -Milliseconds 600
                }
            }
            else {
                $warns.Add("'Validate' button not found inside ThinkScriptEditorDialog.")
                & $AdbExe -s $Serial shell input keyevent KEYCODE_BACK | Out-Null
                Start-Sleep -Milliseconds 600
            }
        }
    }

    # Close StudiesManagerSheet cleanly (Done) and return to main screen (BACK)
    $uiClose = & $dumpRetry
    $doneBtn = Find-UiNode -RawXml $uiClose.RawXml -TextPattern "^Done$"
    if ($doneBtn) {
        & $AdbExe -s $Serial shell input tap $doneBtn.X $doneBtn.Y | Out-Null
        Start-Sleep -Milliseconds 600
    }
    else {
        & $AdbExe -s $Serial shell input keyevent KEYCODE_BACK | Out-Null
        Start-Sleep -Milliseconds 600
    }
    & $AdbExe -s $Serial shell input keyevent KEYCODE_BACK | Out-Null
    Start-Sleep -Milliseconds 800

    $aliveAtEnd = (& $checkAlive)
    if (-not $aliveAtEnd) {
        $fails.Add("App crashed returning from Chart/Studies back to main screen.")
    }

    return [PSCustomObject]@{
        Ok       = ($fails.Count -eq 0)
        Notes    = @($notes.ToArray())
        Warnings = @($warns.ToArray())
        Failures = @($fails.ToArray())
    }
}

function Get-AppStorageSnapshot {
    param([string]$AdbExe, [string]$Serial, [string]$Pkg)
    $cmd = "run-as $Pkg sh -c 'for d in databases files/datastore shared_prefs; do if [ -d `$d ]; then ls -l `$d; else echo MISSING:`$d; fi; done'"
    $out = @(& $AdbExe -s $Serial shell $cmd 2>&1)
    $joined = $out -join "`n"
    if ($joined -match "package not debuggable|not debuggable|Permission denied") {
        return [PSCustomObject]@{ Supported = $false; Files = @{}; Raw = $joined }
    }
    $files = @{}
    $currentDir = ""
    foreach ($line in $out) {
        $t = ([string]$line).Trim()
        if ($t -match "^MISSING:(.+)$") { continue }
        if ($t -match "^\S+\s+\d+\s+\S+\s+\S+\s+(\d+)\s+.*?\s+(\S+)$") {
            [long]$size = [long]$Matches[1]
            $name = $Matches[2]
            if ($name -notin @(".", "..")) {
                $files[$name] = $size
            }
        }
    }
    return [PSCustomObject]@{ Supported = $true; Files = $files; Raw = $joined }
}

function Save-SmokeScreenshot {
    param([string]$AdbExe, [string]$Serial, [string]$OutputPath)
    $parent = Split-Path -Parent $OutputPath
    if (-not (Test-Path $parent)) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $AdbExe
    $psi.Arguments = "-s $Serial exec-out screencap -p"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.CreateNoWindow = $true

    $proc = [System.Diagnostics.Process]::new()
    $proc.StartInfo = $psi
    try {
        [void]$proc.Start()
        $fs = [System.IO.File]::Create($OutputPath)
        try {
            $proc.StandardOutput.BaseStream.CopyTo($fs)
        }
        finally {
            $fs.Dispose()
        }
        [void]$proc.WaitForExit(15000)
    }
    finally {
        $proc.Dispose()
    }

    if (-not (Test-Path $OutputPath) -or (Get-Item $OutputPath).Length -lt 1024) {
        return [PSCustomObject]@{ Ok = $false; Path = $OutputPath; UniqueSamples = 0; LooksBlank = $true }
    }

    # Check PNG magic header and sample grid pixel variance to detect blank/solid screens
    $bytes = [System.IO.File]::ReadAllBytes($OutputPath)
    $validPng = ($bytes.Length -gt 8 -and $bytes[0] -eq 0x89 -and $bytes[1] -eq 0x50 -and $bytes[2] -eq 0x4E -and $bytes[3] -eq 0x47)
    if (-not $validPng) {
        return [PSCustomObject]@{ Ok = $false; Path = $OutputPath; UniqueSamples = 0; LooksBlank = $true }
    }

    $uniqueColors = 0
    try {
        Add-Type -AssemblyName System.Drawing -ErrorAction Stop
        $bmp = [System.Drawing.Bitmap]::FromFile($OutputPath)
        try {
            $set = New-Object System.Collections.Generic.HashSet[int]
            $stepX = [Math]::Max(1, [int]($bmp.Width / 24))
            $stepY = [Math]::Max(1, [int]($bmp.Height / 24))
            for ($x = 0; $x -lt $bmp.Width; $x += $stepX) {
                for ($y = 0; $y -lt $bmp.Height; $y += $stepY) {
                    [void]$set.Add($bmp.GetPixel($x, $y).ToArgb())
                }
            }
            $uniqueColors = $set.Count
        }
        finally {
            $bmp.Dispose()
        }
    }
    catch {
        $uniqueColors = -1
    }

    $looksBlank = ($uniqueColors -ge 0 -and $uniqueColors -le 2)
    return [PSCustomObject]@{
        Ok            = (-not $looksBlank)
        Path          = $OutputPath
        UniqueSamples = $uniqueColors
        LooksBlank    = $looksBlank
    }
}
