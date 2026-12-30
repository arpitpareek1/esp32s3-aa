#pragma once

#include <stddef.h>
#include <stdint.h>

// Android Auto picture from the phone: the ESP32 runs a Wi-Fi access point and a TCP server (config.h);
// a receiving task keeps the newest JPEG frame (320x240) in PSRAM for the display task.

// Starts the access point and the server. Returns false on failure.
bool aaStreamBegin();

// True while a phone is sending frames (one arrived within AA_STALE_MS).
bool aaStreamActive();

// The newest frame, if it is not the one with sequence number [shownSeq]. The buffer stays valid until
// aaStreamRelease(). Returns false when there is nothing new.
bool aaStreamTake(const uint8_t*& jpeg, size_t& length, uint32_t& seq, uint32_t shownSeq);
void aaStreamRelease();

// For the log: frames, their bytes and the time spent receiving them since the last call.
void aaStreamStats(uint32_t& frames, uint32_t& bytes, uint32_t& ms);
