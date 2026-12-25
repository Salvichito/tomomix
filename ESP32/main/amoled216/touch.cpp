// The CST9220 touch panel.
#include <algorithm>

#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "hardware.h"

namespace touch {

static i2c_master_dev_handle_t chip;

void begin() {
  gpio_hold_dis(PIN_TOUCH_RESET);
  gpio_set_direction(PIN_TOUCH_RESET, GPIO_MODE_OUTPUT);
  gpio_set_level(PIN_TOUCH_RESET, 0);
  vTaskDelay(pdMS_TO_TICKS(10));
  gpio_set_level(PIN_TOUCH_RESET, 1);  // it answers about 150 ms from now; until then there is just no finger
  i2c_device_config_t device = {};
  device.device_address = 0x5A;
  device.scl_speed_hz = 400000;
  if (i2c_master_bus_add_device(power::i2c(), &device, &chip) != ESP_OK)
    chip = nullptr;
}

bool finger(int16_t &x, int16_t &y) {
  static const uint8_t report[] = {0xD0, 0x00}, seen[] = {0xD0, 0x00, 0xAB};
  uint8_t d[15];
  if (!chip || i2c_master_transmit_receive(chip, report, sizeof report, d, sizeof d, 20) != ESP_OK || i2c_master_transmit(chip, seen, sizeof seen, 20) != ESP_OK)
    return false;
  if (d[6] != 0xAB || (d[5] & 0x7F) == 0 || (d[0] & 15) != 6)
    return false;
  const float across = (float)(d[1] << 4 | d[3] >> 4), along = (float)(d[2] << 4 | (d[3] & 15));
  // Its axes are the screen's, swapped. The numbers are Tamacube's, measured on a board: towards the
  // edges it sees a finger a little further out than it is.
  x = (int16_t)std::clamp((0.894f * along - 0.016f * across + 22.8f) / 2, 0.f, 239.f);
  y = (int16_t)std::clamp((480 - 0.987f * across - 0.021f * along) / 2, 0.f, 239.f);
  return true;
}

void sleep() {
  static const uint8_t listen[] = {0xD1, 0x1E}, commands[] = {0xD1, 0x01}, sleep[] = {0xD1, 0x05};
  if (!chip)
    return;
  for (int i = 0; i < 2; i++) i2c_master_transmit(chip, listen, sizeof listen, 20);
  i2c_master_transmit(chip, commands, sizeof commands, 20);
  vTaskDelay(pdMS_TO_TICKS(10));
  i2c_master_transmit(chip, sleep, sizeof sleep, 20);
  gpio_hold_en(PIN_TOUCH_RESET);
}

}  // namespace touch
