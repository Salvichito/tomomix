// The ST7789 panel: 240 x 240 over SPI, sent in strips, only the ones that changed.
#include <string.h>

#include "driver/ledc.h"
#include "driver/spi_master.h"
#include "esp_attr.h"
#include "esp_check.h"
#include "esp_heap_caps.h"
#include "esp_lcd_panel_io.h"
#include "esp_lcd_panel_ops.h"
#include "esp_lcd_panel_vendor.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "gfx.h"
#include "hardware.h"

namespace screen {

constexpr int SIDE = gfx::SIDE, ROWS = 20, STRIPS = SIDE / ROWS;
static DMA_ATTR uint16_t strip[2][SIDE * ROWS];
static uint16_t *frame;
static uint32_t sent[STRIPS];
static int turned = -1;
static esp_lcd_panel_io_handle_t io;
static esp_lcd_panel_handle_t panel;
static SemaphoreHandle_t freeStrips;

static bool IRAM_ATTR done(esp_lcd_panel_io_handle_t, esp_lcd_panel_io_event_data_t *, void *) {
  BaseType_t woken = pdFALSE;
  xSemaphoreGiveFromISR(freeStrips, &woken);
  return woken == pdTRUE;
}

void begin() {
  frame = (uint16_t *)heap_caps_calloc(SIDE * SIDE, 2, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  gfx::target(frame);
  if (!ON_BOARD)
    return;
  // Dark until there is something to see.
  ledc_timer_config_t timer = {};
  timer.speed_mode = LEDC_LOW_SPEED_MODE;
  timer.duty_resolution = LEDC_TIMER_10_BIT;
  timer.timer_num = LEDC_TIMER_0;
  timer.freq_hz = 20000;
  timer.clk_cfg = LEDC_AUTO_CLK;
  ESP_ERROR_CHECK(ledc_timer_config(&timer));
  ledc_channel_config_t channel = {};
  channel.gpio_num = PIN_BACKLIGHT;
  channel.speed_mode = LEDC_LOW_SPEED_MODE;
  channel.channel = LEDC_CHANNEL_0;
  channel.timer_sel = LEDC_TIMER_0;
  ESP_ERROR_CHECK(ledc_channel_config(&channel));

  freeStrips = xSemaphoreCreateCounting(2, 2);
  spi_bus_config_t bus = {};
  bus.sclk_io_num = PIN_LCD_CLOCK;
  bus.mosi_io_num = PIN_LCD_DATA;
  bus.miso_io_num = bus.quadwp_io_num = bus.quadhd_io_num = -1;
  bus.max_transfer_sz = sizeof strip[0];
  ESP_ERROR_CHECK(spi_bus_initialize(SPI3_HOST, &bus, SPI_DMA_CH_AUTO));
  esp_lcd_panel_io_spi_config_t spi = {};
  spi.cs_gpio_num = PIN_LCD_CS;
  spi.dc_gpio_num = PIN_LCD_DC;
  spi.spi_mode = 3;
  spi.pclk_hz = 40 * 1000 * 1000;
  spi.trans_queue_depth = 4;
  spi.on_color_trans_done = done;
  spi.lcd_cmd_bits = spi.lcd_param_bits = 8;
  ESP_ERROR_CHECK(esp_lcd_new_panel_io_spi((esp_lcd_spi_bus_handle_t)SPI3_HOST, &spi, &io));
  esp_lcd_panel_dev_config_t config = {};
  config.reset_gpio_num = PIN_LCD_RESET;
  config.rgb_ele_order = LCD_RGB_ELEMENT_ORDER_RGB;
  config.bits_per_pixel = 16;
  ESP_ERROR_CHECK(esp_lcd_new_panel_st7789(io, &config, &panel));
  ESP_ERROR_CHECK(esp_lcd_panel_reset(panel));
  ESP_ERROR_CHECK(esp_lcd_panel_init(panel));
  static const uint8_t curve[] = {0x04}, plus[] = {0xD0, 0x00, 0x02, 0x07, 0x0B, 0x1A, 0x31, 0x54, 0x40, 0x29, 0x12, 0x12, 0x12, 0x17},
                       minus[] = {0xD0, 0x00, 0x02, 0x07, 0x05, 0x25, 0x2D, 0x44, 0x45, 0x1C, 0x18, 0x16, 0x1C, 0x1D};
  esp_lcd_panel_io_tx_param(io, 0x26, curve, sizeof curve);
  esp_lcd_panel_io_tx_param(io, 0xE0, plus, sizeof plus);
  esp_lcd_panel_io_tx_param(io, 0xE1, minus, sizeof minus);
  ESP_ERROR_CHECK(esp_lcd_panel_invert_color(panel, true));
}

void show(void (*paint)(), bool flipped) {
  gfx::newFrame();
  paint();
  if (!ON_BOARD)
    return;
  const bool first = turned < 0;
  if (turned != (int)flipped) {
    turned = flipped;
    esp_lcd_panel_mirror(panel, !flipped, !flipped);
    esp_lcd_panel_set_gap(panel, 0, flipped ? 0 : 80);
    memset(sent, 0, sizeof sent);
  }
  static int next = 0;
  for (int i = 0; i < STRIPS; i++) {
    const uint32_t *p = (const uint32_t *)(frame + i * ROWS * SIDE);
    uint32_t sum = 2166136261u;
    for (int n = 0; n < ROWS * SIDE / 2; n++) sum = (sum ^ p[n]) * 16777619u;
    sum |= 1;
    if (sum == sent[i])
      continue;
    sent[i] = sum;
    xSemaphoreTake(freeStrips, portMAX_DELAY);
    uint32_t *out = (uint32_t *)strip[next];
    for (int n = 0; n < ROWS * SIDE / 2; n++) out[n] = (p[n] & 0x00FF00FF) << 8 | (p[n] >> 8 & 0x00FF00FF);  // the panel wants the high byte first
    if (esp_lcd_panel_draw_bitmap(panel, 0, i * ROWS, SIDE, (i + 1) * ROWS, strip[next]) != ESP_OK) {
      sent[i] = 0;
      xSemaphoreGive(freeStrips);
    }
    next ^= 1;
  }
  if (first) {
    for (int i = 0; i < 2; i++) xSemaphoreTake(freeStrips, portMAX_DELAY);
    for (int i = 0; i < 2; i++) xSemaphoreGive(freeStrips);
    esp_lcd_panel_disp_on_off(panel, true);
  }
}

void brightness(int level) {
  if (!ON_BOARD)
    return;
  static const uint16_t duty[] = {0, 40, 110, 260, 540, 1023};
  ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0, duty[level]);
  ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_0);
}

void sleep() {
  if (!ON_BOARD)
    return;
  brightness(0);
  esp_lcd_panel_disp_on_off(panel, false);
  esp_lcd_panel_disp_sleep(panel, true);
}

}  // namespace screen
