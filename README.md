# PodSwitch

A two-device Bluetooth audio switch for Windows 11 and Android 13+. When playback starts, one device asks the other to release the headphones. The two apps communicate over Bluetooth LE. No account, Wi-Fi, cloud service or earbud firmware changes.

This fork of [Felip6499/PodSwitch](https://github.com/Felip6499/PodSwitch) is built for one laptop, one Galaxy M12 and one pair of headphones. Tested with AirPods Pro. Other classic A2DP models depend on driver support. LE Audio-only headsets and macOS are outside this fork.

## Setup

Pair the headphones in both system settings. Use Visual Studio 2022 with Desktop development with C++, the Windows 11 SDK, CMake, Android SDK 37 and a compatible JDK (tested with Android Studio JBR 25). Build from the repository root in PowerShell.

```powershell
cmake -S windows -B windows/build -G "Visual Studio 17 2022" -A x64
cmake --build windows/build --config Release
ctest --test-dir windows/build -C Release
Push-Location android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
Pop-Location
```

Install the debug APK under android/app/build/outputs/apk/debug. With the phone attached over an authorized USB debugging connection, run `./pair.ps1`. It selects a unique paired AirPods Pro by default. For other headphones use `./pair.ps1 -Address AA:BB:CC:DD:EE:FF`. Grant Nearby devices and Notifications on Android. Copy windows/build/Release/PodSwitch.exe to the PodSwitch folder under LocalAppData and launch it there. Quit both apps before changing devices.

The setup script transfers a random shared key over USB using ADB run-as. This personal setup needs a debuggable APK. Keep the Windows user profile, app data and ADB host private. No address or key is built into either binary.

## Controls

- **Windows** starts at login. Left-click the tray icon for settings. Close or minimize to hide. Right-click for quick actions and Quit. Disable Start at login before removing the executable.
- **Android** uses a foreground service with an ongoing notification. It restarts after boot and package updates when enabled. Check App info → Battery if Samsung suspends it. Force-stop requires a manual relaunch.
- **Automatic** reacts to playback. **Ask first** waits for notification confirmation. Android offers a quick settings tile and optional call and notification triggers. Call routing remains under system control.

## Switching

WASAPI and Android audio callbacks trigger playback transitions with a 450 ms stop delay. Silent streams can still count as playback. Filtered BLE scans listen for short signed requests. Android briefly widens its scan window for replies. There is no periodic heartbeat.

A phone in call mode or a PC with active communications capture can reply busy. The phone wins simultaneous negotiations. The owner releases stereo and hands-free profiles before acknowledging. Windows identifies the A2DP adapter by address and checks the device container for a related hands-free render or capture endpoint.

Windows uses the driver’s [one-shot reconnect](https://learn.microsoft.com/windows-hardware/drivers/audio/ksproperty-oneshot-reconnect) and [disconnect](https://learn.microsoft.com/windows-hardware/drivers/audio/ksproperty-oneshot-disconnect) requests and the undocumented IPolicyConfig interface. Android uses profile proxies and connection broadcasts. Its [non-SDK methods](https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces) may be restricted by Android or the OEM.

With no reply, the requester tries a local connection after a timeout. Lost packets, a missed busy reply or a driver refusal can interrupt or delay playback. Audio may briefly play through speakers.

The experimental BLE manufacturer field contains a 23-byte packet with a direction flag, command, Unix time in milliseconds and a 96-bit HMAC-SHA256 tag bound to the headset address. The address is never advertised. Timing and command are visible. Keep clocks synchronized within 15 seconds. The radio_test utility takes the address without separators and the path to the local key file to check round-trip communication without moving audio.

The AirPods Pro illustration was generated for this fork. Apple and AirPods are trademarks of Apple Inc. This project is unaffiliated with Apple.
