param(
    [string]$Address,
    [string]$Adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
)
$ErrorActionPreference = "Stop"
if (!$Address) {
    $devices = @(Get-PnpDevice -Class Bluetooth -PresentOnly | Where-Object {
        $_.InstanceId -match '^BTHENUM\\DEV_[0-9A-F]{12}\\' -and $_.FriendlyName -like 'AirPods Pro*'
    })
    if ($devices.Count -ne 1) { throw 'Pass -Address with the paired Bluetooth audio address.' }
    $Address = $devices[0].InstanceId.Split('\')[1].Substring(4)
}
$Address = ($Address -replace '[:-]', '').ToUpperInvariant()
if ($Address -notmatch '^[A-F0-9]{12}$') { throw 'Invalid Bluetooth address.' }
$dir = Join-Path $env:LOCALAPPDATA 'PodSwitch'
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$key = Join-Path $dir 'pair.key'
if (!(Test-Path -LiteralPath $key)) {
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    [IO.File]::WriteAllBytes($key, $bytes)
}
if ((Get-Item -LiteralPath $key).Length -ne 32) { throw 'Invalid local key.' }
$bt = $Address -replace '(..)(?!$)', '$1:'
& $Adb shell am force-stop com.podswitch
& $Adb shell run-as com.podswitch mkdir -p files
if ($LASTEXITCODE) { throw 'Install the debug APK first.' }
# Stream binary data to app-private storage. No key in argv, logs or shared phone storage.
$proc = Start-Process -FilePath $Adb -ArgumentList 'shell -T "run-as com.podswitch sh -c ''cat > files/pair.key''"' -RedirectStandardInput $key -NoNewWindow -Wait -PassThru
if ($proc.ExitCode -or ((& $Adb shell run-as com.podswitch stat -c %s files/pair.key) -ne '32')) { throw 'Key transfer failed.' }
$bt | & $Adb shell -T "run-as com.podswitch sh -c 'cat > files/target'"
if ($LASTEXITCODE) { throw 'Target transfer failed.' }
[IO.File]::WriteAllText((Join-Path $dir 'target'), $Address, [Text.Encoding]::ASCII)
& $Adb shell am start -n com.podswitch/.ui.ConfigActivity
Write-Output 'Provisioned. Restart PodSwitch on Windows if it was open.'
