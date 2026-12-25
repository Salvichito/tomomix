// The three keys and the touch panel, looked at 100 times a second on their own.
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "hardware.h"

namespace input {

static QueueHandle_t events;
static volatile bool stopped = false;

static bool pressed(int key) { return gpio_get_level(PIN_KEYS[key]) == KEY_PRESSED[key]; }

bool anyKeyDown() {
  return pressed(0) || pressed(1) || pressed(2);
}

static void watch(void *) {
  bool down[3];
  int steady[3] = {};
  for (int i = 0; i < 3; i++) down[i] = pressed(i);  // still held from waking it up: not a press
  bool touching = true;
  int away = 0;
  TickType_t at = xTaskGetTickCount();
  for (int n = 0;; n++) {
    vTaskDelayUntil(&at, pdMS_TO_TICKS(10));
    for (int i = 0; i < 3; i++) {
      const bool now = pressed(i);
      steady[i] = now == down[i] ? 0 : steady[i] + 1;
      if (steady[i] < 2)
        continue;
      down[i] = now;
      steady[i] = 0;
      const Event e = {now ? Event::press : Event::release, (uint8_t)i, 0, 0};
      xQueueSend(events, &e, 0);
    }
    if (n % 2 || stopped)
      continue;
    int16_t x, y;
    if (!touch::finger(x, y)) {
      if (++away >= 2)
        touching = false;
      continue;
    }
    away = 0;
    if (!touching) {
      const Event e = {Event::tap, 0, x, y};
      xQueueSend(events, &e, 0);
    }
    touching = true;
  }
}

void stop() {
  stopped = true;
  vTaskDelay(pdMS_TO_TICKS(60));  // whatever it was asking the touch panel is over
}

void begin() {
  events = xQueueCreate(32, sizeof(Event));
  if (!ON_BOARD)
    return;
  gpio_config_t keys = {};
  for (const gpio_num_t key : PIN_KEYS) keys.pin_bit_mask |= 1ULL << key;
  keys.mode = GPIO_MODE_INPUT;
  keys.pull_up_en = GPIO_PULLUP_ENABLE;
  gpio_config(&keys);
  touch::begin();
  xTaskCreatePinnedToCore(watch, "input", 4096, nullptr, 10, nullptr, 0);
}

bool next(Event &e) {
  if (!ON_BOARD) {  // the emulator has nobody to press anything: B, once a second
    static int64_t last = 0;
    static bool down = false;
    if (esp_timer_get_time() - last < 500000)
      return false;
    last = esp_timer_get_time();
    down = !down;
    e = {down ? Event::press : Event::release, 1, 0, 0};
    return true;
  }
  return xQueueReceive(events, &e, 0) == pdTRUE;
}

}  // namespace input
