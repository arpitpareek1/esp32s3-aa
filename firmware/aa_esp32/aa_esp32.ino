// MotoNav Android Auto firmware for the ESP32-S3.
// The phone (app "MotoNav AA") runs Android Auto and sends the picture over Wi-Fi (aa_stream.cpp); the display shows
// it (aa_view.cpp) and touch / the button go back to the phone over BLE as Android Auto controls.
// Events are logged on USB serial.

#include "config.h"
#include "aa_ota.h"
#include "aa_stream.h"
#include "aa_view.h"
#include "ble_link.h"
#include "version.h"

static bool healthy = true;  // everything started

static void report(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
static void report(const char* fmt, ...) {
  char line[200];
  va_list args;
  va_start(args, fmt);
  vsnprintf(line, sizeof(line), fmt, args);
  va_end(args);
  if (!aaViewSnapshotBusy()) Serial.println(line);
}

void setup() {
  Serial.begin(NAV_SERIAL_BAUD);
  rgbLedWrite(RGB_BUILTIN, 0, 0, 0);  // the board LED keeps its last colour across resets
  report("[RideCast] firmware " FW_VERSION);
  if (!aaViewBegin()) {
    healthy = false;
    report("[VIEW] Could not start the display");
  }
  bleBegin();
  report("[BLE] Advertising as " NAV_DEVICE_NAME);
  if (!aaStreamBegin() || !aaOtaBegin()) {
    healthy = false;
    report("[AA] Could not start the Wi-Fi access point");
  }
}

void loop() {
  aaOtaCheckNewFirmware(healthy);
  while (Serial.available()) {
    if (Serial.read() == 's') aaViewRequestSnapshot();  // 's' = screenshot (see tools/snap.py)
  }
  const char* aaAction;
  while (aaViewTakeControl(aaAction)) {
    char json[40];
    snprintf(json, sizeof(json), "{\"t\":\"aa\",\"a\":\"%s\"}", aaAction);
    bleSendEvent(json);
    report("[AA] control %s", aaAction);
  }
  if (bleTakeConnected()) {
    report("[BLE] Phone connected");
    aaViewSetLinkUp(true);
  }
  int reason;
  if (bleTakeDisconnected(reason)) {
    report("[BLE] Phone disconnected (reason 0x%X), advertising again", reason);
    aaViewSetLinkUp(false);
  }
  ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(10));  // woken early by a control to send
}
