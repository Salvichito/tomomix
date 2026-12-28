// The CST9220 touch panel.
#include <algorithm>
#include <atomic>

#include "esp_attr.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "hardware.h"

namespace touch {

static i2c_master_dev_handle_t chip;
static TaskHandle_t reader;
static SemaphoreHandle_t asking;
static std::atomic<uint32_t> place{0};  // the finger on the screen: 1 << 31 | x << 16 | y, or 0

static void IRAM_ATTR signal(void *) {
  BaseType_t woken = pdFALSE;
  vTaskNotifyGiveFromISR(reader, &woken);
  portYIELD_FROM_ISR(woken);
}

static void reset() {
  gpio_set_level(PIN_TOUCH_RESET, 0);
  vTaskDelay(pdMS_TO_TICKS(10));
  gpio_set_level(PIN_TOUCH_RESET, 1);
  vTaskDelay(pdMS_TO_TICKS(200));
}

// The question and the answer are two messages with a pause between them, as in every driver for this chip.
static bool ask(uint8_t *answer, size_t size) {
  static const uint8_t report[] = {0xD0, 0x00}, seen[] = {0xD0, 0x00, 0xAB};
  if (i2c_master_transmit(chip, report, sizeof report, 20) != ESP_OK)
    return false;
  vTaskDelay(pdMS_TO_TICKS(2));
  return i2c_master_receive(chip, answer, size, 20) == ESP_OK && i2c_master_transmit(chip, seen, sizeof seen, 20) == ESP_OK;
}

static uint32_t where(const uint8_t *d) {
  if (d[0] == 0xAB || d[6] != 0xAB || (d[5] & 0x7F) == 0 || (d[0] & 15) != 6)
    return 0;
  const float across = (float)(d[1] << 4 | d[3] >> 4), along = (float)(d[2] << 4 | (d[3] & 15));
  // Its axes are the screen's, swapped. The numbers are Tamacube's, measured on a board: towards the
  // edges it sees a finger a little further out than it is.
  const float x = std::clamp((0.894f * along - 0.016f * across + 22.8f) / 2, 0.f, 239.f);
  const float y = std::clamp((480 - 0.987f * across - 0.021f * along) / 2, 0.f, 239.f);
  return 1u << 31 | (uint32_t)x << 16 | (uint32_t)y;
}

// Asks the chip on its own and never ahead of the game: a question without an answer can take long.
static void read(void *) {
  constexpr const char *TAG = "touch";
  int silent = 0;  // questions without an answer, in a row
  bool answered = false;
  reset();
  for (;;) {
    // 50 times a second while it answers, else less and less often. Its pin says when there is a finger, so it is asked then too.
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(silent ? std::min(20 << std::min(silent, 8), 5000) : 20));
    uint8_t d[15] = {};
    xSemaphoreTake(asking, portMAX_DELAY);
    const bool ok = ask(d, sizeof d);
    xSemaphoreGive(asking);
    if (ok) {
      const uint32_t now = where(d), before = place.exchange(now);
      if (!answered)
        ESP_LOGI(TAG, "The panel answers");
      answered = true;
      silent = 0;
      if (now && !before)
        ESP_LOGI(TAG, "Finger at %d,%d", (int)(now >> 16 & 0x7FFF), (int)(now & 0xFFFF));
    } else {
      place = 0;
      if (++silent % 3 == 0) {
        ESP_LOGW(TAG, "No answer %d times (pin %d), starting it again", silent, gpio_get_level(PIN_TOUCHED));
        xSemaphoreTake(asking, portMAX_DELAY);
        reset();
        xSemaphoreGive(asking);
      }
    }
    vTaskDelay(pdMS_TO_TICKS(silent > 10 ? 1000 : silent ? 50 : 10));  // however often its pin calls
  }
}

void begin() {
  // gpio_config and not only gpio_set_direction: this pin starts as a debugger's, and the chip was never reset
  gpio_set_level(PIN_TOUCH_RESET, 1);
  gpio_config_t out = {};
  out.pin_bit_mask = 1ULL << PIN_TOUCH_RESET;
  out.mode = GPIO_MODE_OUTPUT;
  gpio_config(&out);
  gpio_hold_dis(PIN_TOUCH_RESET);
  gpio_config_t in = {};
  in.pin_bit_mask = 1ULL << PIN_TOUCHED;
  in.mode = GPIO_MODE_INPUT;
  in.pull_up_en = GPIO_PULLUP_ENABLE;
  in.intr_type = GPIO_INTR_NEGEDGE;
  i2c_device_config_t device = {};
  device.device_address = 0x5A;
  device.scl_speed_hz = 400000;
  esp_log_level_set("i2c.master", ESP_LOG_NONE);  // three lines for every question without an answer; read() says it once
  asking = xSemaphoreCreateMutex();
  if (i2c_master_bus_add_device(power::i2c(), &device, &chip) != ESP_OK || xTaskCreatePinnedToCore(read, "touch", 4096, nullptr, 1, &reader, 0) != pdPASS) {
    chip = nullptr;
    return;
  }
  gpio_config(&in);
  if (gpio_install_isr_service(0) == ESP_OK)
    gpio_isr_handler_add(PIN_TOUCHED, signal, nullptr);
}

bool finger(int16_t &x, int16_t &y) {
  const uint32_t at = place;
  x = (int16_t)(at >> 16 & 0x7FFF);
  y = (int16_t)(at & 0xFFFF);
  return at != 0;
}

void sleep() {
  static const uint8_t listen[] = {0xD1, 0x1E}, commands[] = {0xD1, 0x01}, sleep[] = {0xD1, 0x05};
  if (!chip)
    return;
  gpio_isr_handler_remove(PIN_TOUCHED);
  gpio_set_intr_type(PIN_TOUCHED, GPIO_INTR_DISABLE);
  xSemaphoreTake(asking, portMAX_DELAY);  // and never given back: no more questions
  for (int i = 0; i < 2; i++) i2c_master_transmit(chip, listen, sizeof listen, 20);
  i2c_master_transmit(chip, commands, sizeof commands, 20);
  vTaskDelay(pdMS_TO_TICKS(10));
  i2c_master_transmit(chip, sleep, sizeof sleep, 20);
  gpio_hold_en(PIN_TOUCH_RESET);
}

}  // namespace touch
