param(
    [string]$ApkPath = "",
    [string]$PackageName = "com.schwabquant.app",
    [string]$ExpectedVersionName = "",
    [int]$ExpectedVersionCode = 0,
    [ValidateSet("debug", "release")]
    [string]$Variant = "debug",
    [string]$DeviceSerial = "",
    [string]$TargetIp = "",
    [string]$IpLibraryPath = "",
    [int]$ScanPortStart = 30000,
    [int]$ScanPortEnd = 60999,
    [int]$ScanBatchSize = 512,
    [int]$ScanTimeoutMs = 250,
    [int]$SettleSeconds = 5,
    [int]$MaxColdStartMs = 3000,
    [double]$MaxJankPct = 15.0,
    [string]$ChartSymbol = "SPY",
    [switch]$SkipChartCheck,
    [switch]$SkipTabCrawl,
    [switch]$SkipInstall,
    [switch]$Strict
)

$ErrorActionPreference = "Continue"
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot "adb-connect.ps1")

if ([string]::IsNullOrWhiteSpace($IpLibraryPath)) {
    $IpLibraryPath = Join-Path $PSScriptRoot "adb-ip-library.json"
}

$warnings = New-Object System.Collections.Generic.List[string]
$failures = New-Object System.Collections.Generic.List[string]
$reportLines = New-Object System.Collections.Generic.List[string]
$timestamp = Get-Date -Format "yyyyMMdd-HHmmss"
$reportDir = Join-Path $projectRoot "build\smoke-reports"
$reportPath = Join-Path $reportDir "extended-$timestamp.txt"

function Add-Log {
    param([string]$Message, [string]$Color = "White")
    Write-Host $Message -ForegroundColor $Color
    $reportLines.Add($Message)
}

try {
    # 0. Version & ADB & APK resolution
    $ver = Resolve-AppVersionInfo -ProjectRoot $projectRoot -ExpectedVersionName $ExpectedVersionName -ExpectedVersionCode $ExpectedVersionCode
    $ExpectedVersionName = $ver.VersionName
    $ExpectedVersionCode = $ver.VersionCode
    $adb = Resolve-AdbExe

    if (-not $SkipInstall) {
        $ApkPath = Resolve-ApkPath -ProjectRoot $projectRoot -ApkPath $ApkPath -ExpectedVersionName $ExpectedVersionName -Variant $Variant
        $apkInfo = Get-Item $ApkPath
        Add-Log "[1/7] APK verified ($Variant): $($apkInfo.Name) ($([Math]::Round($apkInfo.Length / 1MB, 2)) MB, modified $($apkInfo.LastWriteTime))" "Cyan"
    }
    else {
        Add-Log "[1/7] Install skipped (-SkipInstall). Testing currently installed $PackageName." "Cyan"
    }

    # 1. Connect device via mDNS / IP library / port scan
    $conn = Connect-AdbTarget -AdbExe $adb -DeviceSerial $DeviceSerial -TargetIp $TargetIp -IpLibraryPath $IpLibraryPath `
        -ScanPortStart $ScanPortStart -ScanPortEnd $ScanPortEnd -ScanBatchSize $ScanBatchSize -ScanTimeoutMs $ScanTimeoutMs
    $targetSerial = $conn.Serial
    Add-Log "[2/7] Device connected ($($conn.Transport)): $targetSerial" "Cyan"

    # 2. Pre-update version & install
    $before = Get-InstalledVersion -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
    if ($before) {
        Add-Log "[3/7] Existing install: V$($before.Name) (versionCode=$($before.Code))" "Gray"
    }
    else {
        Add-Log "[3/7] No existing install detected (fresh install)." "Gray"
    }

    if (-not $SkipInstall) {
        Write-Host "      Installing update over $($conn.Transport) (adb install -r)..." -ForegroundColor Cyan
        $installOut = & $adb -s $targetSerial install -r "$ApkPath" 2>&1
        $installExit = $LASTEXITCODE
        $installOut | ForEach-Object { Write-Host "      $_" }
        if ($installExit -ne 0 -or -not ($installOut -match "Success")) {
            throw "APK update failed (exit=$installExit)."
        }
        $after = Get-InstalledVersion -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
        if (-not $after -or $after.Name -ne $ExpectedVersionName -or $after.Code -ne $ExpectedVersionCode) {
            throw "Version mismatch after install! Expected V$ExpectedVersionName ($ExpectedVersionCode), got V$($after.Name) ($($after.Code))."
        }
        Add-Log "      Verified installed version: V$($after.Name) (versionCode=$($after.Code))" "Green"
    }

    # 3. Timed cold start (am start -W) + focus check
    $component = Resolve-LaunchComponent -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
    Add-Log "[4/7] Cold-start launch via 'am start -W' ($component, ${SettleSeconds}s settle)..." "Cyan"
    & $adb -s $targetSerial shell am force-stop $PackageName | Out-Null
    & $adb -s $targetSerial logcat -c | Out-Null
    & $adb -s $targetSerial shell dumpsys gfxinfo $PackageName reset 2>$null | Out-Null

    $launch = Invoke-AppLaunchTimed -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -Component $component
    if (-not $launch.Ok) {
        $failures.Add("am start -W failed for ${component}: $($launch.RawOutput)")
        Add-Log "FAIL: Launch failed (status=$($launch.Status))" "Red"
    }
    else {
        Add-Log "      Launch OK: TotalTime=$($launch.TotalTimeMs)ms, WaitTime=$($launch.WaitTimeMs)ms, Activity=$($launch.Activity)" "Green"
        if ($launch.TotalTimeMs -gt $MaxColdStartMs) {
            $warnings.Add("Slow cold start: $($launch.TotalTimeMs)ms > ${MaxColdStartMs}ms")
            Add-Log "WARN: Cold start $($launch.TotalTimeMs)ms exceeded threshold ${MaxColdStartMs}ms" "Yellow"
        }
    }

    Start-Sleep -Seconds $SettleSeconds
    $focus = Get-FocusedWindow -AdbExe $adb -Serial $targetSerial
    Add-Log "      Focus: $focus" "Gray"
    if ($focus -and $focus -notmatch [regex]::Escape($PackageName)) {
        $warnings.Add("Focused window is not ${PackageName}: $focus")
        Add-Log "WARN: App does not hold window focus ($focus)" "Yellow"
    }

    # 4. UI render verification (uiautomator)
    Add-Log "[5/7] Verifying UI hierarchy (uiautomator dump)..." "Cyan"
    $ui = Get-UiDumpSummary -AdbExe $adb -Serial $targetSerial
    if (-not $ui.Success) {
        $warnings.Add("uiautomator dump returned empty/unparseable XML")
        Add-Log "WARN: Could not parse UI hierarchy dump." "Yellow"
    }
    else {
        Add-Log "      UI nodes: $($ui.NodeCount), unique labels: $($ui.VisibleTexts.Count), SHADOW badge: $($ui.HasShadowBadge), clipped: $($ui.ClippedCount)" "Gray"
        if ($ui.CrashDialog) {
            $failures.Add("System crash/ANR dialog detected on screen.")
            Add-Log "FAIL: System crash/ANR dialog detected on screen!" "Red"
        }
        if ($ui.NodeCount -lt 5) {
            $warnings.Add("Very low UI node count ($($ui.NodeCount)); possible blank/stuck render.")
            Add-Log "WARN: Very low UI node count ($($ui.NodeCount))." "Yellow"
        }
        if (-not $ui.HasShadowBadge) {
            $warnings.Add("SHADOW mode indicator not visible in initial UI dump.")
            Add-Log "WARN: SHADOW safety indicator not found in initial UI tree (verify live/shadow state manually)." "Yellow"
        }
        if ($ui.ClippedCount -gt 0) {
            $warnings.Add("Detected $($ui.ClippedCount) labeled UI node(s) with zero/negative bounds.")
            Add-Log "WARN: $($ui.ClippedCount) labeled node(s) have zero/negative bounds." "Yellow"
        }
    }

    # 5. Safe read-only top-level tab navigation pass
    Add-Log "[6/7] Read-only top-level tab crawl..." "Cyan"
    if ($SkipTabCrawl) {
        Add-Log "      Skipped (-SkipTabCrawl)." "Gray"
    }
    elseif (-not $ui.Success -or $ui.SafeTabs.Count -eq 0) {
        Add-Log "      No safe bottom-nav tabs discovered in UI dump; skipping crawl." "Yellow"
    }
    else {
        $crawlOrder = @("Scanner", "Regime", "Sentinel", "Settings", "Portfolio")
        foreach ($tabLabel in $crawlOrder) {
            $tab = $ui.SafeTabs | Where-Object { $_.Label -eq $tabLabel } | Select-Object -First 1
            if (-not $tab) { continue }
            & $adb -s $targetSerial shell input tap $tab.X $tab.Y | Out-Null
            Start-Sleep -Milliseconds 900
            $pidNow = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
            if ([string]::IsNullOrWhiteSpace($pidNow)) {
                $failures.Add("Process died after tapping tab '$tabLabel' ($($tab.X), $($tab.Y)).")
                Add-Log "FAIL: App crashed after opening tab '$tabLabel'!" "Red"
                break
            }
            Add-Log "      Tab '$tabLabel' OK (PID $pidNow)" "Green"
        }
    }

    # 6. Read-only Chart + Custom thinkScript walkthrough
    Add-Log "[7/8] Chart WebView & custom thinkScript walkthrough ($ChartSymbol)..." "Cyan"
    if ($SkipChartCheck) {
        Add-Log "      Skipped (-SkipChartCheck)." "Gray"
    }
    else {
        $ctRes = Invoke-ChartAndThinkScriptCheck -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -Symbol $ChartSymbol
        foreach ($n in $ctRes.Notes) { Add-Log "      $n" "Green" }
        foreach ($w in $ctRes.Warnings) { $warnings.Add($w); Add-Log "WARN: $w" "Yellow" }
        foreach ($f in $ctRes.Failures) { $failures.Add($f); Add-Log "FAIL: $f" "Red" }
    }

    # 7. Process health, gfxinfo, meminfo, exit-info, and tiered logcat scan
    Add-Log "[8/8] Checking process health, metrics, and tiered logcat..." "Cyan"
    $stats = Get-ProcessStats -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
    if ([string]::IsNullOrWhiteSpace($stats.PidString)) {
        $failures.Add("Process $PackageName is not running at end of test.")
        Add-Log "FAIL: Process $PackageName is not running." "Red"
    }
    else {
        Add-Log "      Alive PID: $($stats.PidString) | PSS: $($stats.TotalPssMb) MB | Threads: $($stats.ThreadCount) | FDs: $($stats.FdCount)" "Green"
        if ($stats.TotalFrames -ge 0 -and $stats.JankyPct -ge 0) {
            $jankColor = if ($stats.JankyPct -gt $MaxJankPct) { "Yellow" } else { "Green" }
            Add-Log "      Frames: $($stats.TotalFrames) | Janky: $($stats.JankyFrames) ($($stats.JankyPct)%)" $jankColor
            if ($stats.JankyPct -gt $MaxJankPct) {
                $warnings.Add("High jank ratio: $($stats.JankyPct)% > $MaxJankPct%")
            }
        }
    }

    $exitReasons = @(Get-RecentExitInfo -AdbExe $adb -Serial $targetSerial -Pkg $PackageName)
    if ($exitReasons.Count -gt 0) {
        Add-Log "      Recent exit-info entries (historical):" "Gray"
        foreach ($er in $exitReasons) { Add-Log "        $er" "Gray" }
    }

    $diag = Get-LogcatDiagnostics -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -PidString $stats.PidString
    if ($diag.CrashHits.Count -gt 0) {
        $failures.Add("Crash buffer contains $($diag.CrashHits.Count) fatal entry line(s).")
        Add-Log "FAIL: Crash buffer hits ($($diag.CrashHits.Count)):" "Red"
        $diag.CrashHits | Select-Object -First 15 | ForEach-Object { Add-Log "      $_" "Red" }
    }
    else {
        Add-Log "      Crash buffer clean (0 fatal crashes)" "Green"
    }

    if ($diag.FailHits.Count -gt 0) {
        $failures.Add("Logcat contains $($diag.FailHits.Count) high-severity FAIL line(s).")
        Add-Log "FAIL: High-severity logcat errors ($($diag.FailHits.Count)):" "Red"
        $diag.FailHits | Select-Object -First 20 | ForEach-Object { Add-Log "      $_" "Red" }
    }
    else {
        Add-Log "      High-severity logcat errors: 0" "Green"
    }

    if ($diag.WarnHits.Count -gt 0) {
        $warnings.Add("Logcat contains $($diag.WarnHits.Count) non-fatal WARN line(s).")
        Add-Log "WARN: Non-fatal logcat warnings ($($diag.WarnHits.Count)):" "Yellow"
        $diag.WarnHits | Select-Object -First 20 | ForEach-Object { Add-Log "      $_" "Yellow" }
    }
    else {
        Add-Log "      Non-fatal logcat warnings: 0" "Green"
    }

    # Save report
    if (-not (Test-Path $reportDir)) { New-Item -ItemType Directory -Path $reportDir -Force | Out-Null }
    [System.IO.File]::WriteAllText($reportPath, ($reportLines -join "`n") + "`n", [System.Text.UTF8Encoding]::new($false))
    Write-Host "`nReport saved: $reportPath" -ForegroundColor Gray

    if ($failures.Count -gt 0) {
        Write-Host "EXTENDED SMOKE TEST FAILED ($($failures.Count) FAIL, $($warnings.Count) WARN)." -ForegroundColor Red
        exit 1
    }
    if ($Strict -and $warnings.Count -gt 0) {
        Write-Host "EXTENDED SMOKE TEST FAILED under -Strict ($($warnings.Count) WARN)." -ForegroundColor Red
        exit 1
    }
    Write-Host "EXTENDED SMOKE TEST PASSED (0 FAIL, $($warnings.Count) WARN)." -ForegroundColor Green
    exit 0
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
