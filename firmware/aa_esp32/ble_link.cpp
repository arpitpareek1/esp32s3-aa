#include "ble_link.h"

#include <Arduino.h>

#include <NimBLEDevice.h>
#include "config.h"
#include <Preferences.h>
#include "display.h"
#include "aa_view.h"
#include "version.h"

static portMUX_TYPE lock = portMUX_INITIALIZER_UNLOCKED;
static bool connectedEvent = false;
static bool disconnectedEvent = false;
static int disconnectReason = 0;
static NimBLECharacteristic* eventChar = nullptr;

class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer*, NimBLEConnInfo&) override {
    portENTER_CRITICAL(&lock);
    connectedEvent = true;
    portEXIT_CRITICAL(&lock);
  }
  void onDisconnect(NimBLEServer*, NimBLEConnInfo&, int reason) override {
    portENTER_CRITICAL(&lock);
    disconnectedEvent = true;
    disconnectReason = reason;
    portEXIT_CRITICAL(&lock);
  }
};

// The phone's writes: pings (ignored; they only keep the link checked on its side) and two settings.
class MessageCallbacks : public NimBLECharacteristicCallbacks {
  // {"t":"ver"}: answered with the firmware version. {"t":"cal"}: start the touch calibration. {"t":"rot","v":0|1}: the display turned 180 degrees (kept over restarts).
  void onWrite(NimBLECharacteristic* c, NimBLEConnInfo&) override {
    std::string v = c->getValue();
    if (v.find("\"ver\"") != std::string::npos) { bleSendEvent("{\"t\":\"ver\",\"v\":\"" FW_VERSION "\"}"); return; }
    if (v.find("\"cal\"") != std::string::npos) { aaViewRequestCalibration(); return; }
    if (v.find("\"rot\"") == std::string::npos) return;
    bool on = v.find("\"v\":1") != std::string::npos;
    if (on == displayFlipped()) return;
    displaySetFlip(on);
    Preferences p;
    p.begin("ridecast", false);
    p.putBool("flip", on);
    p.end();
  }
};

static ServerCallbacks serverCallbacks;
static MessageCallbacks messageCallbacks;

void bleBegin() {
  {
    Preferences p;
    p.begin("ridecast", true);
    displaySetFlip(p.getBool("flip", false));
    p.end();
  }
  NimBLEDevice::init(NAV_DEVICE_NAME);
  NimBLEDevice::setMTU(NAV_PREFERRED_MTU);
  // Full power (+9 dBm) disturbs the display wires (yellow bands); the phone is close by.
  NimBLEDevice::setPower(NAV_BLE_TX_DBM);
  NimBLEServer* server = NimBLEDevice::createServer();
  server->setCallbacks(&serverCallbacks);
  server->advertiseOnDisconnect(true);

  NimBLEService* service = server->createService(NAV_SERVICE_UUID);
  NimBLECharacteristic* chr =
      service->createCharacteristic(NAV_MESSAGE_CHAR_UUID, NIMBLE_PROPERTY::WRITE, NAV_MAX_PAYLOAD);
  chr->setCallbacks(&messageCallbacks);
  eventChar = service->createCharacteristic(NAV_EVENT_CHAR_UUID, NIMBLE_PROPERTY::NOTIFY);
  service->start();
  server->start();

  // The 128-bit service UUID fills most of the advertising packet, so the name goes in the scan response.
  NimBLEAdvertisementData adv;
  adv.setFlags(BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP);
  adv.addServiceUUID(NimBLEUUID(NAV_SERVICE_UUID));
  NimBLEAdvertisementData scan;
  scan.setName(NAV_DEVICE_NAME);
  NimBLEAdvertising* advertising = NimBLEDevice::getAdvertising();
  advertising->setAdvertisementData(adv);
  advertising->setScanResponseData(scan);
  advertising->start();
}

void bleSendEvent(const char* json) {
  if (!eventChar) return;
  eventChar->setValue(reinterpret_cast<const uint8_t*>(json), strlen(json));
  eventChar->notify();
}

bool bleTakeConnected() {
  portENTER_CRITICAL(&lock);
  bool e = connectedEvent;
  connectedEvent = false;
  portEXIT_CRITICAL(&lock);
  return e;
}

bool bleTakeDisconnected(int& reason) {
  portENTER_CRITICAL(&lock);
  bool e = disconnectedEvent;
  reason = disconnectReason;
  disconnectedEvent = false;
  portEXIT_CRITICAL(&lock);
  return e;
}
