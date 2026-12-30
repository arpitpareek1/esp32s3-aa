#include "display.h"

#include <esp_heap_caps.h>
#include <esp_lcd_io_i80.h>
#include <esp_lcd_panel_io.h>
#include <esp_private/gpio.h>
#include <esp_rom_gpio.h>
#include <soc/io_mux_reg.h>
#include <soc/lcd_periph.h>
#include "config.h"

// The ESP32-S3's LCD peripheral drives the shield's 8-bit (Intel 8080) bus, as
// Waveshare's boards drive theirs: the hardware makes the write clock, so every
// byte gets the same clean timing, and rows go out by DMA from two small internal
// buffers in turn (one is filled while the other is sent).
static esp_lcd_i80_bus_handle_t bus = nullptr;
static esp_lcd_panel_io_handle_t io = nullptr;
static uint8_t* dmaBuf[2] = {nullptr, nullptr};
static SemaphoreHandle_t freeBufs = nullptr;  // how many of the two buffers are free

static const int ROW_BYTES = 320 * 2;

static bool IRAM_ATTR onSent(esp_lcd_panel_io_handle_t, esp_lcd_panel_io_event_data_t*, void*) {
  BaseType_t woken = pdFALSE;
  xSemaphoreGiveFromISR(freeBufs, &woken);
  return woken == pdTRUE;
}

// touch.cpp borrows LCD_D0, LCD_D1, LCD_RS and LCD_CS between transfers; this
// hands them back to the LCD peripheral.
static void reclaimPins() {
  const auto& sig = lcd_periph_i80_signals.buses[0];
  const struct { int pin, signal; } shared[] = {
    {DISPLAY_PIN_D0, sig.data_sigs[0]}, {DISPLAY_PIN_D1, sig.data_sigs[1]},
    {DISPLAY_PIN_RS, sig.dc_sig}, {DISPLAY_PIN_CS, sig.cs_sig},
  };
  for (const auto& s : shared) {
    gpio_func_sel((gpio_num_t)s.pin, PIN_FUNC_GPIO);
    gpio_set_direction((gpio_num_t)s.pin, GPIO_MODE_OUTPUT);
    esp_rom_gpio_connect_out_signal(s.pin, s.signal, false, false);
  }
}

static void param(uint8_t cmd, std::initializer_list<uint8_t> data = {}) {
  esp_lcd_panel_io_tx_param(io, cmd, data.size() ? data.begin() : nullptr, data.size());
}

static volatile bool flipped = false;

bool displayFlipped() { return flipped; }
void displaySetFlip(bool on) { flipped = on; }

static void sendSettings() {
  param(0x3A, {0x55});  // 16-bit colour
  param(0x36, {(uint8_t)(flipped ? 0xE8 : 0x28)});  // landscape 320x240, BGR (0xE8: turned 180 degrees)
  param(0x29);          // display on
}

void displayBegin() {
  pinMode(DISPLAY_PIN_RD, OUTPUT);
  digitalWrite(DISPLAY_PIN_RD, HIGH);  // reads are never used
  pinMode(DISPLAY_PIN_RST, OUTPUT);
  digitalWrite(DISPLAY_PIN_RST, LOW);
  delay(20);
  digitalWrite(DISPLAY_PIN_RST, HIGH);
  delay(150);

  esp_lcd_i80_bus_config_t busConfig = {};
  busConfig.dc_gpio_num = DISPLAY_PIN_RS;
  busConfig.wr_gpio_num = DISPLAY_PIN_WR;
  busConfig.clk_src = LCD_CLK_SRC_DEFAULT;
  const int data[8] = {DISPLAY_PIN_D0, DISPLAY_PIN_D1, DISPLAY_PIN_D2, DISPLAY_PIN_D3,
                       DISPLAY_PIN_D4, DISPLAY_PIN_D5, DISPLAY_PIN_D6, DISPLAY_PIN_D7};
  for (int i = 0; i < 8; i++) busConfig.data_gpio_nums[i] = data[i];
  busConfig.bus_width = 8;
  busConfig.max_transfer_bytes = DISPLAY_DMA_ROWS * ROW_BYTES;
  busConfig.dma_burst_size = 64;
  ESP_ERROR_CHECK(esp_lcd_new_i80_bus(&busConfig, &bus));

  esp_lcd_panel_io_i80_config_t ioConfig = {};
  ioConfig.cs_gpio_num = DISPLAY_PIN_CS;
  ioConfig.pclk_hz = DISPLAY_PCLK_HZ;
  ioConfig.trans_queue_depth = 4;
  ioConfig.on_color_trans_done = onSent;
  ioConfig.lcd_cmd_bits = 8;
  ioConfig.lcd_param_bits = 8;
  ioConfig.dc_levels.dc_idle_level = 0;
  ioConfig.dc_levels.dc_cmd_level = 0;
  ioConfig.dc_levels.dc_dummy_level = 0;
  ioConfig.dc_levels.dc_data_level = 1;
  ESP_ERROR_CHECK(esp_lcd_new_panel_io_i80(bus, &ioConfig, &io));

  for (auto& b : dmaBuf) b = (uint8_t*)heap_caps_malloc(DISPLAY_DMA_ROWS * ROW_BYTES, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
  freeBufs = xSemaphoreCreateCounting(2, 2);

  param(0x01);  // software reset
  delay(150);
  param(0x11);  // sleep out
  delay(150);
  sendSettings();
}

void displayShow(const uint8_t* px, int y0, int y1, bool resendSettings) {
  if (!px || !io || !dmaBuf[0] || !dmaBuf[1]) return;
  reclaimPins();
  // The shield sometimes resets itself to white (a power dip). Re-sending the
  // settings brings it back; the caller asks for that with the full repaint it
  // does now and then, because the wait costs 5 ms.
  if (resendSettings) {
    param(0x11);  // sleep out (harmless when already awake)
    delay(5);
    sendSettings();
  }
  param(0x2A, {0, 0, 0x01, 0x3F});                                                   // columns 0..319
  param(0x2B, {(uint8_t)(y0 >> 8), (uint8_t)y0, (uint8_t)(y1 >> 8), (uint8_t)y1});  // rows y0..y1
  int k = 0;
  for (int y = y0; y <= y1; y += DISPLAY_DMA_ROWS) {
    size_t n = (size_t)min(DISPLAY_DMA_ROWS, y1 - y + 1) * ROW_BYTES;
    xSemaphoreTake(freeBufs, portMAX_DELAY);  // the older buffer has been sent
    memcpy(dmaBuf[k], px + (size_t)y * ROW_BYTES, n);
    // 0x2C starts writing at the window's top; 0x3C continues where it stopped.
    esp_lcd_panel_io_tx_color(io, y == y0 ? 0x2C : 0x3C, dmaBuf[k], n);
    k ^= 1;
  }
  // Wait until both buffers are back: the bus is idle, so touch may borrow pins.
  xSemaphoreTake(freeBufs, portMAX_DELAY);
  xSemaphoreTake(freeBufs, portMAX_DELAY);
  xSemaphoreGive(freeBufs);
  xSemaphoreGive(freeBufs);
}
