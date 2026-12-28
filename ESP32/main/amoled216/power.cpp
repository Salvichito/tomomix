// The AXP2101 power chip and sleeping. The chip keeps the board on by itself, measures the battery,
// and switches everything off when it is told to, or when PWR is held for long.
#include "driver/rtc_io.h"
#include "driver/usb_serial_jtag.h"
#include "esp_check.h"
#include "esp_task_wdt.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "hardware.h"

namespace power {

static i2c_master_bus_handle_t bus;
static i2c_master_dev_handle_t chip;
static int charge = -1, millivolts = 0;
static bool isCharging = false, plugged = false;

static bool read(uint8_t reg, uint8_t &value) { return chip && i2c_master_transmit_receive(chip, &reg, 1, &value, 1, 100) == ESP_OK; }
static void set(uint8_t reg, uint8_t bits) {
  uint8_t v;
  if (!read(reg, v) || (v & bits) == bits)
    return;
  const uint8_t d[] = {reg, (uint8_t)(v | bits)};
  i2c_master_transmit(chip, d, sizeof d, 100);
}

static void clear(uint8_t reg, uint8_t bits) {
  uint8_t v;
  if (!read(reg, v) || !(v & bits))
    return;
  const uint8_t d[] = {reg, (uint8_t)(v & ~bits)};
  i2c_master_transmit(chip, d, sizeof d, 100);
}

void begin() {
  if (!ON_BOARD)
    return;
  gpio_deep_sleep_hold_dis();
  for (const gpio_num_t key : PIN_KEYS) {
    rtc_gpio_hold_dis(key);
    rtc_gpio_deinit(key);
  }
  gpio_hold_dis(PIN_AMP);

  i2c_master_bus_config_t config = {};
  config.i2c_port = I2C_NUM_0;
  config.sda_io_num = PIN_SDA;
  config.scl_io_num = PIN_SCL;
  config.clk_source = I2C_CLK_SRC_DEFAULT;
  config.glitch_ignore_cnt = 7;
  config.flags.enable_internal_pullup = true;
  ESP_ERROR_CHECK(i2c_new_master_bus(&config, &bus));
  i2c_device_config_t device = {};
  device.device_address = 0x34;
  device.scl_speed_hz = 100000;
  if (i2c_master_bus_add_device(bus, &device, &chip) != ESP_OK)
    chip = nullptr;
  set(0x68, 1);  // look for a battery
  set(0x30, 1);  // measure it
  clear(0x30, 2);  // not its temperature: there is no sensor for it, and Waveshare warns that charging goes wrong then
  set(0x18, 8);  // and keep count of its charge
  update();
}

void update() {
  uint8_t status, charger, percent, high, low;
  if (!read(0x00, status) || !read(0x01, charger) || !read(0xA4, percent) || !read(0x34, high) || !read(0x35, low))
    return;
  const bool battery = status & 0x08;
  plugged = status & 0x20;
  isCharging = charger >> 5 == 1;
  charge = !battery ? -1 : percent > 100 ? 100 : percent;
  millivolts = battery ? (high & 0x3F) << 8 | low : 0;
}

int percent() { return charge; }
bool charging() { return isCharging; }
bool empty() { return millivolts > 2800 && millivolts < 3250 && !plugged; }
bool computer() { return ON_BOARD && usb_serial_jtag_is_connected(); }
i2c_master_bus_handle_t i2c() { return bus; }

static void quiet() {
  esp_task_wdt_delete(nullptr);  // it may wait for a key to be let go of from here on
  input::stop();
  touch::sleep();
  sound::sleep();
  screen::sleep();
}

void sleep(int64_t wakeInMs) {
  if (ON_BOARD) {
    quiet();
    waitForKeysUp();
    vTaskDelay(pdMS_TO_TICKS(50));
    gpio_set_level(PIN_AMP, 0);
    gpio_hold_en(PIN_AMP);
  }
  rest(wakeInMs);
}

void off() {
  if (ON_BOARD) {
    quiet();
    waitForKeysUp();  // PWR held would switch it on again
    vTaskDelay(pdMS_TO_TICKS(100));
    set(0x10, 1);
    vTaskDelay(pdMS_TO_TICKS(500));  // still here: something else keeps it on, so it sleeps instead
  }
  sleep(-1);
}

}  // namespace power
