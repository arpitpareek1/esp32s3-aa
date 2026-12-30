#pragma once

#include <stdint.h>

// The only screen: the Android Auto picture while the phone streams it, otherwise a waiting message. A task on core 1
// draws into a PSRAM sprite, sends only the rows that changed to the display, and turns touch and the button into
// Android Auto controls.

// Starts the display and the drawing task. Returns false on failure.
bool aaViewBegin();

// A control for Android Auto from the touch screen or button: "td:x:y", "tm:x:y", "tu:x:y" (finger down, move, up), "maps", "back".
bool aaViewTakeControl(const char*& action);

// Starts the on-screen touch calibration (four targets) the next time the view runs.
void aaViewRequestCalibration();

// Firmware update progress, 0 to 100, shown instead of everything else; -1 when there is none.
void aaViewSetUpdate(int percent);

// Phone link state, for the waiting message.
void aaViewSetLinkUp(bool up);

// Screenshot over serial: aaViewRequestSnapshot() makes the next finished frame be written to Serial as
// "SNAP_BEGIN\n" + 320x240 RGB565 big endian + "\nSNAP_END\n" (other log lines are held back meanwhile).
void aaViewRequestSnapshot();
bool aaViewSnapshotBusy();
