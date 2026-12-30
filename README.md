# RideCast: Android Auto on an ESP32-S3 handlebar display

The RideCast app runs Android Auto on the phone, shrinks its picture to 320 x 240 and streams it to an ESP32-S3 with a
2.4" touch display. Touches and the button on the display go back to Android Auto. No car or head unit is needed.

- **Picture:** phone to display, JPEG frames over the ESP32's own Wi-Fi network (`MotoNav-AA`, TCP port 5278).
- **Touch and button:** display to phone, over Bluetooth Low Energy (`AA-ESP32`).

```
android-aa/          RideCast app (Kotlin, Jetpack Compose)
firmware/aa_esp32/   display firmware (Arduino)
firmware/flash.ps1   builds and uploads the firmware
tools/snap.py        takes a screenshot of the display over USB
```

## Hardware

- ESP32-S3 board with 16 MB flash and octal PSRAM.
- 2.4" ILI9341 Arduino shield (LCDWIKI MAR2406), 8-bit parallel, resistive touch.

| Shield | ESP32-S3 GPIO | | Shield | ESP32-S3 GPIO |
|---|---|---|---|---|
| LCD_D0 | 4 | | LCD_WR | 9 |
| LCD_D1 | 5 | | LCD_RS | 10 |
| LCD_D2 | 6 | | LCD_CS | 11 |
| LCD_D3 | 7 | | LCD_RST | 12 |
| LCD_D4 | 21 | | LCD_RD | 13 |
| LCD_D5 | 16 | | RESET (shield's button) | 14 |
| LCD_D6 | 17 | | 5V | 5Vin (IN-OUT pads bridged) |
| LCD_D7 | 18 | | GND | GND |

Leave the shield's 3V3 and SD pins unconnected. All pins are set in `firmware/aa_esp32/config.h`.

## Build the app

Needs JDK 17 and Android SDK 35. The app runs on Android 10 and later.

```powershell
cd android-aa
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## Build the firmware

Needs arduino-cli with the `esp32:esp32` core (3.3.12), and the libraries NimBLE-Arduino (2.5.2) and LovyanGFX (1.2.36).
The script expects arduino-cli in `%LOCALAPPDATA%\arduino-cli\`.

```powershell
powershell -ExecutionPolicy Bypass -File firmware\flash.ps1 -Port COM5   # build and upload
powershell -ExecutionPolicy Bypass -File firmware\flash.ps1 -NoUpload    # build only
```

## Use it

1. Power the display and open RideCast. The first-run setup walks through the permissions and connecting to `AA-ESP32`.
2. In Android Auto's settings, turn on developer mode, then choose **Start head unit server** from its menu.
3. Accept Android's request to join the `MotoNav-AA` Wi-Fi network.

On the display, tap and swipe as on a phone. Press the button for Maps, or hold it for Back.
A notification shows while RideCast runs; its Stop button closes it. In the background it closes by itself after 2 minutes
without the display or Android Auto.

Text size, picture quality, brightness, rotation and touch calibration are set in the app.

If the picture is slow, choose a lower picture quality: most of the delay is each frame's trip over Wi-Fi.

## Updates

The app looks for new versions in this repository's [releases](https://github.com/arpitpareek1/esp32s3-aa/releases) and
shows them on its setup page. It updates itself through Android's installer, and sends new firmware to the display over
Wi-Fi. The display only accepts firmware signed with the release key, and goes back to its previous firmware if a new one does
not start properly. A display with firmware older than 1.1.0 must be updated once by USB.

Building your own copy? Put your own public key in `firmware/aa_esp32/ota_key.h` and your repository in `Updater.kt`.

## Licence

AGPL-3.0, see `LICENSE`. Credits for the Android Auto code.
