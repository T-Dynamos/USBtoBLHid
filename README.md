<table>
  <tr>
    <td width="96">
      <img src="cursor.png" alt="USBtoBLHid icon" width="96" />
    </td>
    <td>
      <h1>USBtoBLHid</h1>
    </td>
  </tr>
</table>

<p>
  Here is APK download link:
  <a href="https://github.com/T-Dynamos/USBtoBLHid/releases/download/v1.0/app-release.apk">Download APK</a>
</p>

USB HID to Bluetooth HID converter app for Android. 

Turn your wired USB keyboard and mouse into a Bluetooth keyboard and mouse by using an Android device as a bridge.

## What this project does
- Take input from USB keyboard or USB mouse.
- Send it as Bluetooth HID (keyboard + mouse) to other device.
- So you can type or move on other device without cable.

## How it works
- Android register as Bluetooth HID Device profile.
- App listen for input events from connected USB devices.
- App send HID reports over Bluetooth to the paired device.

## Requirements
- Android 9+ (API 28+).
- Bluetooth need be enabled and device set discoverable to pair.
- USB OTG and HUB needed for keyboard or mouse.

## Test footage

Playing minecraft bedrock (PE) with this project.

HUB, mouse and keyboard are connected to another device nearby.



https://github.com/user-attachments/assets/ec3bac91-e6c7-4435-839c-e7046f9011a0



## Build

Use Gradle version 7.3.3.  
Download link: [Gradle 7.3.3 binary](https://services.gradle.org/distributions/gradle-7.3.3-bin.zip) (unzip to get `./gradle/` folder).
Example build and install command:

```bash
ANDROID_HOME=~/.buildozer/android/platform/android-sdk ./gradle/bin/gradle assembleDebug && adb install app/build/outputs/apk/debug/app-debug.apk
```

## Note about input movement

Reference for motion and input: https://developer.android.com/develop/ui/views/touch-and-input/gestures/movement

## Original author and attribution
This project is based on original work: https://github.com/LiangLuDev/HidPeripheral


App icon credit: <a href="https://www.flaticon.com/free-icons/pointer" title="pointer icons">Pointer icons created by meaicon - Flaticon</a>

## Background and screen-off operation

The bridge runs in a foreground service with an ongoing notification. Opening the
app starts it; **Stop bridge** (also available in the notification) releases the
USB interfaces, Bluetooth HID registration and CPU wake lock. Pressing Home,
switching apps, or dismissing the activity does not intentionally stop the service.
Android force-stop still stops the bridge; reopen the app to start it again.

1. Enable Bluetooth and grant Nearby devices permission.
2. Use **Pair new device** when pairing a new laptop/host. For an already paired
   laptop, connect from its Bluetooth settings; reopening the app does not request
   discoverability or register another HID session.
3. Attach the keyboard/mouse using OTG and allow each USB access prompt. Check for
   **Reading … USB HID interface(s)** before switching apps or locking the phone.
4. If USB access was denied, tap **Start / retry USB**. Use Stop to return control
   of claimed USB devices to Android.

Background input uses the USB Host API directly and supports HID boot interfaces
(class 3, subclass 1, protocol 1 keyboard or 2 mouse). Keyboards use six-key boot
reports with modifiers. For mice, the bridge reads the HID report descriptor and
selects report protocol when it can decode the relative X/Y, three buttons and
vertical Wheel fields. Report IDs, bit-packed fields and signed axes up to 16 bits
are supported. Wider motion is split into Bluetooth reports without losing distance.
The app displays **Mouse wheel enabled** when a supported wheel field is available.

Mice with unsupported descriptors retain boot-mode movement and three buttons;
the app reports the missing wheel support. Extra buttons, horizontal wheel,
vendor-specific layouts and NKRO-only keyboard interfaces remain unsupported.
Unclaimed devices retain activity-based input, which requires the app to be
visible and focused.

A foreground service preserves the process's foreground importance for Bluetooth
HID; a partial wake lock keeps the CPU serving USB with the display off. Neither
can override a phone that disables OTG power while locked, a vendor battery policy
that kills the service, or Android's Force stop. If needed, allow unrestricted
battery use in the phone's app settings. The active bridge consumes battery until
stopped.

### Windows-key shortcuts

The direct USB reader claims the HID interface away from Android and forwards the
raw GUI/Windows modifier bits. Win+Tab, Win+C, Alt+Tab and similar combinations
therefore go to the Bluetooth host instead of Android, provided the USB interface
is actively being read. In activity-only fallback mode Android may intercept
system shortcuts before the app receives them. Their effect on the laptop depends
on its operating system and shortcut settings.

### Device verification

Build with `assembleDebug testDebugUnitTest lintDebug`. After installing:

- Pair once and check typing, modifiers, simultaneous keys, movement, buttons and scrolling in both directions.
- Test left/right Win+Tab and Win+C: confirm the laptop handles them and Android
  does not switch tasks or open a shortcut. Repeat with the screen off.
- Press Home, switch to another app, turn the display off, and verify input on the
  laptop after several minutes. Reopen the app and confirm the existing connection
  is shown without another discoverability prompt.
- Unplug/replug each device; deny then retry USB permission; reconnect Bluetooth.
- Stop from the notification while holding a key/button. Confirm the host receives
  releases and the phone regains its USB keyboard/mouse.
- Force-stop the app and confirm it stays stopped until explicitly opened.

Automated tests validate boot report conversion, key releases, signed movement,
short transfers and ignored boot-mode extensions. Mouse descriptor tests cover
wheel direction, report IDs, bit offsets, wider axes, partial reports and malformed
descriptors. They do not verify physical USB,
Bluetooth radio behavior, or screen-off OTG power on a particular phone.
