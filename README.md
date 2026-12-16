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

Install the debug APK under android/app/build/outputs/apk/debug. With the phone attached over an authorized USB debugging connection, run `./pair.ps1`. It selects a unique paired AirPods Pro by default. For other headphones use `./pair.ps1 -Address AA:BB:CC:DD:EE:FF`. Grant Nearby devices on Android. Notifications are optional. Copy windows/build/Release/PodSwitch.exe to the PodSwitch folder under LocalAppData and launch it there. Quit both apps before changing devices.

The setup script transfers a random shared key over USB using ADB run-as. This personal setup needs a debuggable APK. Keep the Windows user profile, app data and ADB host private. No address or key is built into either binary.

## Controls

- **Windows** starts at login. Left-click the tray icon for settings. Close or minimize to hide. Right-click for quick actions and Quit. Disable Start at login before removing the executable. The tray option **Use headset microphone** selects the matching hands-free input once per connection when auto-switch is enabled. Disable it before choosing another default input to keep that choice on future connections. Apps with an explicit input override may ignore system defaults.
- **Android** uses a foreground service with an ongoing notification. It restarts after boot and package updates when enabled. Check App info → Battery if Samsung suspends it. Force-stop requires a manual relaunch.
- **Automatic** reacts to playback. **Ask first** waits for notification confirmation. With notifications disabled, Android shows **Manual** instead of **Ask first**. In the Quick Settings editor, add **Connect audio** to request the headphones on this phone and **PodSwitch** to toggle modes. Connect audio also starts the background service if needed. Android still requires a foreground service notification internally. Call routing remains under system control.

## Speaker protection

Both switches default to on. They work in advance and **stay on when a connection fails**. Turn them off before using the built-in speakers.

- **Mute laptop speakers** uses [endpoint mute](https://learn.microsoft.com/en-us/windows/win32/api/endpointvolume/nf-endpointvolume-iaudioendpointvolume-setmute) for internal HDAUDIO / INTELAUDIO speakers. This mutes all shared audio on those outputs, including calls and alerts. It stays active even with Auto-switch off. Disabling it or quitting restores speakers PodSwitch found unmuted. The tray menu also has this switch. Run speaker_test.exe to check the mute state without changing it.
- **Mute speaker media** keeps the Galaxy M12 speaker music volume at zero while the service runs. There is a separate Bluetooth volume on this phone. The app only changes [media volume](https://developer.android.com/reference/android/media/AudioManager) when the speaker is the sole media route. It leaves ringtone, alarm and voice call volume alone. Disable it with the speaker selected to restore the saved level. If the service has stopped or the route is different, manual volume adjustment may be needed.

For the first setup, check the speaker mute before connecting headphones. Android cannot pre-set the volume of an inactive speaker with this API. A first route change, an app or hardware volume override, direct audio access, or a new output can still produce sound. HDMI, USB and external speakers are outside the guard.

## Switching

WASAPI and Android audio callbacks trigger playback transitions with a 450 ms stop delay. Silent streams can still count as playback. Filtered BLE scans listen for short signed requests. Android briefly widens its scan window for replies. There is no periodic heartbeat or distance-based handoff.

- Priority is call, manual request, interactive playback, background playback, optional Android notification, then unlock. Windows uses recent input and lock state. Android uses screen and keyguard state. Android wins equal pending requests. Background and notification requests cannot displace active playback during a successful negotiation.
- **Connect on unlock** asks once after unlocking in Automatic mode, at most once a minute. It requires permission from the other device and backs off if that device is in use. Manual actions and calls take priority.
- A phone in call mode or a PC with active capture on its default communications input can reply busy. Capture is a heuristic and can include other microphone use. For a confirmed handoff to a call, the borrower waits for the call to end and checks for other playback after 1.2 seconds. It releases the headphones and signals the previous owner, which remembers the loan for up to four hours in memory. No audio is automatically restarted.
- Before releasing the headphones the app requests pause through Windows media sessions or the Android pause key. Players may ignore the request. The owner checks stereo and hands-free profiles before acknowledging the release.
- **Pause on removal** on Android is optional and experimental. It uses the existing scanner and requires two strong, consistent reports per state from the same advertising address. An estimated transition to both earbuds out can pause the phone or send a signed pause to Windows. A recent out-of-ear estimate also suppresses unlock requests. The [proximity format](https://github.com/feyzullahdemir/Apple-airpods/blob/main/Proximity%20Pairing%20Message.md) and [model identifiers](https://github.com/stuffz/airpods/blob/main/docs/ble-research.md) are unofficial. Nearby AirPods, address rotation and firmware differences can cause missed or incorrect detection. This feature cannot establish earbud identity. Other headphones do not need it.

Windows uses the driver’s [one-shot reconnect](https://learn.microsoft.com/windows-hardware/drivers/audio/ksproperty-oneshot-reconnect) and [disconnect](https://learn.microsoft.com/windows-hardware/drivers/audio/ksproperty-oneshot-disconnect) requests and the undocumented IPolicyConfig interface. Android uses profile proxies and connection broadcasts. Its [non-SDK methods](https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces) may be restricted by Android or the OEM.

Without a reply, media, call and manual requests can try a local connection after a timeout. Unlock and notification requests stop instead. Lost packets, a missed busy reply or a driver refusal can delay switching or interrupt a call. Install matching builds on both devices.

The experimental BLE manufacturer field contains a 23-byte packet with a direction flag, command, Unix time in milliseconds and a 96-bit HMAC-SHA256 tag bound to the headset address. The address is never advertised. Timing and command are visible. Keep clocks synchronized within 15 seconds. The radio_test utility takes the address without separators and the path to the local key file to check round-trip communication without moving audio.

The AirPods Pro illustration was generated for this fork. Apple and AirPods are trademarks of Apple Inc. This project is unaffiliated with Apple.
