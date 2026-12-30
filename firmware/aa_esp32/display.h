#pragma once

#define LGFX_USE_V1
#include <LovyanGFX.hpp>

// The 2.4" ILI9341 Arduino shield (LCDWIKI MAR2406) on an 8-bit parallel bus,
// landscape 320x240, driven by the ESP32-S3 LCD peripheral with DMA (pins in config.h).

void displayBegin();

// Sends rows y0..y1 (inclusive) of a 320x240 picture (16-bit, high byte first) to the panel.
// resendSettings: re-wake and re-set the panel first (takes 5 ms; for full repaints).
void displayShow(const uint8_t* px, int y0, int y1, bool resendSettings = true);

// Turns the picture 180 degrees (takes effect with the next frame; the caller repaints in full).
void displaySetFlip(bool on);
bool displayFlipped();
