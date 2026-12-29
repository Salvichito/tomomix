// The sound chip's messages, through ESP-IDF's I2C driver.
#include "hardware.h"

namespace wire {

static i2c_master_dev_handle_t chip(uint8_t address) {
  static i2c_master_dev_handle_t only;  // the touch panel has its own
  static uint8_t its = 0;
  if (only)
    return its == address ? only : nullptr;
  i2c_device_config_t device = {};
  device.device_address = its = address;
  device.scl_speed_hz = 400000;
  if (i2c_master_bus_add_device(power::i2c(), &device, &only) != ESP_OK)
    only = nullptr;
  return only;
}

bool write(uint8_t address, const uint8_t *values, size_t size) {
  const i2c_master_dev_handle_t to = chip(address);
  return to && i2c_master_transmit(to, values, size, 100) == ESP_OK;
}

bool ask(uint8_t address, uint8_t reg, uint8_t &value) {
  const i2c_master_dev_handle_t to = chip(address);
  return to && i2c_master_transmit_receive(to, &reg, 1, &value, 1, 100) == ESP_OK;
}

}  // namespace wire
