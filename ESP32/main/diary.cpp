// Why the screen came on, the last times: kept through sleeping and restarts, and told over USB.
#include <stdarg.h>
#include <stdio.h>
#include <time.h>

#include "esp_attr.h"
#include "esp_log.h"
#include "hardware.h"

namespace diary {

constexpr uint32_t IS_WRITTEN = 0x64696172, LINES = 12;
static RTC_NOINIT_ATTR struct {
  uint32_t mark, count;
  char lines[LINES][48];
} book;

void note(const char *format, ...) {
  if (book.mark != IS_WRITTEN) {
    book.mark = IS_WRITTEN;
    book.count = 0;
  }
  char *line = book.lines[book.count++ % LINES];
  const time_t now = (time_t)(board::now() / 1000);
  tm t;
  gmtime_r(&now, &t);  // the board's clock is local time already
  const size_t used = strftime(line, sizeof book.lines[0], "%d %H:%M:%S ", &t);
  va_list values;
  va_start(values, format);
  vsnprintf(line + used, sizeof book.lines[0] - used, format, values);
  va_end(values);
}

void tell() {
  if (book.mark != IS_WRITTEN)
    return;
  for (uint32_t i = book.count > LINES ? book.count - LINES : 0; i < book.count; i++) ESP_LOGI("diary", "%.47s", book.lines[i % LINES]);
}

}  // namespace diary
