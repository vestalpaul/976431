$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
$localPropsPath = Join-Path $repoRoot "local.properties"
$localBuildRoot = $null

if (Test-Path $localPropsPath) {
    foreach ($line in Get-Content $localPropsPath -Encoding UTF8) {
        if ($line -match '^\s*localBuildDir\s*=\s*(.+?)\s*$') {
            $localBuildRoot = $Matches[1].Trim()
            break
        }
    }
}

if ([string]::IsNullOrWhiteSpace($localBuildRoot)) {
    if (-not [string]::IsNullOrWhiteSpace($env:SCHWABQUANT_LOCAL_BUILD_DIR)) {
        $localBuildRoot = $env:SCHWABQUANT_LOCAL_BUILD_DIR.Trim()
    }
    else {
        $localBuildRoot = "C:\BuildCache\SchwabQuantAndroid"
    }
}

$localBuildRoot = $localBuildRoot -replace '\\:', ':' -replace '\\\\', '\' -replace '/', '\'
$workMirror = "$localBuildRoot-work"
$projectCacheDir = Join-Path $localBuildRoot ".gradle"

if (-not (Test-Path $workMirror)) {
    New-Item -ItemType Directory -Path $workMirror -Force | Out-Null
}
if (-not (Test-Path $projectCacheDir)) {
    New-Item -ItemType Directory -Path $projectCacheDir -Force | Out-Null
}

& robocopy "$repoRoot" "$workMirror" /MIR /FFT /NFL /NDL /NJH /NJS /NP /XD ".git" ".gradle" ".kotlin" "build" "app\build" "releases" ".idea" | Out-Null
if ($LASTEXITCODE -ge 8) {
    throw "robocopy mirror to '$workMirror' failed with exit code $LASTEXITCODE"
}

$isReleaseR8Task = @($args | Where-Object { $_ -match '(^|:)(assembleRelease|bundleRelease|minifyReleaseWithR8)$' }).Count -gt 0
$missingRulesCandidates = @(
    (Join-Path $workMirror "app\build\outputs\mapping\release\missing_rules.txt"),
    (Join-Path $localBuildRoot "app\outputs\mapping\release\missing_rules.txt")
) | Select-Object -Unique

if ($isReleaseR8Task) {
    foreach ($candidatePath in $missingRulesCandidates) {
        if (Test-Path $candidatePath) {
            Remove-Item -Path $candidatePath -Force -ErrorAction SilentlyContinue
        }
    }
}

$gradleExit = 0
Push-Location $workMirror
try {
    & (Join-Path $workMirror "gradlew.bat") --project-cache-dir "$projectCacheDir" @args
    $gradleExit = $LASTEXITCODE
}
finally {
    Pop-Location
}

if ($gradleExit -eq 0) {
    if ($args -contains "bumpVersion") {
        $mirrorVer = Join-Path $workMirror "version.properties"
        if (Test-Path $mirrorVer) {
            Copy-Item -Path $mirrorVer -Destination (Join-Path $repoRoot "version.properties") -Force
        }
    }

    $mirrorSchemasRoot = Join-Path $workMirror "app\schemas"
    $repoSchemasRoot = Join-Path $repoRoot "app\schemas"
    if (Test-Path $mirrorSchemasRoot) {
        $legacyFrozen = @("1.json", "2.json", "3.json", "4.json", "5.json", "6.json", "7.json")
        Get-ChildItem -Path $mirrorSchemasRoot -Recurse -Filter "*.json" | ForEach-Object {
            if ($legacyFrozen -contains $_.Name) { return }
            $relPath = $_.FullName.Substring($mirrorSchemasRoot.Length).TrimStart('\')
            $destFile = Join-Path $repoSchemasRoot $relPath
            $destDir = Split-Path -Parent $destFile
            if (-not (Test-Path $destDir)) {
                New-Item -ItemType Directory -Path $destDir -Force | Out-Null
            }
            Copy-Item -Path $_.FullName -Destination $destFile -Force
        }
    }

    $mirrorReleases = Join-Path $workMirror "releases"
    if (Test-Path $mirrorReleases) {
        foreach ($variant in @("debug", "release")) {
            $srcVarDir = Join-Path $mirrorReleases $variant
            if (-not (Test-Path $srcVarDir)) { continue }
            $dstVarDir = Join-Path $repoRoot "releases\$variant"
            if (-not (Test-Path $dstVarDir)) {
                New-Item -ItemType Directory -Path $dstVarDir -Force | Out-Null
            }
            Get-ChildItem -Path $srcVarDir -File | Where-Object {
                $_.Name -like "SchwabQuant-*.apk" -or $_.Name -eq "output-metadata.json"
            } | ForEach-Object {
                Copy-Item -Path $_.FullName -Destination (Join-Path $dstVarDir $_.Name) -Force
            }
        }
    }
}

if ($gradleExit -eq 0 -and $isReleaseR8Task) {
    $nonEmptyMissingRules = @()
    foreach ($candidatePath in $missingRulesCandidates) {
        if ((Test-Path $candidatePath) -and ((Get-Item $candidatePath).Length -gt 0)) {
            $nonEmptyMissingRules += $candidatePath
        }
    }
    if ($nonEmptyMissingRules.Count -gt 0) {
        Write-Host "============================================================" -ForegroundColor Red
        Write-Host "R8 GATE FAILED: missing_rules.txt generated during release build!" -ForegroundColor Red
        Write-Host "============================================================" -ForegroundColor Red
        foreach ($path in $nonEmptyMissingRules) {
            Write-Host "File: $path" -ForegroundColor Red
            Get-Content -Path $path -Encoding UTF8 | ForEach-Object { Write-Host $_ -ForegroundColor Red }
        }
        exit 1
    }
    Write-Host "R8 Gate PASSED: No missing_rules.txt generated." -ForegroundColor Green
}

exit $gradleExit
