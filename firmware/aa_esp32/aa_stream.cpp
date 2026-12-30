#include "aa_stream.h"

#include <WiFi.h>
#include <esp_heap_caps.h>
#include "config.h"

// Three PSRAM buffers: one being filled by the receiving task, one holding the newest finished frame, one
// possibly being decoded by the display task, so neither ever waits for the other.
static constexpr int BUFFERS = 3;
static uint8_t* buf[BUFFERS];
static size_t bufLen[BUFFERS];
static int newest = -1;      // finished frame the display has not taken yet (or the last one)
static int decoding = -1;    // buffer the display holds
static uint32_t newestSeq = 0;
static portMUX_TYPE lock = portMUX_INITIALIZER_UNLOCKED;
static volatile uint32_t lastFrameMs = 0;
static volatile uint32_t framesReceived = 0;
static volatile uint32_t statFrames = 0, statBytes = 0, statMs = 0;

static WiFiServer server(AA_TCP_PORT);

// Reads exactly n bytes; false on a closed connection or 3 s without data.
static bool readFully(WiFiClient& c, uint8_t* dst, size_t n) {
  size_t got = 0;
  uint32_t last = millis();
  while (got < n) {
    int r = c.read(dst + got, n - got);
    if (r > 0) {
      got += r;
      last = millis();
    } else {
      if (!c.connected() || millis() - last > 3000) return false;
      vTaskDelay(1);
    }
  }
  return true;
}

static int freeBuffer() {
  for (int i = 0; i < BUFFERS; i++)
    if (i != newest && i != decoding) return i;
  return 0;  // cannot happen with three buffers
}

static void receiveTask(void*) {
  for (;;) {
    WiFiClient client = server.available();
    if (!client) {
      vTaskDelay(pdMS_TO_TICKS(20));
      continue;
    }
    client.setNoDelay(true);
    Serial.printf("[AA] Phone connected from %s\n", client.remoteIP().toString().c_str());
    for (;;) {
      uint8_t header[4];
      if (!readFully(client, header, 4)) break;
      uint32_t n = header[0] | (header[1] << 8) | (header[2] << 16) | ((uint32_t)header[3] << 24);
      if (n == 0) continue;  // keep-alive
      if (n > AA_MAX_JPEG_BYTES) {
        Serial.printf("[AA] Frame of %lu bytes refused\n", (unsigned long)n);
        break;
      }
      portENTER_CRITICAL(&lock);
      int w = freeBuffer();
      portEXIT_CRITICAL(&lock);
      uint32_t t0 = millis();
      if (!readFully(client, buf[w], n)) break;
      statMs += millis() - t0;
      statBytes += n;
      statFrames++;
      portENTER_CRITICAL(&lock);
      bufLen[w] = n;
      newest = w;
      newestSeq++;
      portEXIT_CRITICAL(&lock);
      lastFrameMs = millis();
      framesReceived++;
    }
    client.stop();
    Serial.println("[AA] Phone disconnected");
  }
}

bool aaStreamBegin() {
  for (auto& b : buf) {
    b = (uint8_t*)heap_caps_malloc(AA_MAX_JPEG_BYTES, MALLOC_CAP_SPIRAM);
    if (!b) return false;
  }
  WiFi.mode(WIFI_AP);
  if (!WiFi.softAP(AA_WIFI_SSID, AA_WIFI_PASSWORD, AA_WIFI_CHANNEL, 0, 1)) return false;
  WiFi.setTxPower(AA_WIFI_TX_POWER);
  server.begin();
  server.setNoDelay(true);
  Serial.printf("[AA] Wi-Fi \"%s\" on channel %d, TCP port %d, address %s\n", AA_WIFI_SSID, AA_WIFI_CHANNEL, AA_TCP_PORT,
                WiFi.softAPIP().toString().c_str());
  // Core 0 is the Wi-Fi core; the display runs on core 1.
  return xTaskCreatePinnedToCore(receiveTask, "aa_rx", 6144, nullptr, 2, nullptr, 0) == pdPASS;
}

bool aaStreamActive() {
  return framesReceived > 0 && millis() - lastFrameMs < AA_STALE_MS;
}

bool aaStreamTake(const uint8_t*& jpeg, size_t& length, uint32_t& seq, uint32_t shownSeq) {
  bool have = false;
  portENTER_CRITICAL(&lock);
  if (newest >= 0 && newestSeq != shownSeq) {
    decoding = newest;
    jpeg = buf[newest];
    length = bufLen[newest];
    seq = newestSeq;
    have = true;
  }
  portEXIT_CRITICAL(&lock);
  return have;
}

void aaStreamRelease() {
  portENTER_CRITICAL(&lock);
  decoding = -1;
  portEXIT_CRITICAL(&lock);
}

void aaStreamStats(uint32_t& frames, uint32_t& bytes, uint32_t& ms) {
  frames = statFrames;
  bytes = statBytes;
  ms = statMs;
  statFrames = statBytes = statMs = 0;
}
