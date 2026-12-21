# Run on a portrait emulator with Sorted open on Files, both bars expanded,
# search closed and at least one file or folder visible. No files are changed.
param([Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial)
$ErrorActionPreference = 'Stop'
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$adb = Join-Path $sdk 'platform-tools\adb.exe'

function Read-SortedLayout {
    $raw = (& $adb -s $Serial exec-out uiautomator dump /dev/tty) -join ''
    if ($raw -notmatch 'package="com.shigarui.sorted"') { throw 'Open Sorted on Files first.' }
    [xml]($raw -replace '</hierarchy>.*', '</hierarchy>')
}

function Get-ControlBounds($layout, $label) {
    $node = $layout.SelectSingleNode("//node[@content-desc='$label' or @text='$label']")
    if (!$node) { throw "Missing control: $label" }
    [int[]]($node.bounds -split '[^0-9]+' | Where-Object { $_ })
}

function Invoke-Control($layout, $label) {
    $r = Get-ControlBounds $layout $label
    & $adb -s $Serial shell input tap ([int](($r[0] + $r[2]) / 2)) ([int](($r[1] + $r[3]) / 2))
    if ($LASTEXITCODE) { throw "Could not tap $label" }
    Start-Sleep -Milliseconds 500
    Read-SortedLayout
}

$initial = Read-SortedLayout
$firstRow = (Get-ControlBounds $initial 'Actions')[1]
# Create is anchored to the bottom of the browser, just above the tab bar.
$createTop = (Get-ControlBounds $initial 'Create')[1]
$header = Invoke-Control $initial 'Collapse file headers'
$topGain = $firstRow - (Get-ControlBounds $header 'Actions')[1]
if ($topGain -le 0) { throw 'No space gained above files' }
$null = Get-ControlBounds $header 'Sort & options'
$null = Get-ControlBounds $header 'Search'
$compact = Invoke-Control $header 'Collapse bottom tabs'
$bottomGain = (Get-ControlBounds $compact 'Create')[1] - $createTop
if ($bottomGain -le 0) { throw 'No space gained below files' }
Write-Host "Files gained $topGain px above and $bottomGain px below."
foreach ($tab in 'Files', 'Rules', 'Activity', 'Settings', 'Updates') {
    $null = Get-ControlBounds $compact $tab
    if ($compact.SelectSingleNode("//node[@text='$tab']")) { throw "Label still visible: $tab" }
}
$restored = Invoke-Control $compact 'Expand file headers'
if ((Get-ControlBounds $restored 'Actions')[1] -ne $firstRow) { throw 'File header did not restore' }
$rules = Invoke-Control $restored 'Rules'
$small = Invoke-Control $rules 'Collapse rules header'
if ($small.SelectSingleNode("//node[@text='New Rule']")) { throw 'Rules controls still visible' }
$rules = Invoke-Control $small 'Expand rules header'
$null = Get-ControlBounds $rules 'New Rule'
$expanded = Invoke-Control $rules 'Expand bottom tabs'
if (!$expanded.SelectSingleNode("//node[@text='Files']")) { throw 'Tab labels did not restore' }
$updates = Invoke-Control $expanded 'Updates'
$null = Get-ControlBounds $updates 'Manage watches'
$smallUpdates = Invoke-Control $updates 'Collapse updates header'
$updates = Invoke-Control $smallUpdates 'Expand updates header'
$files = Invoke-Control $updates 'Files'
$null = Get-ControlBounds $files 'Collapse file headers'
Write-Host 'Files, Rules, Updates and bottom tab checks passed.'
