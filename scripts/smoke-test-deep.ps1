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
    [int]$SoakCycles = 3,
    [string]$ChartSymbol = "SPY",
    [switch]$SkipChartCheck,
    [switch]$TestRotation,
    [switch]$SkipStorageCheck,
    [switch]$SkipInstall,
    [switch]$SkipTabCrawl,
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
$runDir = Join-Path $projectRoot "build\smoke-reports\deep-$timestamp"
$reportPath = Join-Path $runDir "report.txt"

function Add-Log {
    param([string]$Message, [string]$Color = "White")
    Write-Host $Message -ForegroundColor $Color
    $reportLines.Add($Message)
}

try {
    New-Item -ItemType Directory -Path $runDir -Force | Out-Null

    # 0. Version, ADB, APK
    $ver = Resolve-AppVersionInfo -ProjectRoot $projectRoot -ExpectedVersionName $ExpectedVersionName -ExpectedVersionCode $ExpectedVersionCode
    $ExpectedVersionName = $ver.VersionName
    $ExpectedVersionCode = $ver.VersionCode
    $adb = Resolve-AdbExe

    if (-not $SkipInstall) {
        $ApkPath = Resolve-ApkPath -ProjectRoot $projectRoot -ApkPath $ApkPath -ExpectedVersionName $ExpectedVersionName -Variant $Variant
        $apkInfo = Get-Item $ApkPath
        Add-Log "[1/9] APK verified ($Variant): $($apkInfo.Name) ($([Math]::Round($apkInfo.Length / 1MB, 2)) MB)" "Cyan"
    }
    else {
        Add-Log "[1/9] Install skipped (-SkipInstall). Testing currently installed $PackageName ($Variant)." "Cyan"
    }

    # 1. Connect device
    $conn = Connect-AdbTarget -AdbExe $adb -DeviceSerial $DeviceSerial -TargetIp $TargetIp -IpLibraryPath $IpLibraryPath `
        -ScanPortStart $ScanPortStart -ScanPortEnd $ScanPortEnd -ScanBatchSize $ScanBatchSize -ScanTimeoutMs $ScanTimeoutMs
    $targetSerial = $conn.Serial
    Add-Log "[2/9] Device connected ($($conn.Transport)): $targetSerial" "Cyan"
    if ($conn.Transport -eq "Wireless ADB") {
        Add-Log "      NOTE: Network toggle tests are skipped over Wireless ADB to avoid dropping the session." "Gray"
    }

    # 2. Pre-update storage snapshot (debuggable builds only) & install
    $storageBefore = $null
    if (-not $SkipStorageCheck) {
        $storageBefore = Get-AppStorageSnapshot -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
        if ($storageBefore.Supported) {
            Add-Log "[3/9] Pre-update storage snapshot: $($storageBefore.Files.Count) file(s) visible via run-as." "Gray"
        }
        else {
            Add-Log "[3/9] Storage snapshot skipped (app not debuggable or not yet installed)." "Gray"
        }
    }
    else {
        Add-Log "[3/9] Storage snapshot skipped (-SkipStorageCheck)." "Gray"
    }

    if (-not $SkipInstall) {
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

        if ($storageBefore -and $storageBefore.Supported) {
            $storageAfter = Get-AppStorageSnapshot -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
            if ($storageAfter.Supported) {
                $missing = @($storageBefore.Files.Keys | Where-Object { -not $storageAfter.Files.ContainsKey($_) })
                $zeroed = @($storageBefore.Files.Keys | Where-Object { $storageBefore.Files[$_] -gt 0 -and $storageAfter.Files.ContainsKey($_) -and $storageAfter.Files[$_] -eq 0 })
                if ($missing.Count -gt 0) {
                    $failures.Add("Storage files disappeared after install -r: $($missing -join ', ')")
                    Add-Log "FAIL: Storage files lost after upgrade: $($missing -join ', ')" "Red"
                }
                elseif ($zeroed.Count -gt 0) {
                    $warnings.Add("Storage files truncated to 0 bytes after upgrade: $($zeroed -join ', ')")
                    Add-Log "WARN: Storage files truncated to 0 bytes: $($zeroed -join ', ')" "Yellow"
                }
                else {
                    Add-Log "      Storage persistence OK ($($storageAfter.Files.Count) file(s) retained)." "Green"
                }
            }
        }
    }

    # 3. Cold-start launch + screenshot sanity check
    $component = Resolve-LaunchComponent -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
    Add-Log "[4/9] Cold-start via 'am start -W' ($component, ${SettleSeconds}s settle)..." "Cyan"
    & $adb -s $targetSerial shell am force-stop $PackageName | Out-Null
    & $adb -s $targetSerial logcat -c | Out-Null
    & $adb -s $targetSerial shell dumpsys gfxinfo $PackageName reset 2>$null | Out-Null

    $launch = Invoke-AppLaunchTimed -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -Component $component
    if (-not $launch.Ok) {
        $failures.Add("Initial launch failed: $($launch.RawOutput)")
        Add-Log "FAIL: Launch failed." "Red"
    }
    else {
        Add-Log "      Launch OK: TotalTime=$($launch.TotalTimeMs)ms, WaitTime=$($launch.WaitTimeMs)ms" "Green"
    }

    Start-Sleep -Seconds $SettleSeconds
    $shot = Save-SmokeScreenshot -AdbExe $adb -Serial $targetSerial -OutputPath (Join-Path $runDir "01-cold-start.png")
    if ($shot.Ok) {
        Add-Log "      Screenshot OK: 01-cold-start.png ($($shot.UniqueSamples) unique color samples)" "Green"
    }
    else {
        $warnings.Add("Cold-start screenshot appears blank/invalid ($($shot.UniqueSamples) unique colors).")
        Add-Log "WARN: Cold-start screenshot looks blank or failed!" "Yellow"
    }

    # 4. Initial UI dump & safe tab crawl
    Add-Log "[5/9] UI render verification & read-only tab crawl..." "Cyan"
    $ui = Get-UiDumpSummary -AdbExe $adb -Serial $targetSerial
    if ($ui.Success) {
        Add-Log "      UI nodes: $($ui.NodeCount), SHADOW badge: $($ui.HasShadowBadge), clipped: $($ui.ClippedCount)" "Gray"
        if ($ui.CrashDialog) { $failures.Add("Crash/ANR dialog visible on screen.") }
        if (-not $ui.HasShadowBadge) { $warnings.Add("SHADOW badge not visible on cold start.") }
        if (-not $SkipTabCrawl) {
            foreach ($tabLabel in @("Scanner", "Regime", "Sentinel", "Settings", "Portfolio")) {
                $tab = $ui.SafeTabs | Where-Object { $_.Label -eq $tabLabel } | Select-Object -First 1
                if (-not $tab) { continue }
                & $adb -s $targetSerial shell input tap $tab.X $tab.Y | Out-Null
                Start-Sleep -Milliseconds 900
                $pidCheck = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
                if ([string]::IsNullOrWhiteSpace($pidCheck)) {
                    $failures.Add("App died after tapping tab '$tabLabel'.")
                    Add-Log "FAIL: App died on tab '$tabLabel'!" "Red"
                    break
                }
                Add-Log "      Tab '$tabLabel' OK (PID $pidCheck)" "Green"
            }
        }
    }
    else {
        $warnings.Add("Initial uiautomator dump failed.")
        Add-Log "WARN: Initial uiautomator dump failed." "Yellow"
    }

    # 5b. Deep Chart WebView + Custom thinkScript walkthrough (with screenshots & read-only Validate)
    Add-Log "[6/10] Chart WebView & custom thinkScript walkthrough ($ChartSymbol)..." "Cyan"
    if ($SkipChartCheck) {
        Add-Log "      Skipped (-SkipChartCheck)." "Gray"
    }
    else {
        $ctRes = Invoke-ChartAndThinkScriptCheck -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -Symbol $ChartSymbol -ScreenshotDir $runDir
        foreach ($n in $ctRes.Notes) { Add-Log "      $n" "Green" }
        foreach ($w in $ctRes.Warnings) { $warnings.Add($w); Add-Log "WARN: $w" "Yellow" }
        foreach ($f in $ctRes.Failures) { $failures.Add($f); Add-Log "FAIL: $f" "Red" }
    }

    # 6. Process-death & state-restoration torture test
    Add-Log "[7/10] Process-death & state-restoration test (HOME -> am kill -> relaunch)..." "Cyan"
    $pidBeforeKill = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
    & $adb -s $targetSerial shell input keyevent KEYCODE_HOME | Out-Null
    Start-Sleep -Milliseconds 1200
    & $adb -s $targetSerial shell am kill $PackageName | Out-Null
    Start-Sleep -Milliseconds 1200
    $pidAfterKill = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
    $relaunch = Invoke-AppLaunchTimed -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -Component $component
    Start-Sleep -Seconds 3
    $pidRestored = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
    if (-not $relaunch.Ok -or [string]::IsNullOrWhiteSpace($pidRestored)) {
        $failures.Add("App failed to restore cleanly after process death (am kill).")
        Add-Log "FAIL: Process-death restoration failed!" "Red"
    }
    else {
        $killNote = if ([string]::IsNullOrWhiteSpace($pidAfterKill)) { "killed -> new PID $pidRestored" } else { "remained PID $pidAfterKill -> foreground PID $pidRestored" }
        Add-Log "      Process-death restore OK (was $pidBeforeKill; $killNote; TotalTime=$($relaunch.TotalTimeMs)ms)" "Green"
        $uiRestored = Get-UiDumpSummary -AdbExe $adb -Serial $targetSerial
        if ($uiRestored.CrashDialog) { $failures.Add("Crash dialog after process-death restore.") }
        if ($uiRestored.Success -and -not $uiRestored.HasShadowBadge) {
            $warnings.Add("SHADOW badge not visible after process-death restore.")
        }
    }

    # 7. Resource & leak soak check (PSS, threads, open FDs)
    Add-Log "[8/10] Resource & leak soak ($SoakCycles foreground/background cycles)..." "Cyan"
    $baseline = Get-ProcessStats -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
    Add-Log "      Baseline: PSS=$($baseline.TotalPssMb)MB | Threads=$($baseline.ThreadCount) | FDs=$($baseline.FdCount)" "Gray"
    $finalStats = $baseline
    for ($c = 1; $c -le $SoakCycles; $c++) {
        & $adb -s $targetSerial shell input keyevent KEYCODE_HOME | Out-Null
        Start-Sleep -Milliseconds 800
        & $adb -s $targetSerial shell am send-trim-memory $PackageName RUNNING_CRITICAL 2>$null | Out-Null
        Start-Sleep -Milliseconds 600
        [void](Invoke-AppLaunchTimed -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -Component $component)
        Start-Sleep -Milliseconds 1200
        $finalStats = Get-ProcessStats -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
        Add-Log "      Cycle ${c}/${SoakCycles}: PSS=$($finalStats.TotalPssMb)MB | Threads=$($finalStats.ThreadCount) | FDs=$($finalStats.FdCount)" "Gray"
        if ([string]::IsNullOrWhiteSpace($finalStats.PidString)) {
            $failures.Add("App died during soak cycle $c.")
            break
        }
    }
    if ($baseline.TotalPssMb -gt 0 -and $finalStats.TotalPssMb -gt 0) {
        $pssDelta = [Math]::Round($finalStats.TotalPssMb - $baseline.TotalPssMb, 2)
        if ($pssDelta -gt 20 -and ($pssDelta / $baseline.TotalPssMb) -gt 0.20) {
            $warnings.Add("PSS memory grew by ${pssDelta}MB during soak ($($baseline.TotalPssMb) -> $($finalStats.TotalPssMb)MB).")
            Add-Log "WARN: Significant PSS growth (+${pssDelta}MB) across soak cycles." "Yellow"
        }
    }
    if ($baseline.FdCount -gt 0 -and $finalStats.FdCount -gt 0) {
        $fdDelta = $finalStats.FdCount - $baseline.FdCount
        if ($fdDelta -gt 30) {
            $warnings.Add("Open FD count grew by +$fdDelta during soak ($($baseline.FdCount) -> $($finalStats.FdCount)).")
            Add-Log "WARN: Open FD growth (+$fdDelta) across soak cycles." "Yellow"
        }
    }

    # 8. Config-change & accessibility stress (always restored in finally)
    Add-Log "[9/10] Config-change stress (dark/light mode, font_scale=1.3$(if ($TestRotation) { ', rotation' }))..." "Cyan"
    $origNight = ((& $adb -s $targetSerial shell cmd uimode night 2>$null) -join " ").Trim()
    $origFontScale = ((& $adb -s $targetSerial shell settings get system font_scale 2>$null) -join " ").Trim()
    $origAccel = ((& $adb -s $targetSerial shell settings get system accelerometer_rotation 2>$null) -join " ").Trim()
    $origRot = ((& $adb -s $targetSerial shell settings get system user_rotation 2>$null) -join " ").Trim()

    try {
        $targetNight = if ($origNight -match "yes") { "no" } else { "yes" }
        & $adb -s $targetSerial shell cmd uimode night $targetNight 2>$null | Out-Null
        Start-Sleep -Milliseconds 1200
        & $adb -s $targetSerial shell settings put system font_scale 1.3 2>$null | Out-Null
        Start-Sleep -Milliseconds 1200
        $uiScaled = Get-UiDumpSummary -AdbExe $adb -Serial $targetSerial
        if ($uiScaled.Success) {
            Add-Log "      Theme+font_scale=1.3 OK (nodes=$($uiScaled.NodeCount), clipped=$($uiScaled.ClippedCount))" "Green"
            if ($uiScaled.ClippedCount -gt 0) {
                $warnings.Add("Font-scale 1.3 produced $($uiScaled.ClippedCount) clipped labeled node(s).")
            }
        }
        $pidCfg = ((& $adb -s $targetSerial shell pidof $PackageName 2>$null) -join " ").Trim()
        if ([string]::IsNullOrWhiteSpace($pidCfg)) {
            $failures.Add("Process died during theme/font_scale change.")
        }

        if ($TestRotation) {
            & $adb -s $targetSerial shell settings put system accelerometer_rotation 0 2>$null | Out-Null
            & $adb -s $targetSerial shell settings put system user_rotation 1 2>$null | Out-Null
            Start-Sleep -Milliseconds 1500
            $rotShot = Save-SmokeScreenshot -AdbExe $adb -Serial $targetSerial -OutputPath (Join-Path $runDir "02-landscape.png")
            $uiRot = Get-UiDumpSummary -AdbExe $adb -Serial $targetSerial
            if (-not $rotShot.Ok -or $uiRot.CrashDialog) {
                $warnings.Add("Landscape rotation check flagged blank screenshot or dialog.")
            }
            else {
                Add-Log "      Rotation (landscape) OK (nodes=$($uiRot.NodeCount), screenshot colors=$($rotShot.UniqueSamples))" "Green"
            }
        }
    }
    finally {
        $restoreNight = if ($origNight -match "yes") { "yes" } elseif ($origNight -match "no") { "no" } else { "auto" }
        & $adb -s $targetSerial shell cmd uimode night $restoreNight 2>$null | Out-Null
        if ($origFontScale -match '^\d+(\.\d+)?$') {
            & $adb -s $targetSerial shell settings put system font_scale $origFontScale 2>$null | Out-Null
        }
        if ($TestRotation) {
            if ($origRot -match '^[0-3]$') { & $adb -s $targetSerial shell settings put system user_rotation $origRot 2>$null | Out-Null }
            if ($origAccel -match '^[01]$') { & $adb -s $targetSerial shell settings put system accelerometer_rotation $origAccel 2>$null | Out-Null }
        }
        Add-Log "      Original device display/theme/font settings restored." "Gray"
    }

    # 9. Final tiered logcat + exit-info + report
    Add-Log "[10/10] Final tiered logcat & exit-info audit..." "Cyan"
    $endStats = Get-ProcessStats -AdbExe $adb -Serial $targetSerial -Pkg $PackageName
    $diag = Get-LogcatDiagnostics -AdbExe $adb -Serial $targetSerial -Pkg $PackageName -PidString $endStats.PidString
    if ($diag.CrashHits.Count -gt 0) {
        $failures.Add("Crash buffer hits: $($diag.CrashHits.Count)")
        Add-Log "FAIL: Crash buffer hits ($($diag.CrashHits.Count)):" "Red"
        $diag.CrashHits | Select-Object -First 15 | ForEach-Object { Add-Log "      $_" "Red" }
    }
    if ($diag.FailHits.Count -gt 0) {
        $failures.Add("Logcat FAIL hits: $($diag.FailHits.Count)")
        Add-Log "FAIL: High-severity logcat errors ($($diag.FailHits.Count)):" "Red"
        $diag.FailHits | Select-Object -First 20 | ForEach-Object { Add-Log "      $_" "Red" }
    }
    if ($diag.WarnHits.Count -gt 0) {
        $warnings.Add("Logcat WARN hits: $($diag.WarnHits.Count)")
        Add-Log "WARN: Non-fatal logcat warnings ($($diag.WarnHits.Count)):" "Yellow"
        $diag.WarnHits | Select-Object -First 25 | ForEach-Object { Add-Log "      $_" "Yellow" }
    }
    if ($diag.CrashHits.Count -eq 0 -and $diag.FailHits.Count -eq 0) {
        Add-Log "      Crash buffer & high-severity logcat clean (0 FAIL, $($diag.WarnHits.Count) WARN)." "Green"
    }

    $exitReasons = @(Get-RecentExitInfo -AdbExe $adb -Serial $targetSerial -Pkg $PackageName)
    if ($exitReasons.Count -gt 0) {
        Add-Log "      Recent exit-info entries:" "Gray"
        foreach ($er in $exitReasons) { Add-Log "        $er" "Gray" }
    }

    [System.IO.File]::WriteAllText($reportPath, ($reportLines -join "`n") + "`n", [System.Text.UTF8Encoding]::new($false))
    Write-Host "`nDeep report & screenshots saved: $runDir" -ForegroundColor Gray

    if ($failures.Count -gt 0) {
        Write-Host "DEEP SMOKE TEST FAILED ($($failures.Count) FAIL, $($warnings.Count) WARN)." -ForegroundColor Red
        exit 1
    }
    if ($Strict -and $warnings.Count -gt 0) {
        Write-Host "DEEP SMOKE TEST FAILED under -Strict ($($warnings.Count) WARN)." -ForegroundColor Red
        exit 1
    }
    Write-Host "DEEP SMOKE TEST PASSED (0 FAIL, $($warnings.Count) WARN)." -ForegroundColor Green
    exit 0
}
catch {
    Write-Error $_.Exception.Message
    exit 1
}
