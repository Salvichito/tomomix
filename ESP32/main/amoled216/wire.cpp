// The two wires to the touch panel, the power chip and the sound chip (I2C), moved by hand.
//
// Not with ESP-IDF's driver: after a missing answer that waits until the wires are free, however long it takes, and this
// board's touch panel often doesn't answer. The game stood still meanwhile, and after 5 seconds the board started again.
// Here nothing waits for more than a few thousandths of a second.
#include "driver/gpio.h"
#include "esp_rom_sys.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "hardware.h"

namespace wire {

constexpr int64_t PATIENCE = 2000;  // µs that a chip may hold the clock down in one message, all together
static SemaphoreHandle_t mine;
static int64_t held;  // of those, how many so far

static void pause() { esp_rom_delay_us(1); }
static void data(int level) { gpio_set_level(PIN_SDA, level); }

static bool clockUp() {
  gpio_set_level(PIN_SCL, 1);
  if (gpio_get_level(PIN_SCL))
    return true;
  const int64_t from = esp_timer_get_time();
  while (!gpio_get_level(PIN_SCL))
    if (held + esp_timer_get_time() - from > PATIENCE)
      return false;
  held += esp_timer_get_time() - from;
  return true;
}

// One bit: puts it on the wire (1 lets go of it) and returns what is there.
static bool bit(int out, int &in) {
  data(out);
  pause();
  if (!clockUp())
    return false;
  pause();
  in = gpio_get_level(PIN_SDA);
  gpio_set_level(PIN_SCL, 0);
  return true;
}

static bool start() {
  data(1);
  pause();
  if (!clockUp())
    return false;
  pause();
  if (!gpio_get_level(PIN_SDA))
    return false;
  data(0);
  pause();
  gpio_set_level(PIN_SCL, 0);
  return true;
}

static bool stop() {
  data(0);
  pause();
  const bool up = clockUp();
  pause();
  data(1);
  pause();
  return up;
}

static bool put(uint8_t value) {
  int in = 1;
  for (int i = 7; i >= 0; i--)
    if (!bit(value >> i & 1, in))
      return false;
  return bit(1, in) && !in;  // the chip pulls it down: got it
}

static bool get(uint8_t &value, bool last) {
  int in = 1, all = 0;
  for (int i = 0; i < 8; i++) {
    if (!bit(1, in))
      return false;
    all = all << 1 | in;
  }
  value = (uint8_t)all;
  return bit(last, in);
}

bool stuck() { return !gpio_get_level(PIN_SDA) || !gpio_get_level(PIN_SCL); }

// A chip that was cut off in the middle of an answer may still hold the data wire: it lets go after a few clocks.
static bool freeWires() {
  int in;
  data(1);
  gpio_set_level(PIN_SCL, 1);
  pause();
  for (int i = 0; i < 9 && !gpio_get_level(PIN_SDA); i++) {
    gpio_set_level(PIN_SCL, 0);
    if (!bit(1, in))
      return false;
  }
  return stop() && !stuck();
}

static bool take() {
  if (!mine || xSemaphoreTake(mine, pdMS_TO_TICKS(50)) != pdTRUE)
    return false;
  held = 0;
  if (!stuck() || freeWires())
    return true;
  xSemaphoreGive(mine);
  return false;
}

static bool give(bool ok) {
  ok = stop() && ok;
  xSemaphoreGive(mine);
  return ok;
}

void begin() {
  gpio_set_level(PIN_SDA, 1);
  gpio_set_level(PIN_SCL, 1);
  gpio_config_t pins = {};
  pins.pin_bit_mask = 1ULL << PIN_SDA | 1ULL << PIN_SCL;
  pins.mode = GPIO_MODE_INPUT_OUTPUT_OD;
  pins.pull_up_en = GPIO_PULLUP_ENABLE;
  gpio_config(&pins);
  mine = xSemaphoreCreateMutex();
}

bool write(uint8_t address, const uint8_t *values, size_t size) {
  if (!take())
    return false;
  bool ok = start() && put((uint8_t)(address << 1));
  for (size_t i = 0; ok && i < size; i++) ok = put(values[i]);
  return give(ok);
}

bool read(uint8_t address, uint8_t *values, size_t size) {
  if (!take())
    return false;
  bool ok = start() && put((uint8_t)(address << 1 | 1));
  for (size_t i = 0; ok && i < size; i++) ok = get(values[i], i + 1 == size);
  return give(ok);
}

bool ask(uint8_t address, uint8_t reg, uint8_t &value) {
  if (!take())
    return false;
  return give(start() && put((uint8_t)(address << 1)) && put(reg) && start() && put((uint8_t)(address << 1 | 1)) && get(value, true));
}

}  // namespace wire
