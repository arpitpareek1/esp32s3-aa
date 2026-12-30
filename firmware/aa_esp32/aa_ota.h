#pragma once

// Firmware updates from the phone, which downloads them from GitHub: the ESP32 has no internet of its own.
// TCP port AA_OTA_PORT on the ESP32's Wi-Fi. The phone sends "RCOTA1", the image size (4 bytes, little endian), the signature
// size (2 bytes) and the signature (ECDSA P-256 over the image's SHA-256, DER), then the image. The answer is "OK" or "ERR why".
// Only images signed with the release key are started.

// Starts the update server; call after aaStreamBegin().
bool aaOtaBegin();

// Call from loop(). A new firmware counts as good after it has run for a while with everything started ([healthy]);
// one that fails or crashes before that is replaced by the previous firmware.
void aaOtaCheckNewFirmware(bool healthy);
