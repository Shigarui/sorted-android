# Open Queue installs on an English-language emulator with exactly two updates,
# Sorted listed first. Pass the target Android version codes. Approve the two
# prompts yourself while this observer runs. It never taps or installs anything.
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [Parameter(Mandatory)][ValidatePattern('^[A-Za-z]\w*(\.\w+)+$')][string]$OtherPackage,
    [Parameter(Mandatory)][long]$OtherCode,
    [Parameter(Mandatory)][long]$SortedCode
)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'
$sorted = 'com.shigarui.sorted'
if ($OtherPackage -eq $sorted) { throw 'Choose a second package.' }

function Read-DeviceOutput {
    $output = & $adb -s $Serial @args
    if ($LASTEXITCODE) { throw "ADB failed on $Serial" }
    $output
}

function Read-VersionCode($package) {
    $line = Read-DeviceOutput shell pm list packages --show-versioncode $package |
        Where-Object { $_.StartsWith("package:$package ") }
    if ("$line" -notmatch 'versionCode:(\d+)') { throw "Missing package $package" }
    [long]$Matches[1]
}

function Read-SortedScreen {
    $raw = (Read-DeviceOutput exec-out uiautomator dump /dev/tty) -join ''
    if ($raw -notmatch '</hierarchy>') { throw 'Cannot read the Android UI.' }
    $ui = [xml]($raw -replace '</hierarchy>.*', '</hierarchy>')
    $ui.SelectNodes("//node[@package='$sorted']") | ForEach-Object {
        if ($_.text) { $_.text } elseif ($_.'content-desc') { $_.'content-desc' }
    }
}

$labels = @(Read-SortedScreen)
if ('Install 2' -notin $labels -or $sorted -notin $labels -or $OtherPackage -notin $labels -or
    $labels.IndexOf($sorted) -ge $labels.IndexOf($OtherPackage)) {
    throw 'Show both package names in Queue installs, Sorted first, with Install 2 enabled.'
}
$original = Read-VersionCode $sorted
$other = Read-VersionCode $OtherPackage
if ($SortedCode -le $original -or $OtherCode -le $other) { throw 'Both targets must be upgrades.' }
$oldProcess = Read-DeviceOutput shell pidof $sorted
$start = Read-DeviceOutput shell date '+%s'
Write-Host "Tap Install 2. Approve $OtherPackage first, then wait for the version check."
$deadline = (Get-Date).AddMinutes(3)
do {
    if ((Get-Date) -gt $deadline) { throw 'Timed out waiting for the first update.' }
    $current = Read-VersionCode $OtherPackage
    if ((Read-VersionCode $sorted) -ne $original) { throw 'Did not observe the other app updating before Sorted.' }
    if ($current -eq $OtherCode) { break }
    Start-Sleep -Milliseconds 500
} while ($true)
Write-Host "$OtherPackage updated $other -> $OtherCode. Sorted still $original. Approve Sorted now."
$deadline = (Get-Date).AddMinutes(3)
while ((Read-VersionCode $sorted) -ne $SortedCode) {
    if ((Get-Date) -gt $deadline) { throw 'Timed out waiting for Sorted.' }
    Start-Sleep -Milliseconds 500
}
Start-Sleep -Seconds 10
$newProcess = Read-DeviceOutput shell pidof $sorted
if (!$newProcess -or $newProcess -eq $oldProcess) { throw 'Expected a new Sorted process.' }
$labels = @(Read-SortedScreen)
if ('Updates' -notin $labels -or $labels -match '^(Queue installs|Stop queue|Install 2|Ready to install)') {
    throw 'Sorted did not return to its normal navigation after the update.'
}
$errors = Read-DeviceOutput logcat -d -b events -T "$start.000" 'am_crash:I' 'am_anr:I' '*:S'
if ($errors -match 'com\.shigarui\.sorted[,:\]]') { throw 'Sorted crash or ANR during the test.' }
Write-Host "Sorted updated $original -> $SortedCode. Process $oldProcess -> $newProcess. Restart checks passed."
