param(
    [ValidateSet("minor", "patch", "major", "none")]
    [string]$Bump = "none",

    [ValidateSet("debug", "release")]
    [string]$Variant = "debug",

    [switch]$Install
)

$ErrorActionPreference = "Stop"

$projectRoot = Split-Path -Parent $PSScriptRoot
$gradlewFast = Join-Path $PSScriptRoot "gradlew-fast.ps1"
$smokeTest = Join-Path $PSScriptRoot "smoke-test.ps1"

if (-not (Test-Path $gradlewFast)) {
    throw "gradlew-fast.ps1 not found at '$gradlewFast'"
}

if ($Bump -ne "none") {
    Write-Host "==> Bumping version ($Bump)..."
    & $gradlewFast bumpVersion "-Pbump=$Bump" --console=plain
    if ($LASTEXITCODE -ne 0) {
        throw "bumpVersion failed with exit code $LASTEXITCODE"
    }
}

$assembleTask = ":app:assemble" + $Variant.Substring(0, 1).ToUpper() + $Variant.Substring(1).ToLower()
Write-Host "==> Building ($assembleTask) + Running Unit Tests..."
& $gradlewFast printVersion :app:compileDebugKotlin :app:testDebugUnitTest $assembleTask --console=plain
if ($LASTEXITCODE -ne 0) {
    throw "Gradle iteration build failed with exit code $LASTEXITCODE"
}

$apkDir = Join-Path $projectRoot "releases\$Variant"
$apk = Get-ChildItem -Path $apkDir -Filter "SchwabQuant-V*-$Variant*.apk" -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1

if (-not $apk) {
    throw "No stamped APK matching SchwabQuant-V*-$Variant*.apk found under $apkDir"
}

$sizeMb = [math]::Round($apk.Length / 1MB, 2)
Write-Host "==> Stamped APK Ready: $($apk.FullName) ($sizeMb MB)"

if ($Install) {
    if (-not (Test-Path $smokeTest)) {
        throw "smoke-test.ps1 not found at '$smokeTest'"
    }
    Write-Host "==> Running smoke-test.ps1..."
    & $smokeTest -ApkPath $apk.FullName
    if ($LASTEXITCODE -ne 0) {
        throw "smoke-test.ps1 failed with exit code $LASTEXITCODE"
    }
}
