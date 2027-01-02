# Run in a disposable portrait phone emulator with Sorted open on Files.
# Start at normal font scale. Landscape must be wide enough for two panes.
param([Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'

function Invoke-SortedShell([string]$command) {
    $result = & $adb -s $Serial shell $command
    if ($LASTEXITCODE) { throw "Emulator command failed: $command" }
    $result
}

$process = Invoke-SortedShell 'pidof com.shigarui.sorted'
function Assert-FilesVisible($orientation, $scale) {
    for ($attempt = 0; $attempt -lt 5; $attempt++) {
        Start-Sleep -Seconds 2
        $config = Invoke-SortedShell 'dumpsys activity top' | Select-String 'mCurrentConfig=' | Select-Object -Last 1
        if ("$config" -notmatch "mCurrentConfig=\{$([regex]::Escape($scale)) .* $orientation ") { continue }
        if ($orientation -eq 'land' -and ("$config" -notmatch ' w(\d+)dp ' -or [int]$Matches[1] -lt 720)) {
            throw 'Use a phone emulator at least 720dp wide in landscape.'
        }
        $ui = (& $adb -s $Serial exec-out uiautomator dump /dev/tty) -join ''
        if ((Invoke-SortedShell 'pidof com.shigarui.sorted') -ne $process) { throw 'Sorted restarted' }
        if ($ui -match 'package="com.shigarui.sorted"' -and $ui -match 'content-desc="(Collapse|Expand) file headers"') {
            Write-Output "Files visible at $orientation $scale in process $process"
            return
        }
    }
    throw "Files did not reach $orientation at font scale $scale"
}

$auto = Invoke-SortedShell 'settings get system accelerometer_rotation'
$rotation = Invoke-SortedShell 'settings get system user_rotation'
$font = Invoke-SortedShell 'settings get system font_scale'
Assert-FilesVisible port '1.0'
try {
    # Keep these in one shell invocation to reproduce the simultaneous configuration change.
    Invoke-SortedShell 'settings put system accelerometer_rotation 0; settings put system user_rotation 1; settings put system font_scale 1.3'
    Assert-FilesVisible land '1.3'
    Invoke-SortedShell 'settings put system user_rotation 0; settings put system font_scale 1.0'
    Assert-FilesVisible port '1.0'
} finally {
    foreach ($item in @{user_rotation=$rotation; font_scale=$font; accelerometer_rotation=$auto}.GetEnumerator()) {
        if ($item.Value -eq 'null') { Invoke-SortedShell "settings delete system $($item.Key)" }
        else { Invoke-SortedShell "settings put system $($item.Key) $($item.Value)" }
    }
}
