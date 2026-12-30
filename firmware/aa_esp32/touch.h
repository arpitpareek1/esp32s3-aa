#pragma once

// The display shield's resistive touch panel. Its two layers share four pins with
// the display bus (config.h), so it is read only between display transfers, from
// the same task that draws (aa_view.cpp).

// True while the panel is pressed, with raw readings (0..4095) along each layer.
bool touchReadRaw(int& rawX, int& rawY);

// True while pressed, with the position in screen pixels (landscape 320x240).
bool touchRead(int& x, int& y);

// Raw-to-screen calibration (left/right raw values of the screen's x axis, top/bottom of its y axis), kept in flash.
void touchSetCalibration(int l, int r, int t, int b);
void touchLoadCalibration();
void touchSaveCalibration();
