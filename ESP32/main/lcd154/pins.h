// The Waveshare ESP32-S3-Touch-LCD-1.54's pins, from Waveshare's own example and the Tamacube and
// TamaNest projects.
#pragma once
#include "driver/gpio.h"

constexpr gpio_num_t PIN_LCD_CLOCK = GPIO_NUM_38, PIN_LCD_DATA = GPIO_NUM_39, PIN_LCD_DC = GPIO_NUM_45, PIN_LCD_CS = GPIO_NUM_21,
                     PIN_LCD_RESET = GPIO_NUM_40, PIN_BACKLIGHT = GPIO_NUM_46;
constexpr gpio_num_t PIN_SDA = GPIO_NUM_42, PIN_SCL = GPIO_NUM_41, PIN_TOUCH_RESET = GPIO_NUM_47, PIN_TOUCHED = GPIO_NUM_48;
constexpr gpio_num_t PIN_I2S_BCLK = GPIO_NUM_9, PIN_I2S_WS = GPIO_NUM_10, PIN_I2S_MCLK = GPIO_NUM_8, PIN_I2S_OUT = GPIO_NUM_12, PIN_AMP = GPIO_NUM_7;
constexpr gpio_num_t PIN_BATTERY = GPIO_NUM_1, PIN_POWER = GPIO_NUM_2, PIN_CHARGING = GPIO_NUM_3;
constexpr gpio_num_t PIN_KEYS[3] = {GPIO_NUM_4, GPIO_NUM_5, GPIO_NUM_0};  // PLUS, PWR, BOOT: left to right
constexpr int KEY_PRESSED[3] = {0, 0, 0};
