// The CST816 touch panel. Left alone for a few seconds it dozes off and doesn't answer, and ESP-IDF's I2C driver can
// wait forever after a missing answer. So it is only asked while its own pin says there is a finger.
#include "esp_attr.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "hardware.h"

namespace touch {

static i2c_master_dev_handle_t chip;
static volatile bool touched = false;

static void IRAM_ATTR onTouch(void *) { touched = true; }

void begin() {
  gpio_set_direction(PIN_TOUCH_RESET, GPIO_MODE_OUTPUT);
  gpio_set_level(PIN_TOUCH_RESET, 0);
  vTaskDelay(pdMS_TO_TICKS(10));
  gpio_set_level(PIN_TOUCH_RESET, 1);
  vTaskDelay(pdMS_TO_TICKS(60));
  i2c_device_config_t device = {};
  device.device_address = 0x15;
  device.scl_speed_hz = 400000;
  if (i2c_master_bus_add_device(power::i2c(), &device, &chip) == ESP_OK) {
    const uint8_t stayAwake[] = {0xFE, 0x01};
    i2c_master_transmit(chip, stayAwake, sizeof stayAwake, 20);
  }
  gpio_config_t pin = {};
  pin.pin_bit_mask = 1ULL << PIN_TOUCHED;
  pin.mode = GPIO_MODE_INPUT;
  pin.pull_up_en = GPIO_PULLUP_ENABLE;
  pin.intr_type = GPIO_INTR_NEGEDGE;
  gpio_config(&pin);
  gpio_install_isr_service(0);
  gpio_isr_handler_add(PIN_TOUCHED, onTouch, nullptr);
}

bool finger(int16_t &x, int16_t &y) {
  static int64_t until = 0;
  const int64_t now = esp_timer_get_time();
  if (touched || gpio_get_level(PIN_TOUCHED) == 0) {
    touched = false;
    until = now + 60000;  // it signals again and again while the finger is there
  }
  if (now >= until)
    return false;
  const uint8_t reg = 0x02;
  uint8_t d[5];
  if (!chip || i2c_master_transmit_receive(chip, &reg, 1, d, sizeof d, 20) != ESP_OK || d[0] == 0 || d[0] == 0xFF)
    return false;
  x = (int16_t)(239 - ((d[1] & 15) << 8 | d[2]));
  y = (int16_t)(239 - ((d[3] & 15) << 8 | d[4]));
  return x >= 0 && y >= 0;
}

void sleep() {
  const uint8_t sleep[] = {0xE5, 0x03};
  if (chip)
    i2c_master_transmit(chip, sleep, sizeof sleep, 20);
}

}  // namespace touch
