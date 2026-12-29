// Where the program was when it crashed: written down just before the board starts again, and told over USB after that.
#include <string.h>

#include "esp_app_desc.h"
#include "esp_attr.h"
#include "esp_debug_helpers.h"
#include "esp_log.h"
#include "esp_memory_utils.h"
#include "esp_private/panic_internal.h"
#include "hardware.h"
#include "xtensa_context.h"

namespace {

constexpr uint32_t CRASHED = 0x63726173, STEPS = 12;
RTC_NOINIT_ATTR struct {
  uint32_t mark, build, core, count, cause, address;
  const char *reason, *details;  // words in this same program
  uint32_t at[STEPS];
} crash;

// Which build this is: the places mean nothing in another one. Read at the start, because a crash can't always reach the flash.
uint32_t thisBuild() {
  uint32_t id;
  memcpy(&id, esp_app_get_description()->app_elf_sha256, sizeof id);
  return id;
}
DRAM_ATTR uint32_t build = thisBuild();

}  // namespace

extern "C" void __real_esp_panic_handler(panic_info_t *info);

// Called by ESP-IDF in place of its own (see CMakeLists.txt), possibly without the flash memory: only what's in fast memory here.
extern "C" void IRAM_ATTR __wrap_esp_panic_handler(panic_info_t *info) {
  crash.mark = CRASHED;
  crash.build = build;
  crash.core = (uint32_t)info->core;
  crash.reason = info->reason;
  crash.details = info->description;
  crash.address = (uint32_t)info->addr;
  crash.count = 0;
  if (info->frame) {
    const XtExcFrame *f = (const XtExcFrame *)info->frame;
    crash.cause = (uint32_t)f->exccause;
    esp_backtrace_frame_t step = {(uint32_t)f->pc, (uint32_t)f->a1, (uint32_t)f->a0, f};
    crash.at[crash.count++] = step.pc;
    while (crash.count < STEPS && step.next_pc && esp_backtrace_get_next_frame(&step)) crash.at[crash.count++] = step.pc;
  }
  __real_esp_panic_handler(info);
}

namespace diary {

static const char *words(const char *s) { return esp_ptr_in_drom(s) || esp_ptr_in_dram(s) ? s : "?"; }

void tellCrash() {
  if (crash.mark != CRASHED || crash.build != build || crash.count > STEPS)
    return;
  ESP_LOGW("diary", "It crashed: %.40s, %.60s, core %d, cause %d, address %08x", words(crash.reason), words(crash.details), (int)crash.core, (int)crash.cause, (unsigned)crash.address);
  for (uint32_t i = 0; i < crash.count; i += 4) {
    const auto at = [i](uint32_t n) { return (unsigned)(i + n >= crash.count ? 0 : i + n == 0 ? crash.at[0] : (crash.at[i + n] & 0x3FFFFFFF) | 0x40000000); };
    ESP_LOGW("diary", "  at %08x %08x %08x %08x", at(0), at(1), at(2), at(3));
  }
}

}  // namespace diary
