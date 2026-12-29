// Sleeping, and the guard that starts the board again if it ever gets stuck.
//
// It sleeps lightly and not deeply: from its deep sleep a real 1.54" board sometimes didn't come back, by key or by time,
// until its battery was unplugged. In a light sleep it wakes up for a moment twice a minute to tell the guard that all is well.
#include <stdio.h>
#include <string.h>

#include <algorithm>

#include "esp_attr.h"
#include "esp_private/esp_clk.h"
#include "esp_sleep.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "hal/rwdt_ll.h"
#include "hal/wdt_hal.h"
#include "hardware.h"
#include "soc/rtc.h"

namespace guard {

constexpr uint32_t SECONDS = 90;
static wdt_hal_context_t dog;

// The watchdog in the chip's always-on part. It counts on while the rest sleeps and doesn't need any program to run.
void begin() {
  const uint32_t second = rtc_clk_slow_freq_get_hz();
  wdt_hal_init(&dog, WDT_RWDT, 0, false);
  wdt_hal_write_protect_disable(&dog);
  rwdt_ll_set_pause_in_sleep_en(dog.rwdt_dev, false);
  wdt_hal_config_stage(&dog, WDT_STAGE0, SECONDS * second, WDT_STAGE_ACTION_RESET_SYSTEM);
  wdt_hal_config_stage(&dog, WDT_STAGE1, 10 * second, WDT_STAGE_ACTION_RESET_RTC);  // that wasn't enough: everything, the clock too
  wdt_hal_enable(&dog);
  wdt_hal_write_protect_enable(&dog);
}

// When a task is stuck for 5 seconds ESP-IDF calls this, just before it starts the board again.
constexpr uint32_t STUCK = 0x73747563;
static RTC_NOINIT_ATTR struct {
  uint32_t mark;
  char names[2][16];
} last;
extern "C" void esp_task_wdt_isr_user_handler() {
  for (int core = 0; core < 2; core++) strlcpy(last.names[core], pcTaskGetName(xTaskGetCurrentTaskHandleForCore(core)), sizeof last.names[core]);
  last.mark = STUCK;
}

const char *stuckIn() {
  static char both[36];
  if (last.mark != STUCK)
    return nullptr;
  last.mark = 0;
  snprintf(both, sizeof both, "%.15s, %.15s", last.names[0], last.names[1]);
  return both;
}

// Not while a computer is connected: the watchdog would go on counting while another installer writes to the board.
void feed() {
  const bool on = !power::computer();
  if (on && !wdt_hal_is_enabled(&dog)) {
    begin();  // all of it: ESP-IDF's sleep borrows this watchdog when it is off, with settings of its own
    return;
  }
  wdt_hal_write_protect_disable(&dog);
  on ? wdt_hal_feed(&dog) : wdt_hal_disable(&dog);
  wdt_hal_write_protect_enable(&dog);
}

}  // namespace guard

namespace power {

constexpr int64_t NAP = 30 * 1000000LL;
constexpr uint32_t TIME_CAME = 0x63616C6C;
static RTC_NOINIT_ATTR uint32_t wokeUp;

bool wokeByTime() {
  static const bool yes = wokeUp == TIME_CAME;
  wokeUp = 0;
  return yes;
}

// Really pressed, and not a flicker on a pin: down in most of 20 looks, over 40 ms.
static bool keyPressed() {
  int down = 0;
  for (int i = 0; i < 20; i++) {
    down += input::anyKeyDown();
    vTaskDelay(pdMS_TO_TICKS(2));
  }
  return down >= 12;
}

void waitForKeysUp() {
  while (input::anyKeyDown()) {
    guard::feed();
    vTaskDelay(pdMS_TO_TICKS(20));
  }
}

void rest(int64_t wakeInMs) {
  const int64_t end = wakeInMs < 0 ? INT64_MAX : esp_timer_get_time() + std::max<int64_t>(wakeInMs, 1000) * 1000;
  if (ON_BOARD) {
    for (int i = 0; i < 3; i++) gpio_wakeup_enable(PIN_KEYS[i], KEY_PRESSED[i] ? GPIO_INTR_HIGH_LEVEL : GPIO_INTR_LOW_LEVEL);
    esp_sleep_enable_gpio_wakeup();
    esp_sleep_enable_gpio_switch(false);  // every pin stays as it is, so the screen and touch chips aren't left floating
  }
  wokeUp = 0;
  for (;;) {
    guard::feed();
    const int64_t left = end - esp_timer_get_time();
    if (left <= 0) {
      wokeUp = TIME_CAME;
      diary::note("its time to call");
      break;
    }
    const int64_t nap = std::min(left, NAP);
    if (ON_BOARD) {
      esp_sleep_enable_timer_wakeup((uint64_t)std::max<int64_t>(nap, 10000));
      if (esp_light_sleep_start() != ESP_OK)
        vTaskDelay(pdMS_TO_TICKS(10));
      if (input::anyKeyDown()) {
        const int first = gpio_get_level(PIN_KEYS[0]) == KEY_PRESSED[0] ? 0 : gpio_get_level(PIN_KEYS[1]) == KEY_PRESSED[1] ? 1 : 2;
        const bool real = keyPressed();
        diary::note("%s %c, asleep", real ? "button" : "flicker on button", 'A' + first);
        if (real)
          break;
      }
    } else {
      vTaskDelay(pdMS_TO_TICKS(nap / 1000 + 1));
    }
  }
  if (ON_BOARD)
    waitForKeysUp();  // BOOT held during a restart can mean something else to the chip
  esp_restart();      // a fresh start takes less than a second
}

}  // namespace power
