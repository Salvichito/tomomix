// The CO5300 AMOLED panel: 480 x 480 over quad SPI. A picture that big doesn't fit in the fast
// memory, so it is drawn in bands, by both of the chip's cores at once, and only what changed is sent.
#include <string.h>

#include <algorithm>
#include <atomic>

#include "driver/spi_master.h"
#include "esp_attr.h"
#include "esp_check.h"
#include "esp_lcd_panel_io.h"
#include "esp_system.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "gfx.h"
#include "hardware.h"

namespace screen {

constexpr int WIDTH = gfx::PIXELS, ROWS = 32, BANDS = WIDTH / ROWS, PARTS = 8, PART = WIDTH / PARTS;
static_assert(WIDTH == 480 && WIDTH % ROWS == 0 && ROWS % 2 == 0 && PART % 2 == 0);  // the panel only takes even places and sizes

// Each painter has two bands: one being drawn while the other is on its way to the panel.
struct Painter {
  uint16_t (*bands)[WIDTH * ROWS];
  SemaphoreHandle_t free[2];
  int next = 0;
};
static DMA_ATTR uint16_t memory[4][WIDTH * ROWS];
static Painter painters[2];
static uint32_t sent[BANDS][PARTS];
static std::atomic<int> nextBand;
static void (*paintAll)();
static SemaphoreHandle_t sending, helperDone;
static QueueHandle_t outbox;
static TaskHandle_t helper;
static esp_lcd_panel_io_handle_t io;
static int turned = -1, level = 0;

// The bands on their way, in order: the panel's driver only says that one more has left.
static SemaphoreHandle_t leaving[8];
static volatile uint32_t left = 0, queued = 0;
static bool IRAM_ATTR gone(esp_lcd_panel_io_handle_t, esp_lcd_panel_io_event_data_t *, void *) {
  BaseType_t woken = pdFALSE;
  const uint32_t n = left;
  left = n + 1;
  xSemaphoreGiveFromISR(leaving[n % 8], &woken);
  return woken == pdTRUE;
}

static void command(uint8_t c, std::initializer_list<uint8_t> values = {}) {
  esp_lcd_panel_io_tx_param(io, 0x02 << 24 | c << 8, values.size() ? values.begin() : nullptr, values.size());
}

// Nothing here takes long. When it does the picture would stand still for good: then the board starts again, and the diary says why.
static void take(SemaphoreHandle_t s, const char *what) {
  if (xSemaphoreTake(s, pdMS_TO_TICKS(1500)) == pdTRUE)
    return;
  diary::note("screen stuck: %s", what);
  esp_restart();
}

struct Parcel {
  uint16_t *band;
  SemaphoreHandle_t free;
  uint16_t index, x0, x1;
};

// Sends the bands to the panel. Only core 0 may talk to it, the core that its interrupts come to: ESP-IDF's lock for the
// wires (spi_bus_lock.c, 5.5.1) forgets a task that asks for them on one core just while the interrupt of the last band
// ends on the other one, and that task then waits forever. On the same core the two can't happen at once.
static void mail(void *) {
  Parcel p;
  for (;;) {
    xQueueReceive(outbox, &p, portMAX_DELAY);
    const int x0 = p.x0, x1 = p.x1, y0 = p.index * ROWS, y1 = y0 + ROWS;
    take(sending, "wires");
    command(0x2A, {(uint8_t)(x0 >> 8), (uint8_t)x0, (uint8_t)((x1 - 1) >> 8), (uint8_t)(x1 - 1)});
    command(0x2B, {(uint8_t)(y0 >> 8), (uint8_t)y0, (uint8_t)((y1 - 1) >> 8), (uint8_t)(y1 - 1)});
    leaving[queued % 8] = p.free;
    if (esp_lcd_panel_io_tx_color(io, 0x32 << 24 | 0x2C << 8, p.band, (size_t)(x1 - x0) * ROWS * 2) == ESP_OK) {
      queued = queued + 1;
    } else {
      memset(sent[p.index], 0, sizeof sent[p.index]);
      xSemaphoreGive(p.free);
    }
    xSemaphoreGive(sending);
  }
}

static void send(uint16_t *band, SemaphoreHandle_t free, int index, int from, int to) {
  const int x0 = from * PART, x1 = to * PART;
  uint16_t *out = band;
  for (int y = 0; y < ROWS; y++)  // the part that changed, packed together, high bytes first
    for (const uint16_t *p = band + y * WIDTH + x0, *end = p + (x1 - x0); p < end; p++) *out++ = __builtin_bswap16(*p);
  const Parcel p = {band, free, (uint16_t)index, (uint16_t)x0, (uint16_t)x1};
  xQueueSend(outbox, &p, portMAX_DELAY);  // it has a place for each of the four bands
}

static void paintBands(Painter &p) {
  for (int i; (i = nextBand++) < BANDS;) {
    uint16_t *band = p.bands[p.next];
    take(p.free[p.next], "a band");
    gfx::target(band, i * ROWS, (i + 1) * ROWS);
    paintAll();
    int from = PARTS, to = 0;
    for (int part = 0; part < PARTS; part++) {
      uint32_t sum = 2166136261u;
      for (int y = 0; y < ROWS; y++)
        for (const uint32_t *w = (const uint32_t *)(band + y * WIDTH + part * PART), *end = w + PART / 2; w < end; w++) sum = (sum ^ *w) * 16777619u;
      sum |= 1;
      if (sum != sent[i][part]) {
        sent[i][part] = sum;
        from = std::min(from, part);
        to = part + 1;
      }
    }
    if (from < to && ON_BOARD) {
      send(band, p.free[p.next], i, from, to);
      p.next ^= 1;
    } else {
      xSemaphoreGive(p.free[p.next]);
    }
  }
}

static void help(void *) {
  for (;;) {
    ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    paintBands(painters[1]);
    xSemaphoreGive(helperDone);
  }
}

void begin() {
  for (int i = 0; i < 2; i++) {
    painters[i].bands = memory + i * 2;
    for (SemaphoreHandle_t &s : painters[i].free) {
      s = xSemaphoreCreateBinary();
      xSemaphoreGive(s);
    }
  }
  sending = xSemaphoreCreateMutex();
  outbox = xQueueCreate(4, sizeof(Parcel));
  helperDone = xSemaphoreCreateBinary();
  xTaskCreatePinnedToCore(help, "painter", 12288, nullptr, 1, &helper, 1);
  if (!ON_BOARD)
    return;

  gpio_set_level(PIN_LCD_RESET, 1);
  gpio_config_t reset = {};  // not only gpio_set_direction: this pin starts as a debugger's
  reset.pin_bit_mask = 1ULL << PIN_LCD_RESET;
  reset.mode = GPIO_MODE_OUTPUT;
  gpio_config(&reset);
  gpio_hold_dis(PIN_LCD_RESET);
  vTaskDelay(pdMS_TO_TICKS(10));
  gpio_set_level(PIN_LCD_RESET, 0);
  vTaskDelay(pdMS_TO_TICKS(20));
  gpio_set_level(PIN_LCD_RESET, 1);
  vTaskDelay(pdMS_TO_TICKS(150));

  spi_bus_config_t bus = {};
  bus.sclk_io_num = PIN_LCD_CLOCK;
  bus.data0_io_num = PIN_LCD_DATA[0];
  bus.data1_io_num = PIN_LCD_DATA[1];
  bus.data2_io_num = PIN_LCD_DATA[2];
  bus.data3_io_num = PIN_LCD_DATA[3];
  bus.data4_io_num = bus.data5_io_num = bus.data6_io_num = bus.data7_io_num = -1;
  bus.max_transfer_sz = sizeof memory[0];
  ESP_ERROR_CHECK(spi_bus_initialize(SPI2_HOST, &bus, SPI_DMA_CH_AUTO));
  esp_lcd_panel_io_spi_config_t spi = {};
  spi.cs_gpio_num = PIN_LCD_CS;
  spi.dc_gpio_num = GPIO_NUM_NC;
  spi.spi_mode = 0;
  spi.pclk_hz = 40 * 1000 * 1000;
  spi.trans_queue_depth = 4;
  spi.on_color_trans_done = gone;
  spi.lcd_cmd_bits = 32;
  spi.lcd_param_bits = 8;
  spi.flags.quad_mode = true;
  ESP_ERROR_CHECK(esp_lcd_new_panel_io_spi((esp_lcd_spi_bus_handle_t)SPI2_HOST, &spi, &io));

  xTaskCreatePinnedToCore(mail, "mail", 4096, nullptr, 6, nullptr, 0);

  command(0x11);  // out of its sleep
  vTaskDelay(pdMS_TO_TICKS(120));
  command(0xFE, {0x20});  // Waveshare's own settings for this panel
  command(0x19, {0x10});
  command(0x1C, {0xA0});
  command(0xFE, {0x00});
  command(0xC4, {0x80});  // pixels over four wires
  command(0x3A, {0x55});  // 16 bits each
  command(0x53, {0x20});  // brightness by command, and dark until there is something to see
  command(0x51, {0x00});
  command(0x63, {0xFF});
  command(0x20);
}

// Until every band has reached the panel, so that a command doesn't come in between. Only while nobody paints.
static void settle() {
  for (const Painter &p : painters)
    for (const SemaphoreHandle_t s : p.free) take(s, "the last bands"), xSemaphoreGive(s);
}

// This and all below: from the main task, which runs on core 0 (see mail()).
void show(void (*paint)(), bool flipped) {
  if (turned != (int)flipped) {
    turned = flipped;
    if (ON_BOARD)
      settle(), command(0x36, {(uint8_t)(flipped ? 0xA0 : 0x60)});
    memset(sent, 0, sizeof sent);
  }
  gfx::newFrame();
  paintAll = paint;
  nextBand = 0;
  xTaskNotifyGive(helper);
  paintBands(painters[0]);
  take(helperDone, "the other painter");
}

void brightness(int to) {
  static const uint8_t steps[] = {0, 25, 65, 115, 180, 255};
  if (ON_BOARD) {
    settle();
    if (to && !level)
      command(0x29);  // on
    command(0x51, {steps[to]});
    if (!to && level)
      command(0x28);  // off: this kind of screen uses next to nothing then
  }
  level = to;
}

void sleep() {
  if (!ON_BOARD)
    return;
  brightness(0);
  command(0x28);
  command(0x10);
  vTaskDelay(pdMS_TO_TICKS(20));
  gpio_hold_en(PIN_LCD_RESET);
}

}  // namespace screen
