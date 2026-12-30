#pragma once

// ---- BLE (must match android-aa/app/src/main/java/com/motonav/link/Config.kt) ----
#define NAV_DEVICE_NAME          "AA-ESP32"
#define NAV_SERVICE_UUID         "7b2e1001-8d6a-4c3b-a921-5f0e7a2d1000"
// Write: JSON messages from the phone (ping, rot, cal, ver).
#define NAV_MESSAGE_CHAR_UUID    "7b2e1002-8d6a-4c3b-a921-5f0e7a2d1000"
// Notify: JSON events for the phone ({"t":"aa","a":"maps"}).
#define NAV_EVENT_CHAR_UUID      "7b2e1005-8d6a-4c3b-a921-5f0e7a2d1000"
#define NAV_PREFERRED_MTU        247
#define NAV_MAX_PAYLOAD          244   // largest single write (MTU - 3)
#define NAV_BLE_TX_DBM           -12   // radio power; higher puts yellow bands on the display
// ---- Display: 2.4" ILI9341 Arduino shield (LCDWIKI MAR2406), 8-bit parallel ----
// Shield pin -> ESP32-S3 GPIO. Shield 5V -> 5Vin (IN-OUT pads bridged),
// GND -> GND, 3V3 and the SD_* pins unconnected.
#define DISPLAY_PIN_WR           9     // LCD_WR
#define DISPLAY_PIN_RS           10    // LCD_RS (command/data)
#define DISPLAY_PIN_CS           11    // LCD_CS
#define DISPLAY_PIN_RST          12    // LCD_RST
#define DISPLAY_PIN_RD           13    // LCD_RD
#define DISPLAY_PIN_D0           4
#define DISPLAY_PIN_D1           5
#define DISPLAY_PIN_D2           6
#define DISPLAY_PIN_D3           7
#define DISPLAY_PIN_D4           21    // was 15; that pin stopped working (2026-11-10)
#define DISPLAY_PIN_D5           16
#define DISPLAY_PIN_D6           17
#define DISPLAY_PIN_D7           18
// The LCD peripheral makes the bus clock (one byte per clock): a full frame is
// 153,600 bytes, so 2 MHz takes about 77 ms. Raise it until colours glitch over
// the wires, then step back. Rows go out by DMA in blocks of this many rows.
#define DISPLAY_PCLK_HZ          6000000
#define DISPLAY_DMA_ROWS         24

// ---- Touch: the shield's resistive touch panel shares four display pins ----
// X layer between LCD_D0 and LCD_RS, Y layer between LCD_CS and LCD_D1.
#define TOUCH_PIN_XP             DISPLAY_PIN_D0
#define TOUCH_PIN_XM             DISPLAY_PIN_RS
#define TOUCH_PIN_YP             DISPLAY_PIN_CS
#define TOUCH_PIN_YM             DISPLAY_PIN_D1
#define TOUCH_LOG_RAW            0     // print raw readings (calibration)
#define TOUCH_MAX_JITTER         200   // raw: two readings of one press agree this closely (~4 px)
// Calibration: raw readings at the screen edges (landscape, as drawn).
#define TOUCH_SWAP_XY            1     // 1 if raw x runs along the screen's height
#define TOUCH_RAW_LEFT           0     // not yet calibrated
#define TOUCH_RAW_RIGHT          4095  // not yet calibrated
#define TOUCH_RAW_TOP            3970  // from the zoom buttons: raw x 2350 at y 96, 1540 at y 144
#define TOUCH_RAW_BOTTOM         -70

// ---- Screen ----
#define NAV_VIEW_WIDTH           320   // landscape
#define NAV_VIEW_HEIGHT          240
#define NAV_VIEW_FPS             30    // a cap for the idle scene; Android Auto pictures are shown as they come
#define NAV_VIEW_REPAINT_MS      3000  // full repaint, so the panel recovers if it resets to white
#define NAV_TOUCH_POLL_MS        15
#define NAV_PUSH_CHUNK_ROWS      48    // a frame is sent in chunks, touch is checked between

// ---- Buttons: the shield's button (next to J5) joins its RESET pin to GND: wire that pin to NAV_BUTTON_PIN.
// The ESP32's own BOOT button does the same. Held for AA_BUTTON_BACK_MS it sends Back to Android Auto.
#define NAV_BUTTON_PIN           14
#define NAV_BOOT_BUTTON_PIN      0
#define NAV_BUTTON_DEBOUNCE_MS   60
#define AA_BUTTON_BACK_MS        600

#define NAV_SERIAL_BAUD          115200

// ---- Android Auto picture over Wi-Fi (aa_stream.cpp) ----
// The ESP32 makes its own Wi-Fi network; the phone joins it and sends 320x240 JPEG frames over TCP:
// each frame is a 4-byte little-endian length, then that many JPEG bytes (length 0 = keep-alive).
#define AA_WIFI_SSID             "MotoNav-AA"
#define AA_WIFI_PASSWORD         "motonav-aa"   // at least 8 characters
#define AA_WIFI_CHANNEL          6
#define AA_WIFI_TX_POWER         WIFI_POWER_8_5dBm  // like the BLE power, kept low: strong radio puts bands on the display
#define AA_TCP_PORT              5278
#define AA_OTA_PORT              5279           // firmware updates (aa_ota.cpp)
#define AA_MAX_JPEG_BYTES        60000          // larger frames are refused
#define AA_STALE_MS              2000           // no frame this long = the stream is over
