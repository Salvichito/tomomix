// The Waveshare ESP32-S3-Touch-AMOLED-2.16's pins, from Waveshare's own example and schematic, and
// the Tamacube and TamaNest projects.
#pragma once
#include "driver/gpio.h"

constexpr gpio_num_t PIN_LCD_CLOCK = GPIO_NUM_38, PIN_LCD_DATA[4] = {GPIO_NUM_4, GPIO_NUM_5, GPIO_NUM_6, GPIO_NUM_7}, PIN_LCD_CS = GPIO_NUM_12,
                     PIN_LCD_RESET = GPIO_NUM_39;
constexpr gpio_num_t PIN_SDA = GPIO_NUM_15, PIN_SCL = GPIO_NUM_14, PIN_TOUCH_RESET = GPIO_NUM_40, PIN_TOUCHED = GPIO_NUM_11;
constexpr gpio_num_t PIN_I2S_BCLK = GPIO_NUM_9, PIN_I2S_WS = GPIO_NUM_45, PIN_I2S_MCLK = GPIO_NUM_42, PIN_I2S_OUT = GPIO_NUM_8, PIN_AMP = GPIO_NUM_46;
// Left to right. PWR is the power chip's; a transistor shows it to this pin the other way around.
constexpr gpio_num_t PIN_KEYS[3] = {GPIO_NUM_18, GPIO_NUM_16, GPIO_NUM_0};  // IO18, PWR, BOOT
constexpr int KEY_PRESSED[3] = {0, 1, 0};
