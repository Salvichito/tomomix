// The CST9220 touch panel.
#include <algorithm>
#include <atomic>

#include "esp_attr.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "hardware.h"

namespace touch {

constexpr uint8_t CHIP = 0x5A;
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
  if (!wire::write(CHIP, report, sizeof report))
    return false;
  vTaskDelay(pdMS_TO_TICKS(2));
  return wire::read(CHIP, answer, size) && wire::write(CHIP, seen, sizeof seen);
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

// Asks the chip 25 times a second, and 50 times while there is a finger. Its pin says when one arrives, so it is asked
// then too. Left alone the chip dozes off and doesn't answer: that is no finger, and only after a long silence, or when
// it holds the wires down, it is started again.
static void read(void *) {
  constexpr const char *TAG = "touch";
  int64_t answered = 0;  // when it last did
  bool ever = false;
  reset();
  answered = esp_timer_get_time();
  for (;;) {
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(place ? 20 : 40));
    uint8_t d[15] = {};
    xSemaphoreTake(asking, portMAX_DELAY);
    const bool ok = ask(d, sizeof d);
    place = ok ? where(d) : 0;
    const int64_t now = esp_timer_get_time();
    if (ok) {
      answered = now;
      if (!ever)
        ESP_LOGI(TAG, "The panel answers");
      ever = true;
    } else if (now - answered > (wire::stuck() ? 500000 : 10000000)) {
      ESP_LOGW(TAG, "No answer for %d s, starting it again", (int)((now - answered) / 1000000));
      reset();
      answered = esp_timer_get_time();
    }
    xSemaphoreGive(asking);
    vTaskDelay(pdMS_TO_TICKS(10));  // however often its pin calls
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
  asking = xSemaphoreCreateMutex();
  if (xTaskCreatePinnedToCore(read, "touch", 4096, nullptr, 5, &reader, 0) != pdPASS) {
    reader = nullptr;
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
  if (!reader)
    return;
  gpio_isr_handler_remove(PIN_TOUCHED);
  gpio_set_intr_type(PIN_TOUCHED, GPIO_INTR_DISABLE);
  xSemaphoreTake(asking, pdMS_TO_TICKS(400));  // and never given back: no more questions
  for (int i = 0; i < 2; i++) wire::write(CHIP, listen, sizeof listen);
  wire::write(CHIP, commands, sizeof commands);
  vTaskDelay(pdMS_TO_TICKS(10));
  wire::write(CHIP, sleep, sizeof sleep);
  gpio_hold_en(PIN_TOUCH_RESET);
}

}  // namespace touch
