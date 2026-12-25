// The beeps of the app's TomoBeeper.kt: short square-wave tunes, through the ES8311 sound chip.
#include <atomic>

#include "driver/i2s_std.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "hardware.h"

namespace sound {

struct Note { uint16_t hz, ms; };  // 0 hz: silence. The last one of a tune lasts 0
static const Note tunes[][14] = {
    /* click     */ {{2093, 40}},
    /* call      */ {{1397, 120}, {0, 60}, {1175, 120}, {0, 60}, {1397, 120}},
    /* left      */ {{784, 300}},
    /* right     */ {{1175, 300}},
    /* fanfare   */ {{1047, 100}, {1319, 100}, {1568, 100}, {2093, 200}},
    /* happy     */ {{1568, 80}, {0, 30}, {1976, 80}, {0, 30}, {2349, 80}, {0, 30}, {3136, 200}},
    /* sad       */ {{784, 160}, {0, 40}, {698, 160}, {0, 40}, {622, 160}, {0, 40}, {523, 400}},
    /* scary     */ {{247, 160}, {0, 50}, {233, 160}, {0, 50}, {220, 70}, {208, 70}, {220, 70}, {208, 70}, {196, 300}},
    /* magic     */ {{1047, 45}, {1319, 45}, {1568, 45}, {2093, 45}, {2637, 45}, {3136, 45}, {2637, 45}, {3136, 45}, {4186, 80}, {3136, 60}, {4186, 160}},
    /* toot      */ {{131, 50}, {117, 50}, {139, 50}, {110, 50}, {123, 50}, {98, 50}, {110, 50}, {87, 120}},
    /* farewell  */ {{587, 240}, {0, 60}, {523, 240}, {0, 60}, {466, 240}, {0, 60}, {392, 600}},
    /* gameStart */ {{1047, 90}, {1319, 90}, {1568, 90}, {1319, 90}, {2093, 120}, {0, 50}, {1568, 90}, {2093, 250}},
    /* okay      */ {{1319, 100}, {0, 40}, {1568, 200}},
    /* birth     */ {{1047, 80}, {1319, 80}, {1568, 80}, {2093, 160}, {0, 50}, {1568, 80}, {2093, 80}, {2637, 80}, {3136, 300}, {0, 50}, {2637, 80}, {3136, 220}},
};
struct Order { uint8_t tune, volume; };

constexpr int RATE = 48000, CHUNK = 240;
static QueueHandle_t orders;
static i2s_chan_handle_t channel;
static i2c_master_dev_handle_t codec;
static std::atomic<bool> playing{false};

static bool write(uint8_t reg, uint8_t value) {
  const uint8_t d[] = {reg, value};
  return i2c_master_transmit(codec, d, sizeof d, 100) == ESP_OK;
}
static bool change(uint8_t reg, uint8_t keep, uint8_t bits) {
  uint8_t v = 0;
  return i2c_master_transmit_receive(codec, &reg, 1, &v, 1, 100) == ESP_OK && write(reg, (uint8_t)((v & keep) | bits));
}

// The same steps as Espressif's ES8311 driver, for 48 kHz from a 12.288 MHz clock.
static bool wakeCodec() {
  bool ok = write(0x00, 0x1F) && write(0x00, 0x00) && write(0x00, 0x80) && write(0x01, 0x3F) && change(0x06, 0xDF, 0);
  ok = ok && change(0x02, 0x07, 0) && write(0x03, 0x10) && write(0x04, 0x10) && write(0x05, 0x00) && change(0x06, 0xE0, 3) && change(0x07, 0xC0, 0) && write(0x08, 0xFF);
  ok = ok && change(0x00, 0xBF, 0) && write(0x09, 0x0C) && write(0x0A, 0x0C);
  ok = ok && write(0x0D, 0x01) && write(0x0E, 0x02) && write(0x12, 0x00) && write(0x13, 0x10) && write(0x1C, 0x6A) && write(0x37, 0x08);
  return ok && write(0x32, 0x98);
}

static void player(void *) {
  static int16_t out[CHUNK * 2];
  static const int16_t loudness[] = {0, 1500, 3000, 6000, 11000, 20000};
  Order order;
  bool ampOn = false;
  size_t n;
  for (;;) {
    if (!xQueueReceive(orders, &order, ampOn ? pdMS_TO_TICKS(1500) : portMAX_DELAY)) {
      gpio_set_level(PIN_AMP, 0);  // quiet for a while: no hiss, no power
      ampOn = false;
      continue;
    }
  again:
    playing = true;
    if (!ampOn) {
      gpio_set_level(PIN_AMP, 1);
      ampOn = true;
      vTaskDelay(pdMS_TO_TICKS(30));
    }
    uint32_t phase = 0;
    const int16_t loud = loudness[order.volume > 5 ? 5 : order.volume];
    for (const Note *note = tunes[order.tune]; note->ms; note++) {
      const uint32_t step = (uint32_t)(((uint64_t)note->hz << 32) / RATE);  // a full turn is 2^32
      for (int left = note->ms * RATE / 1000; left > 0; left -= CHUNK) {
        const int count = left < CHUNK ? left : CHUNK;
        for (int i = 0; i < count; i++) {
          out[i * 2] = out[i * 2 + 1] = !note->hz ? 0 : phase < 0x80000000u ? loud : (int16_t)-loud;
          phase += step;
        }
        i2s_channel_write(channel, out, (size_t)count * 4, &n, 200);
        if (xQueueReceive(orders, &order, 0))
          goto again;
      }
    }
    vTaskDelay(pdMS_TO_TICKS(40));  // what is still on its way out
    playing = uxQueueMessagesWaiting(orders) > 0;
  }
}

// The microphone chip (ES7210, 0x40, same bus) is left alone. It keeps its state while the ESP32 sleeps or restarts, and
// with it switched off the 1.54" didn't wake up any more, until its battery was unplugged.
void begin() {
  if (!ON_BOARD)
    return;
  gpio_set_direction(PIN_AMP, GPIO_MODE_OUTPUT);
  gpio_set_level(PIN_AMP, 0);
  i2s_chan_config_t config = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
  config.auto_clear = true;
  i2s_std_config_t std = {
      .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(RATE),
      .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO),
      .gpio_cfg = {.mclk = PIN_I2S_MCLK, .bclk = PIN_I2S_BCLK, .ws = PIN_I2S_WS, .dout = PIN_I2S_OUT, .din = I2S_GPIO_UNUSED, .invert_flags = {}},
  };
  if (i2s_new_channel(&config, &channel, nullptr) != ESP_OK || i2s_channel_init_std_mode(channel, &std) != ESP_OK || i2s_channel_enable(channel) != ESP_OK)
    return;
  i2c_device_config_t device = {};
  device.device_address = 0x18;
  device.scl_speed_hz = 400000;
  if (i2c_master_bus_add_device(power::i2c(), &device, &codec) != ESP_OK || !wakeCodec())
    return;  // silent, but it plays on
  orders = xQueueCreate(1, sizeof(Order));
  xTaskCreatePinnedToCore(player, "sound", 4096, nullptr, 8, nullptr, 0);
}

void play(Sound s, int volume) {
  const Order order = {(uint8_t)s, (uint8_t)volume};
  if (!orders || volume <= 0)
    return;
  playing = true;
  xQueueOverwrite(orders, &order);
}

bool busy() { return playing; }

void sleep() {
  if (!ON_BOARD)
    return;
  gpio_set_level(PIN_AMP, 0);
  if (codec) {  // its analog side off
    write(0x32, 0x00);
    write(0x0E, 0xFF);
    write(0x12, 0x02);
    write(0x0D, 0xFA);
  }
}

}  // namespace sound
