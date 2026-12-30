#include "touch.h"

#include <Arduino.h>
#include "config.h"
#include "display.h"
#include <Preferences.h>

// Puts a voltage across one layer and reads where the other layer touches it.
static int readAxis(int drivePlus, int driveMinus, int sense, int unused) {
  pinMode(unused, INPUT);
  pinMode(sense, INPUT);
  pinMode(drivePlus, OUTPUT);
  pinMode(driveMinus, OUTPUT);
  digitalWrite(drivePlus, HIGH);
  digitalWrite(driveMinus, LOW);
  delayMicroseconds(30);
  analogRead(sense);  // the first reading after switching is often off
  return analogRead(sense);
}

// A press joins the layers: with the X layer pulled low, the Y layer follows it.
static bool pressed() {
  pinMode(TOUCH_PIN_XP, INPUT);
  pinMode(TOUCH_PIN_YP, INPUT);
  pinMode(TOUCH_PIN_XM, OUTPUT);
  digitalWrite(TOUCH_PIN_XM, LOW);
  pinMode(TOUCH_PIN_YM, INPUT_PULLUP);
  delayMicroseconds(30);
  return digitalRead(TOUCH_PIN_YM) == LOW;
}

bool touchReadRaw(int& rawX, int& rawY) {
  // The display deselects itself (CS high) after each transfer and its next
  // transfer sets the pins back to outputs, so they can be borrowed here.
  if (!pressed()) return false;
  // Each axis twice, about half a millisecond apart: a light or sliding touch
  // gives readings that disagree, so one check is enough to trust a press.
  int x1 = readAxis(TOUCH_PIN_XP, TOUCH_PIN_XM, TOUCH_PIN_YM, TOUCH_PIN_YP);
  // Sensed on XP: XM (LCD_RS) is loaded by the shield and squashes the reading.
  int y1 = readAxis(TOUCH_PIN_YP, TOUCH_PIN_YM, TOUCH_PIN_XP, TOUCH_PIN_XM);
  int x2 = readAxis(TOUCH_PIN_XP, TOUCH_PIN_XM, TOUCH_PIN_YM, TOUCH_PIN_YP);
  if (abs(x1 - x2) > TOUCH_MAX_JITTER) {  // a sliding or light touch: read once more and keep the closer pair
    int x3 = readAxis(TOUCH_PIN_XP, TOUCH_PIN_XM, TOUCH_PIN_YM, TOUCH_PIN_YP);
    if (abs(x3 - x2) < abs(x1 - x2)) x1 = x3;;
  }
  bool steady = abs(x1 - x2) <= TOUCH_MAX_JITTER && pressed();
  rawX = (x1 + x2) / 2;
  rawY = y1;
  pinMode(TOUCH_PIN_YM, OUTPUT);
  pinMode(TOUCH_PIN_XP, OUTPUT);
  pinMode(TOUCH_PIN_YP, OUTPUT);
  digitalWrite(TOUCH_PIN_YP, HIGH);  // CS: keep the panel deselected
  return steady;
}

static int calL = TOUCH_RAW_LEFT, calR = TOUCH_RAW_RIGHT, calT = TOUCH_RAW_TOP, calB = TOUCH_RAW_BOTTOM;

void touchSetCalibration(int l, int r, int t, int b) {
  calL = l; calR = r; calT = t; calB = b;
}

void touchLoadCalibration() {
  Preferences p;
  p.begin("ridecast", true);
  if (p.isKey("cL")) touchSetCalibration(p.getInt("cL"), p.getInt("cR"), p.getInt("cT"), p.getInt("cB"));
  p.end();
}

void touchSaveCalibration() {
  Preferences p;
  p.begin("ridecast", false);
  p.putInt("cL", calL); p.putInt("cR", calR); p.putInt("cT", calT); p.putInt("cB", calB);
  p.end();
}

bool touchRead(int& x, int& y) {
  int rx, ry;
  if (!touchReadRaw(rx, ry)) return false;
#if TOUCH_LOG_RAW
  Serial.printf("[TOUCH] raw x %d, y %d\n", rx, ry);
#endif
  int a = TOUCH_SWAP_XY ? ry : rx, b = TOUCH_SWAP_XY ? rx : ry;
  x = constrain(map(a, calL, calR, 0, NAV_VIEW_WIDTH - 1), 0, NAV_VIEW_WIDTH - 1);
  y = constrain(map(b, calT, calB, 0, NAV_VIEW_HEIGHT - 1), 0, NAV_VIEW_HEIGHT - 1);
  if (displayFlipped()) {
    x = NAV_VIEW_WIDTH - 1 - x;
    y = NAV_VIEW_HEIGHT - 1 - y;
  }
  return true;
}
