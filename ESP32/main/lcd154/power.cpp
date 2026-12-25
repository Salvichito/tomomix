// The battery, the power switch and sleeping.
#include "driver/rtc_io.h"
#include "driver/usb_serial_jtag.h"
#include "esp_adc/adc_cali.h"
#include "esp_adc/adc_cali_scheme.h"
#include "esp_adc/adc_oneshot.h"
#include "esp_check.h"
#include "esp_task_wdt.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "hardware.h"

namespace power {

static adc_oneshot_unit_handle_t adc;
static adc_cali_handle_t calibration;
static i2c_master_bus_handle_t bus;
static int millivolts = 0;

void begin() {
  if (!ON_BOARD)
    return;
  gpio_set_level(PIN_POWER, 1);  // high before the hold from its sleep lets go, so there is no gap
  gpio_set_direction(PIN_POWER, GPIO_MODE_OUTPUT);
  gpio_deep_sleep_hold_dis();
  rtc_gpio_hold_dis(PIN_POWER);
  rtc_gpio_deinit(PIN_POWER);
  gpio_set_level(PIN_POWER, 1);
  gpio_set_direction(PIN_POWER, GPIO_MODE_OUTPUT);
  gpio_hold_en(PIN_POWER);  // and it stays on through a restart
  for (const gpio_num_t key : PIN_KEYS) {
    rtc_gpio_hold_dis(key);
    rtc_gpio_deinit(key);
  }
  gpio_hold_dis(PIN_AMP);
  gpio_hold_dis(PIN_BACKLIGHT);
  gpio_set_direction(PIN_CHARGING, GPIO_MODE_INPUT);
  gpio_pullup_en(PIN_CHARGING);

  i2c_master_bus_config_t config = {};
  config.i2c_port = I2C_NUM_0;
  config.sda_io_num = PIN_SDA;
  config.scl_io_num = PIN_SCL;
  config.clk_source = I2C_CLK_SRC_DEFAULT;
  config.glitch_ignore_cnt = 7;
  config.flags.enable_internal_pullup = true;
  ESP_ERROR_CHECK(i2c_new_master_bus(&config, &bus));

  adc_oneshot_unit_init_cfg_t unit = {};
  unit.unit_id = ADC_UNIT_1;
  adc_oneshot_chan_cfg_t channel = {.atten = ADC_ATTEN_DB_12, .bitwidth = ADC_BITWIDTH_DEFAULT};
  adc_cali_curve_fitting_config_t curve = {};
  curve.unit_id = ADC_UNIT_1;
  curve.chan = ADC_CHANNEL_0;
  curve.atten = ADC_ATTEN_DB_12;
  curve.bitwidth = ADC_BITWIDTH_DEFAULT;
  if (adc_oneshot_new_unit(&unit, &adc) != ESP_OK || adc_oneshot_config_channel(adc, ADC_CHANNEL_0, &channel) != ESP_OK ||
      adc_cali_create_scheme_curve_fitting(&curve, &calibration) != ESP_OK)
    adc = nullptr;
  update();
}

void update() {
  if (!adc)
    return;
  int sum = 0, count = 0;
  for (int i = 0; i < 8; i++) {
    int raw, mv;
    if (adc_oneshot_read(adc, ADC_CHANNEL_0, &raw) == ESP_OK && adc_cali_raw_to_voltage(calibration, raw, &mv) == ESP_OK)
      sum += mv * 3, count++;  // the board measures a third of it
  }
  if (!count)
    return;
  const int now = sum / count;
  millivolts = millivolts ? (millivolts * 3 + now) / 4 : now;
}

int percent() {
  static const int steps[] = {3300, 3550, 3650, 3700, 3740, 3780, 3830, 3890, 3960, 4050, 4150};
  if (millivolts < 2800)
    return -1;
  if (millivolts <= steps[0])
    return 0;
  for (int i = 1; i <= 10; i++)
    if (millivolts < steps[i])
      return (i - 1) * 10 + (millivolts - steps[i - 1]) * 10 / (steps[i] - steps[i - 1]);
  return 100;
}

bool charging() { return ON_BOARD && gpio_get_level(PIN_CHARGING) == 0; }
bool empty() { return millivolts > 2800 && millivolts < 3250 && !charging(); }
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
    gpio_hold_en(PIN_POWER);  // it must stay on
    gpio_set_level(PIN_AMP, 0);
    gpio_hold_en(PIN_AMP);
    gpio_reset_pin(PIN_BACKLIGHT);
    gpio_set_direction(PIN_BACKLIGHT, GPIO_MODE_OUTPUT);
    gpio_set_level(PIN_BACKLIGHT, 0);
    gpio_hold_en(PIN_BACKLIGHT);
  }
  rest(wakeInMs);
}

void off() {
  if (ON_BOARD) {
    quiet();
    waitForKeysUp();  // PWR held would keep it on
    vTaskDelay(pdMS_TO_TICKS(100));
    gpio_hold_dis(PIN_POWER);
    gpio_set_level(PIN_POWER, 0);
    vTaskDelay(pdMS_TO_TICKS(500));
    gpio_set_level(PIN_POWER, 1);  // still here: the cable feeds it, so it sleeps instead
  }
  sleep(-1);
}

}  // namespace power
