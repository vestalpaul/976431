# Runtime Environment — SchwabQuantAndroid

## Gradle & Build Wrappers (Windows PowerShell)
- **Standard Wrapper:** `.\gradlew.bat`
- **Fast Mirror Wrapper:** `.\scripts\gradlew-fast.ps1` (robocopy-mirrors repo to `localBuildDir` / `C:\BuildCache\SchwabQuantAndroid-work`, syncs `version.properties`, Room schemas `>= 6`, and `releases/` APKs back).
- **Iteration Runner:** `.\scripts\build-iteration.ps1` (`-Bump minor|patch|major|none`, `-Variant debug|release`, `-Install`).

## Shell & Recursive File Scanning (Windows PowerShell)
- **Windows PowerShell No-Globstar Rule (CRITICAL):** PowerShell does NOT expand POSIX `**` recursively (`**` matches only 1 directory level). NEVER use `**` globs in PowerShell commands to locate nested Android source/asset files or run negative hygiene scans (`android.util.Log`, `println(`, `printStackTrace(`, caller audits). Always use native IDE search tools (`find_by_name`/`grep_search`), `rg`, or explicit `Get-ChildItem -LiteralPath <dir> -Filter <pattern> -Recurse -File`, and verify scanned file count > 0 before asserting zero matches.

## Toolchain & SDK Versions (`gradle.properties`, `app/build.gradle.kts`, `libs.versions.toml`)
- **Gradle JBR:** `C:/Program Files/Android/Android Studio/jbr` (Java `17` bytecode target `JvmTarget.JVM_17`).
- **SDK:** `compileSdk = 36`, `minSdk = 28`, `targetSdk = 35`.
- **Stack:** Kotlin `2.2.21`, AGP `9.1.0`, KSP `2.3.12`, Hilt `2.59.2`, Room `2.8.5` (DB v6), Compose BOM `2026.03.00`, Kotlinx Serialization `1.8.1`, Tink `1.16.0`, JUnit `5.12.2`.

## Environment & Property Names (Names Only — No Values)
- **Local Config:** `local.properties` (`sdk.dir`, `localBuildDir`); optional `keystore.properties`.
- **Signing / Build Env Vars:** `SCHWABQUANT_STORE_FILE`, `SCHWABQUANT_STORE_PASSWORD`, `SCHWABQUANT_KEY_ALIAS`, `SCHWABQUANT_KEY_PASSWORD`, `SCHWABQUANT_LOCAL_BUILD_DIR`.

## ADB, Device Hub & Networking
- **ADB:** `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`; cold-start smoke test via `.\scripts\smoke-test.ps1` (`adb install -r` preserves Room DB & Tink vault).
- **Endpoints (`NetworkModule.kt`):** `https://api.schwabapi.com/`, `/trader/v1/`, `/marketdata/v1/`; OAuth deep link `schwabquant://oauth/callback`.
- **Local Backend Bridge:** None in current codebase (`NetworkModule.kt` connects directly to `https://api.schwabapi.com/`; `10.0.2.2` / port `8080` is not referenced).
