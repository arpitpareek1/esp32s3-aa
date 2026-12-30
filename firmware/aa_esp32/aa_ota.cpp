#include "aa_ota.h"

#include <WiFi.h>
#include <esp_ota_ops.h>
#include <mbedtls/pk.h>
#include <mbedtls/sha256.h>
#include "aa_view.h"
#include "config.h"
#include "ota_key.h"

static WiFiServer server(AA_OTA_PORT);

// Tells the Arduino core not to approve a new firmware by itself at boot: aaOtaCheckNewFirmware() does.
extern "C" bool verifyRollbackLater() { return true; }

static bool readFully(WiFiClient& c, uint8_t* dst, size_t n) {
  size_t got = 0;
  uint32_t last = millis();
  while (got < n) {
    int r = c.read(dst + got, n - got);
    if (r > 0) {
      got += r;
      last = millis();
    } else {
      if (!c.connected() || millis() - last > 8000) return false;
      vTaskDelay(1);
    }
  }
  return true;
}

static bool signatureOk(const uint8_t hash[32], const uint8_t* sig, size_t sigLen) {
  mbedtls_pk_context pk;
  mbedtls_pk_init(&pk);
  bool ok = mbedtls_pk_parse_public_key(&pk, reinterpret_cast<const uint8_t*>(OTA_PUBLIC_KEY), sizeof(OTA_PUBLIC_KEY)) == 0 &&
            mbedtls_pk_verify(&pk, MBEDTLS_MD_SHA256, hash, 32, sig, sigLen) == 0;
  mbedtls_pk_free(&pk);
  return ok;
}

// Receives one update into the unused firmware slot. Returns nullptr when it is in place, or what went wrong.
static const char* receiveUpdate(WiFiClient& c) {
  uint8_t head[12];
  if (!readFully(c, head, sizeof(head)) || memcmp(head, "RCOTA1", 6) != 0) return "not an update";
  const uint32_t size = head[6] | (head[7] << 8) | (head[8] << 16) | ((uint32_t)head[9] << 24);
  const size_t sigLen = head[10] | (head[11] << 8);
  uint8_t sig[80];
  if (sigLen == 0 || sigLen > sizeof(sig) || !readFully(c, sig, sigLen)) return "bad signature size";
  const esp_partition_t* slot = esp_ota_get_next_update_partition(nullptr);
  if (!slot || size < 1024 || size > slot->size) return "bad image size";

  Serial.printf("[OTA] Receiving %lu bytes into %s\n", (unsigned long)size, slot->label);
  esp_ota_handle_t ota;
  if (esp_ota_begin(slot, OTA_WITH_SEQUENTIAL_WRITES, &ota) != ESP_OK) return "flash not ready";
  static uint8_t block[4096];
  mbedtls_sha256_context sha;
  mbedtls_sha256_init(&sha);
  mbedtls_sha256_starts(&sha, 0);
  const char* error = nullptr;
  for (uint32_t done = 0; done < size && !error;) {
    size_t n = min((uint32_t)sizeof(block), size - done);
    if (!readFully(c, block, n)) error = "connection lost";
    else if (esp_ota_write(ota, block, n) != ESP_OK) error = "flash write failed";
    mbedtls_sha256_update(&sha, block, n);
    done += n;
    aaViewSetUpdate(done * 100ULL / size);
  }
  uint8_t hash[32];
  mbedtls_sha256_finish(&sha, hash);
  mbedtls_sha256_free(&sha);
  if (!error && !signatureOk(hash, sig, sigLen)) error = "signature is not valid";
  if (error) {
    esp_ota_abort(ota);
    return error;
  }
  if (esp_ota_end(ota) != ESP_OK) return "image is damaged";
  if (esp_ota_set_boot_partition(slot) != ESP_OK) return "could not switch firmware";
  return nullptr;
}

static void otaTask(void*) {
  for (;;) {
    WiFiClient client = server.available();
    if (!client) {
      vTaskDelay(pdMS_TO_TICKS(200));
      continue;
    }
    const char* error = receiveUpdate(client);
    client.print(error ? String("ERR ") + error + "\n" : String("OK\n"));
    client.flush();
    delay(500);
    client.stop();
    if (!error) {
      Serial.println("[OTA] Update in place, restarting");
      delay(500);
      ESP.restart();
    }
    Serial.printf("[OTA] Refused: %s\n", error);
    aaViewSetUpdate(-1);
  }
}

bool aaOtaBegin() {
  server.begin();
  return xTaskCreatePinnedToCore(otaTask, "aa_ota", 8192, nullptr, 1, nullptr, 0) == pdPASS;
}

void aaOtaCheckNewFirmware(bool healthy) {
  static bool checked = false;
  if (checked || (healthy && millis() < 15000)) return;
  checked = true;
  esp_ota_img_states_t state;
  if (esp_ota_get_state_partition(esp_ota_get_running_partition(), &state) != ESP_OK || state != ESP_OTA_IMG_PENDING_VERIFY) return;
  if (healthy) {
    esp_ota_mark_app_valid_cancel_rollback();
    Serial.println("[OTA] New firmware works, keeping it");
  } else {
    Serial.println("[OTA] New firmware did not start properly, going back");
    esp_ota_mark_app_invalid_rollback_and_reboot();
  }
}
