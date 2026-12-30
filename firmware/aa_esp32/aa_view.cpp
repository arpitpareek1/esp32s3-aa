#include "aa_view.h"

#include <math.h>
#include <string.h>
#include "config.h"
#include "aa_stream.h"
#include "display.h"
#include "touch.h"
#include <esp_heap_caps.h>
#include "esp_jpeg_dec.h"

static constexpr int W = NAV_VIEW_WIDTH;
static constexpr int H = NAV_VIEW_HEIGHT;

static LGFX_Sprite frame;  // drawn here, then sent by displayShow()
static LGFX_Sprite shown;  // copy of what the panel shows
static volatile bool linkUp = false;

extern TaskHandle_t loopTaskHandle;  // the Arduino core's task that runs loop()

// ---- Controls for Android Auto, queued for loop() to send to the phone as {"t":"aa","a":...} ----
static char aaQueue[16][24];
static volatile uint8_t aaHead = 0, aaTail = 0;
static void aaSend(const char* action) {
  uint8_t next = (aaHead + 1) & 15;
  if (next == aaTail) return;  // full: drop
  strncpy(aaQueue[aaHead], action, sizeof(aaQueue[0]) - 1);
  aaQueue[aaHead][sizeof(aaQueue[0]) - 1] = 0;
  aaHead = next;
  if (loopTaskHandle) xTaskNotifyGive(loopTaskHandle);  // loop() sends it at once
}
bool aaViewTakeControl(const char*& action) {
  static char out[24];
  if (aaTail == aaHead) return false;
  strcpy(out, aaQueue[aaTail]);
  action = out;
  aaTail = (aaTail + 1) & 15;
  return true;
}

// Touch like a phone: the finger's position goes to Android Auto as down / move / up ("td:x:y", "tm:x:y", "tu:x:y", screen
// pixels), so a tap opens what is under it and a drag scrolls. A resistive panel drops contact for a moment and reads
// the first touch roughly, so a touch starts after two readings (their average is where it goes down), and it ends only
// after AA_RELEASE_MS without contact.
#define AA_RELEASE_MS 60          // every tap waits this long before Android Auto acts on it; too short makes one press two taps
#define AA_DRAG_START_PX 10       // a pressing finger rolls a few pixels; less than this is still a tap
#define AA_RELEASE_MOVING_MS 120  // a moving finger on a resistive panel loses contact more often
#define AA_RELEASE_FIRST_MS 110   // only one reading so far: a fast swipe often drops out right after it
#define AA_SWIPE_START_PX 40      // second reading this far from the first: a fast swipe, so it starts at the first one
static void aaSendTouch(char kind, int x, int y) {
  char a[24];
  snprintf(a, sizeof(a), "t%c:%d:%d", kind, x, y);
  aaSend(a);
}
static void aaTouch() {
  static int state = 0;  // 0 none, 1 first reading seen, 2 down
  static int sx = 0, sy = 0, lx = 0, ly = 0;
  static bool moved = false;
  static uint32_t lastContact = 0, lastMove = 0, longestGap = 0;
  uint32_t now = millis();
  int x, y;
  if (!touchRead(x, y)) {
    if (state == 0 || now - lastContact < (state == 1 ? AA_RELEASE_FIRST_MS : moved ? AA_RELEASE_MOVING_MS : AA_RELEASE_MS)) return;
    if (state == 1) aaSendTouch('d', sx, sy);  // a very quick tap: down and up at once
    aaSendTouch('u', moved ? lx : sx, moved ? ly : sy);
    if (!aaViewSnapshotBusy()) Serial.printf("[TOUCH] %s, longest dropout %lu ms\n", moved ? "drag" : "tap", (unsigned long)longestGap);
    state = 0;
    return;
  }
  if (state != 0) longestGap = max(longestGap, now - lastContact);
  lastContact = now;
  if (state == 0) {
    longestGap = 0;
    state = 1; sx = x; sy = y; moved = false;
    return;
  }
  if (state == 1) {
    if (abs(x - sx) < AA_SWIPE_START_PX && abs(y - sy) < AA_SWIPE_START_PX) {
      sx = (sx + x) / 2; sy = (sy + y) / 2;
    }
    lx = sx; ly = sy; lastMove = now;
    aaSendTouch('d', sx, sy);
    state = 2;
    return;
  }
  x = (lx + x) / 2;
  y = (ly + y) / 2;
  if ((abs(x - sx) >= AA_DRAG_START_PX || abs(y - sy) >= AA_DRAG_START_PX || moved) && (abs(x - lx) >= 2 || abs(y - ly) >= 2) && now - lastMove >= 18) {
    moved = true;
    lx = x; ly = y; lastMove = now;
    aaSendTouch('m', x, y);
  }
}

// The shield's button (or BOOT): a short press opens Maps (acting when it is released); held AA_BUTTON_BACK_MS it is Back.
static void aaButton() {
  static bool rawWas = false, stable = false, sent = false;
  static uint32_t changedAt = 0, downAt = 0;
  bool raw = digitalRead(NAV_BUTTON_PIN) == LOW || digitalRead(NAV_BOOT_BUTTON_PIN) == LOW;
  uint32_t now = millis();
  if (raw != rawWas) {
    rawWas = raw;
    changedAt = now;
  }
  if (raw != stable && now - changedAt >= NAV_BUTTON_DEBOUNCE_MS) {
    stable = raw;
    if (stable) {
      downAt = now;
      sent = false;
    } else if (!sent && aaStreamActive()) {
      aaSend("maps");  // released before the hold time
    }
  }
  if (stable && !sent && now - downAt >= AA_BUTTON_BACK_MS) {
    if (aaStreamActive()) aaSend("back");
    sent = true;
  }
}

// ---- Touch calibration: press four targets, the raw readings become the screen's edges ----
static volatile bool calRequested = false;
void aaViewRequestCalibration() { calRequested = true; }

static void calDraw(int tx, int ty, int index, const char* msg) {
  frame.fillScreen(0x0000);
  frame.setFont(&fonts::FreeSans9pt7b);
  frame.setTextDatum(lgfx::middle_center);
  frame.setTextColor(0xFFFF);
  frame.drawString("Touch calibration", W / 2, 80);
  frame.setTextColor(0x07FF);
  frame.drawString(msg, W / 2, 108);
  char c[16];
  snprintf(c, sizeof(c), "%d / 4", index + 1);
  frame.setTextColor(0x8410);
  frame.drawString(c, W / 2, 136);
  frame.drawCircle(tx, ty, 14, 0xF81F);
  frame.drawCircle(tx, ty, 4, 0xFFE0);
  frame.drawFastHLine(tx - 22, ty, 44, 0xF81F);
  frame.drawFastVLine(tx, ty - 22, 44, 0xF81F);
  displayShow(static_cast<const uint8_t*>(frame.getBuffer()), 0, H - 1, true);
}

// Waits for a steady press and returns the average raw reading; false after the time runs out.
static bool calWait(int& rx, int& ry) {
  uint32_t until = millis() + 25000;
  while (millis() < until) {
    int sumX = 0, sumY = 0, n = 0, x, y;
    uint32_t lost = 0;
    while (millis() < until) {
      if (touchReadRaw(x, y)) { sumX += x; sumY += y; n++; lost = millis(); if (n >= 14) break; }
      else if (n && millis() - lost > 120) { n = 0; sumX = sumY = 0; }  // let go too early: start over
      vTaskDelay(pdMS_TO_TICKS(12));
    }
    if (n >= 14) {
      rx = sumX / n; ry = sumY / n;
      while (true) {  // wait for the finger to lift
        uint32_t t = millis();
        bool any = false;
        while (millis() - t < 200) { if (touchReadRaw(x, y)) { any = true; break; } vTaskDelay(pdMS_TO_TICKS(12)); }
        if (!any) return true;
        if (millis() > until + 5000) return true;
      }
    }
  }
  return false;
}

static void runCalibration() {
  const int pts[4][2] = {{24, 24}, {295, 24}, {24, 215}, {295, 215}};
  int rawA[4], rawB[4];
  bool flip = displayFlipped();
  for (int i = 0; i < 4; i++) {
    int tx = pts[i][0], ty = pts[i][1];
    calDraw(tx, ty, i, "Press the centre of the target");
    int rx, ry;
    if (!calWait(rx, ry)) {
      calDraw(W / 2, H - 40, 0, "Timed out - nothing changed");
      delay(1500);
      return;
    }
    // A flipped display shows the target at the opposite corner of the panel's own frame; this table is in the panel's frame.
    rawA[i] = TOUCH_SWAP_XY ? ry : rx;
    rawB[i] = TOUCH_SWAP_XY ? rx : ry;
  }
  // Order of the panel's frame: if flipped, target i sits at corner 3-i.
  int a[4], b[4];
  for (int i = 0; i < 4; i++) { int j = flip ? 3 - i : i; a[j] = rawA[i]; b[j] = rawB[i]; }
  float aL = (a[0] + a[2]) / 2.0f, aR = (a[1] + a[3]) / 2.0f;
  float bT = (b[0] + b[1]) / 2.0f, bB = (b[2] + b[3]) / 2.0f;
  float sa = (aR - aL) / 271.0f, sb = (bB - bT) / 191.0f;
  int L = (int)(aL - 24 * sa), R = (int)(aL + 295 * sa);
  int T = (int)(bT - 24 * sb), B = (int)(bT + 215 * sb);
  Serial.printf("[CAL] a %d %d %d %d b %d %d %d %d -> L %d R %d T %d B %d\n", a[0], a[1], a[2], a[3], b[0], b[1], b[2], b[3], L, R, T, B);
  if (abs(R - L) < 400 || abs(B - T) < 400) {
    calDraw(W / 2, H - 40, 0, "Did not work - nothing changed");
    delay(1800);
    return;
  }
  touchSetCalibration(L, R, T, B);
  touchSaveCalibration();
  calDraw(W / 2, H - 40, 0, "Saved");
  delay(900);
}

// ---- Drawing ----
// Pictures are unpacked while the previous one is being sent to the display, so the slower of the two sets the pace instead of
// their sum. Sending is mostly DMA with the CPU waiting, so both share core 1: the view task has the higher priority and the
// decoder uses its waits. Core 0 is left to Wi-Fi and Bluetooth (decoding there took two to three times longer). Decoded pictures (big-endian RGB565) wait in a mailbox of four PSRAM buffers: one being decoded, the
// newest finished one, and up to two held by the view (the one on the panel and the one replacing it).
static constexpr int PICS = 4;
static uint8_t* pic[PICS];
static int picNewest = -1, picShown = -1, picNext = -1;
static portMUX_TYPE picLock = portMUX_INITIALIZER_UNLOCKED;
static TaskHandle_t viewHandle = nullptr;
static volatile uint32_t statDecoded = 0, statDecodeUs = 0, statShown = 0, statPushUs = 0;

// Espressif's optimised decoder (SIMD on the ESP32-S3) is several times faster than the one built into LovyanGFX, which only
// runs when it fails.
static bool fastDecode(const uint8_t* jpeg, size_t length, uint8_t* out) {
  jpeg_dec_config_t cfg = DEFAULT_JPEG_DEC_CONFIG();
  cfg.output_type = JPEG_PIXEL_FORMAT_RGB565_BE;
  jpeg_dec_handle_t dec = nullptr;
  if (jpeg_dec_open(&cfg, &dec) != JPEG_ERR_OK) return false;
  jpeg_dec_io_t io = {};
  io.inbuf = const_cast<uint8_t*>(jpeg);
  io.inbuf_len = (int)length;
  io.outbuf = out;
  jpeg_dec_header_info_t info = {};
  bool ok = jpeg_dec_parse_header(dec, &io, &info) == JPEG_ERR_OK && info.width == W && info.height == H &&
            jpeg_dec_process(dec, &io) == JPEG_ERR_OK;
  jpeg_dec_close(dec);
  return ok;
}

static void decodeTask(void*) {
  static LGFX_Sprite slow;
  uint32_t seenSeq = 0;
  for (;;) {
    const uint8_t* jpeg;
    size_t length;
    uint32_t seq;
    if (!aaStreamTake(jpeg, length, seq, seenSeq)) {
      vTaskDelay(pdMS_TO_TICKS(2));
      continue;
    }
    int w = 0;
    portENTER_CRITICAL(&picLock);
    while (w == picNewest || w == picShown || w == picNext) w++;  // four buffers, at most three taken
    portEXIT_CRITICAL(&picLock);
    uint32_t t0 = micros();
    if (!fastDecode(jpeg, length, pic[w])) {
      slow.setBuffer(pic[w], W, H, 16);
      slow.drawJpg(jpeg, length, 0, 0, W, H);
    }
    aaStreamRelease();
    seenSeq = seq;
    statDecodeUs += micros() - t0;
    statDecoded++;
    portENTER_CRITICAL(&picLock);
    picNewest = w;
    portEXIT_CRITICAL(&picLock);
    if (viewHandle) xTaskNotifyGive(viewHandle);
  }
}

// Takes the newest decoded picture into picNext; false when there is none newer than the one shown.
static bool takePicture() {
  portENTER_CRITICAL(&picLock);
  bool have = picNewest >= 0;
  if (have) {
    picNext = picNewest;
    picNewest = -1;
  }
  portEXIT_CRITICAL(&picLock);
  return have;
}

static void logStats() {
  static uint32_t last = 0;
  uint32_t ms = millis() - last;
  if (ms < 2000) return;
  last = millis();
  if (statShown || statDecoded) {
    char line[200];
    uint32_t got, gotBytes, gotMs;
    aaStreamStats(got, gotBytes, gotMs);
    snprintf(line, sizeof(line), "[AA] shown %.1f fps, decoded %.1f fps: decode %lu ms, screen %lu ms each; received %.1f fps, %lu KB in %lu ms each", statShown * 1000.0f / ms,
             statDecoded * 1000.0f / ms, (unsigned long)(statDecoded ? statDecodeUs / statDecoded / 1000 : 0),
             (unsigned long)(statShown ? statPushUs / statShown / 1000 : 0), got * 1000.0f / ms,
             (unsigned long)(got ? gotBytes / got / 1024 : 0), (unsigned long)(got ? gotMs / got : 0));
    if (!aaViewSnapshotBusy()) Serial.println(line);
  }
  statDecoded = statDecodeUs = statShown = statPushUs = 0;
}

// ---- Idle scene: shown until the phone streams Android Auto ----
#include "rider.h"
static uint16_t rgb(int r, int g, int b) { return lgfx::color565(r, g, b); }
static constexpr int RIDER_Y = H - RIDER_H;  // the picture sits at the bottom, the title above it

static const char* const QUOTES[] = {
    "Lost? No, scenic route.",
    "Recalculating life choices...",
    "Bugs: the free protein snack.",
    "I brake for chai.",
    "Pothole detected. By my spine.",
    "Honk if a part falls off.",
    "My other ride is also broke.",
    "Helmet hair, don't care.",
    "ETA: depends on the cows.",
    "Will ride for samosas.",
};
static constexpr int QUOTE_COUNT = sizeof(QUOTES) / sizeof(QUOTES[0]);

// Draws the GIF's current frame (full colour) straight into the sprite's buffer.
static void drawRider(int index) {
  memcpy(static_cast<uint16_t*>(frame.getBuffer()) + RIDER_Y * W, RIDER[index], RIDER_W * RIDER_H * 2);
}

// The waiting screen, in the look of the riding GIF: flat grey, a rider on a caf� racer, the cream helmet and red of its
// colours for the title. The three frames loop; they run faster once the phone is linked.
static void drawWaiting() {
  const float t = millis() / 1000.0f;
  const uint16_t bgc = lgfx::color565(111, 111, 111);  // the GIF's own grey
  frame.fillRect(0, 0, W, RIDER_Y, bgc);
  drawRider((millis() / (linkUp ? 90 : 130)) % RIDER_FRAMES);

  // title: cream with a red edge
  frame.setTextDatum(lgfx::middle_center);
  frame.setFont(&fonts::FreeSansBold18pt7b);
  frame.setTextColor(rgb(190, 40, 36));
  frame.drawString("RIDECAST", W / 2 + 2, 24);
  frame.setTextColor(rgb(244, 236, 206));
  frame.drawString("RIDECAST", W / 2, 22);

  // a one-liner typed out letter by letter
  uint32_t ms = millis();
  const char* q = QUOTES[(ms / 5000) % QUOTE_COUNT];
  size_t shown = min((size_t)strlen(q), (size_t)((ms % 5000) / 45));
  char line[40];
  memcpy(line, q, shown);
  line[shown] = '\0';
  if ((ms / 300) % 2 == 0 && shown < strlen(q) + 1) strncat(line, "_", sizeof(line) - strlen(line) - 1);
  frame.setFont(&fonts::FreeSans9pt7b);
  frame.setTextColor(rgb(235, 235, 235));
  frame.drawString(line, W / 2, 52);

  // status bar
  frame.fillRect(0, 214, W, 26, rgb(26, 26, 34));
  frame.drawFastHLine(0, 214, W, rgb(190, 40, 36));
  uint16_t dot = linkUp ? rgb(70, 210, 110) : rgb(240, 170, 50);
  int pr = 3 + (int)(1.5f * sinf(t * 5.0f));
  frame.fillCircle(30, 227, pr, dot);
  frame.setTextDatum(lgfx::middle_left);
  frame.setTextColor(rgb(235, 235, 240));
  frame.drawString(linkUp ? "Phone linked, starting..." : "Waiting for the phone...", 44, 227);
}

// ---- Firmware update (aa_ota.cpp) ----
static volatile int updatePercent = -1;
void aaViewSetUpdate(int percent) { updatePercent = percent; }

static void drawUpdate(int percent) {
  const uint16_t red = rgb(190, 40, 36);
  frame.fillScreen(rgb(26, 26, 34));
  frame.setTextDatum(lgfx::middle_center);
  frame.setFont(&fonts::FreeSansBold18pt7b);
  frame.setTextColor(rgb(244, 236, 206));
  frame.drawString("UPDATING", W / 2, 70);
  frame.drawRect(40, 112, W - 80, 16, red);
  frame.fillRect(42, 114, (W - 84) * percent / 100, 12, red);
  frame.setFont(&fonts::FreeSans9pt7b);
  frame.setTextColor(rgb(235, 235, 235));
  char line[32];
  snprintf(line, sizeof(line), percent < 100 ? "%d %%" : "Restarting...", percent);
  frame.drawString(line, W / 2, 152);
  frame.drawString("Keep the display powered", W / 2, 186);
}

static volatile bool snapRequested = false;
static volatile bool snapBusy = false;

void aaViewRequestSnapshot() { snapRequested = true; }
bool aaViewSnapshotBusy() { return snapBusy; }

static void dumpSnapshot(const uint8_t* px) {
  snapBusy = true;
  delay(50);  // let a log line in flight finish
  Serial.print("\nSNAP_BEGIN\n");
  Serial.write(px, W * H * 2);
  Serial.print("\nSNAP_END\n");
  Serial.flush();
  snapBusy = false;
  snapRequested = false;
}

static bool changedRows(const uint8_t* a, const uint8_t* b, int& y0, int& y1) {
  const size_t rowBytes = W * 2;
  for (y0 = 0; y0 < H && !memcmp(a + y0 * rowBytes, b + y0 * rowBytes, rowBytes);) y0++;
  if (y0 == H) return false;
  for (y1 = H - 1; y1 > y0 && !memcmp(a + y1 * rowBytes, b + y1 * rowBytes, rowBytes);) y1--;
  return true;
}

// Touch is checked every NAV_TOUCH_POLL_MS at least. An Android Auto picture is sent as soon as it is decoded, the idle scene
// is redrawn NAV_VIEW_FPS times a second at most.
static void viewTask(void*) {
  bool first = true, wasLive = false, lastFlip = false;
  uint32_t lastFull = 0, lastDraw = 0;
  uint8_t* const drawn = static_cast<uint8_t*>(frame.getBuffer());
  uint8_t* const drawnBefore = static_cast<uint8_t*>(shown.getBuffer());
  for (;;) {
    if (calRequested) {
      calRequested = false;
      runCalibration();
      first = true;  // repaint everything afterwards
    }
    static int updateShown = -1;
    if (updatePercent >= 0) {
      if (updatePercent != updateShown) {
        updateShown = updatePercent;
        drawUpdate(updateShown);
        displayShow(drawn, 0, H - 1, false);
      }
      first = true;  // repaint everything afterwards
      vTaskDelay(pdMS_TO_TICKS(50));
      continue;
    }
    updateShown = -1;
    bool active = aaStreamActive();
    if (active) aaTouch();
    aaButton();
    uint32_t t0 = millis();
    bool fresh = false;
    if (active) fresh = takePicture();
    bool live = active && (fresh || picShown >= 0);  // until the first picture is decoded the idle scene stays
    if (live != wasLive) first = true;
    wasLive = live;
    if (!live && t0 - lastDraw >= 1000 / NAV_VIEW_FPS) {
      drawWaiting();  // animated: redrawn every frame
      fresh = true;
    }
    bool flipNow = displayFlipped();
    bool full = first || flipNow != lastFlip || t0 - lastFull >= NAV_VIEW_REPAINT_MS;
    if (fresh || full) {
      lastDraw = t0;
      uint32_t pushStart = micros();
      const uint8_t* now = live ? pic[picNext >= 0 ? picNext : picShown] : drawn;
      const uint8_t* before = live ? (picShown >= 0 ? pic[picShown] : nullptr) : drawnBefore;
      if (snapRequested) dumpSnapshot(now);
      int y0 = 0, y1 = H - 1;
      if (full || !before || changedRows(now, before, y0, y1)) {
        if (full) lastFull = t0;
        // In chunks, checking touch in between: a full frame takes ~26 ms.
        for (int c0 = y0; c0 <= y1; c0 += NAV_PUSH_CHUNK_ROWS) {
          displayShow(now, c0, min(c0 + NAV_PUSH_CHUNK_ROWS - 1, y1), full && c0 == y0);
          if (c0 + NAV_PUSH_CHUNK_ROWS <= y1 && active) aaTouch();
        }
        if (!live) {
          const size_t rowBytes = W * 2;
          memcpy(drawnBefore + y0 * rowBytes, drawn + y0 * rowBytes, (y1 - y0 + 1) * rowBytes);
        }
        first = false;
        lastFlip = flipNow;
      }
      if (live && fresh) {
        portENTER_CRITICAL(&picLock);
        picShown = picNext;  // the previous picture's buffer is free again
        picNext = -1;
        portEXIT_CRITICAL(&picLock);
        statPushUs += micros() - pushStart;
        statShown++;
      }
    }
    if (!active && picShown >= 0) {  // stream over: drop its last picture, so a new stream does not start with it
      portENTER_CRITICAL(&picLock);
      picShown = picNewest = -1;
      portEXIT_CRITICAL(&picLock);
    }
    logStats();
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(NAV_TOUCH_POLL_MS));  // until the next picture, or the next look at touch
  }
}

bool aaViewBegin() {
  pinMode(NAV_BUTTON_PIN, INPUT_PULLUP);
  pinMode(NAV_BOOT_BUTTON_PIN, INPUT_PULLUP);
  displayBegin();
  touchLoadCalibration();
  for (LGFX_Sprite* s : {&frame, &shown}) {
    s->setPsram(true);
    s->setColorDepth(16);
    if (!s->createSprite(W, H)) return false;
  }
  for (auto& p : pic) {
    p = static_cast<uint8_t*>(heap_caps_aligned_alloc(16, W * H * 2, MALLOC_CAP_SPIRAM));
    if (!p) return false;
  }
  return xTaskCreatePinnedToCore(viewTask, "aaview", 12288, nullptr, 2, &viewHandle, 1) == pdPASS &&
         xTaskCreatePinnedToCore(decodeTask, "aadec", 12288, nullptr, 1, nullptr, 1) == pdPASS;
}

void aaViewSetLinkUp(bool up) {
  linkUp = up;
}
