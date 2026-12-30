#pragma once

// BLE server: advertises NAV_DEVICE_NAME. The phone writes pings (ignored), the rotation and calibration requests; the ESP32 notifies the phone of
// Android Auto controls ({"t":"aa","a":"maps"}). No pairing: the link is not encrypted.

void bleBegin();

// Notifies the phone, if it has subscribed.
void bleSendEvent(const char* json);

// Each returns true once per event.
bool bleTakeConnected();
bool bleTakeDisconnected(int& reason);
