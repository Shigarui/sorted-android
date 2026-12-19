# Sorted Android build. Run from this folder:
#   powershell -ExecutionPolicy Bypass -File .\build.ps1            (debug APK -> Sorted-debug.apk)
#   powershell -ExecutionPolicy Bypass -File .\build.ps1 -Install   (also installs on the phone over USB)
#   powershell -ExecutionPolicy Bypass -File .\build.ps1 -Release   (unsigned release APK for external signing)
#   powershell -ExecutionPolicy Bypass -File .\build.ps1 -Test      (run JVM unit tests)
param([switch]$Install, [switch]$Release, [switch]$Test)
$ErrorActionPreference = "Continue"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Here
$App = "Sorted"
function Say($m, $c = "Cyan") { Write-Host $m -ForegroundColor $c }

# --- JDK 17
$jdk = $null
if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\java.exe")) {
    $v = cmd /c "`"$env:JAVA_HOME\bin\java.exe`" -version 2>&1" | Out-String
    if ($v -match '"17\.') { $jdk = $env:JAVA_HOME }
}
if (-not $jdk) {
    $jdk = Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $jdk) {
    Say "Installing JDK 17 (Eclipse Temurin)..." Yellow
    winget install --id EclipseAdoptium.Temurin.17.JDK -e --silent --accept-package-agreements --accept-source-agreements | Out-Null
    $jdk = Get-ChildItem "C:\Program Files\Eclipse Adoptium" -Directory -Filter "jdk-17*" -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $jdk) { Say "JDK 17 not found. Install Eclipse Temurin 17 and rerun." Red; exit 1 }
$env:JAVA_HOME = $jdk
$java = Join-Path $jdk "bin\java.exe"
Say "JDK: $jdk"

# --- Android SDK (from Android Studio)
$sdk = if ($env:ANDROID_HOME -and (Test-Path $env:ANDROID_HOME)) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
if (-not (Test-Path (Join-Path $sdk "platform-tools"))) { Say "Android SDK not found at $sdk. Open Android Studio once (Standard setup) and rerun." Red; exit 1 }
$escaped = ($sdk -replace '\\', '\\') -replace ':', '\:'
[IO.File]::WriteAllText((Join-Path $Here "local.properties"), "sdk.dir=$escaped`r`n", [Text.Encoding]::ASCII)
Say "SDK: $sdk"

if ($Test) {
    Say "Running unit tests (testDebugUnitTest)..."
    & $java -Xmx64m -cp "gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain testDebugUnitTest --console=plain
    if ($LASTEXITCODE -ne 0) { Say "Tests failed." Red; exit 1 }
    Say "Unit tests passed." Green
    if (-not $Install -and -not $Release) { exit 0 }
}

# --- Gradle through the wrapper jar (no gradlew.bat)
$task = if ($Release) { "assembleRelease" } else { "assembleDebug" }
$buildArgs = @()
if ($Release) {
    # Use the Kotlin 2.3-capable R8 already bundled with Android Studio when available.
    $r8 = if ($env:SORTED_R8_JAR) { $env:SORTED_R8_JAR } else { "$env:ProgramFiles\Android\Android Studio\plugins\android\lib\r8.jar" }
    if (Test-Path -LiteralPath $r8) {
        $version = & $java -cp $r8 com.android.tools.r8.R8 --version
        if ($version -match '^R8 (\d+\.\d+\.\d+)') {
            $v = [version]$Matches[1]
            if (($v -ge [version]'8.13.19' -and $v.Major -eq 8) -or $v -ge [version]'9.0.28') {
                Say "Using R8 $v for Kotlin 2.3 metadata"
                $buildArgs += "-PsortedR8Jar=$r8"
            }
        }
    }
}
Say "Building ($task)..."
& $java -Xmx64m -cp "gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain $task --console=plain @buildArgs
if ($LASTEXITCODE -ne 0) { Say "Build failed. Paste the first lines starting with e: or error: into the chat." Red; exit 1 }

$kind = if ($Release) { "release" } else { "debug" }
$apk = if ($Release) { Get-Item "app\build\outputs\apk\release\app-release-unsigned.apk" } else { Get-Item "app\build\outputs\apk\debug\app-debug.apk" }
if (!$apk) { exit 1 }
$out = if ($Release) { Join-Path $Here "$App-release-unsigned.apk" } else { Join-Path $Here "$App-debug.apk" }
Copy-Item $apk.FullName $out -Force
Say "APK: $out" Green

if ($Install) {
    if ($Release) { throw "Sign the release APK with apksigner before installing." }
    $adb = Join-Path $sdk "platform-tools\adb.exe"
    Say "Installing on the phone (approve 'Allow USB debugging?' on the phone if asked)..."
    & $adb install -r $out
    if ($LASTEXITCODE -ne 0) { Say "Install failed. Is the phone plugged in with USB debugging on?" Red; exit 1 }
    & $adb shell monkey -p com.shigarui.sorted -c android.intent.category.LAUNCHER 1 | Out-Null
    Say "Installed and opened." Green
}
