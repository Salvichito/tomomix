// Tomomix on the Waveshare ESP32-S3-Touch-LCD-1.54 and ESP32-S3-Touch-AMOLED-2.16.
#include <sys/time.h>

#include <algorithm>

#include "esp_attr.h"
#include "esp_log.h"
#include "esp_partition.h"
#include "esp_random.h"
#include "esp_system.h"
#include "esp_task_wdt.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "gfx.h"
#include "hardware.h"
#include "nvs_flash.h"

static const char *TAG = "tomomix";
static nvs_handle_t store;
static RTC_NOINIT_ATTR uint32_t clockMark;  // survives sleeping and restarts, not losing the power
constexpr uint32_t CLOCK_IS_RIGHT = 0x74696D65;
static int64_t drawnAt;       // the moment the picture being drawn shows
static bool called = false;  // it made a sound: light the screen

constexpr int64_t EARLIEST = 1766448000000;  // 23 December 2026: a clock before this was never set
constexpr int CALL_SECONDS = 30;             // how long a call lights the screen

namespace board {

int64_t now() {
  timeval t;
  gettimeofday(&t, nullptr);
  return (int64_t)t.tv_sec * 1000 + t.tv_usec / 1000;
}
void setClock(int64_t ms) {
  const timeval t = {.tv_sec = (time_t)(ms / 1000), .tv_usec = (suseconds_t)(ms % 1000 * 1000)};
  settimeofday(&t, nullptr);
}
void play(Sound s) {
  called = called || s != Sound::click;
  sound::play(s, game.s.settings.volume);
}
uint64_t dice() { return (uint64_t)esp_random() << 32 | esp_random(); }
void save(const char *name, const void *data, size_t size) {
  if (nvs_set_blob(store, name, data, size) != ESP_OK || nvs_commit(store) != ESP_OK)
    ESP_LOGE(TAG, "%s not saved", name);
}
int battery() { return power::percent(); }
bool charging() { return power::charging(); }
void turnOff() { power::off(); }

}  // namespace board

static const esp_partition_t *findArt(const void *&data) {
  const esp_partition_t *p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, (esp_partition_subtype_t)0x40, "art");
  esp_partition_mmap_handle_t handle;
  if (!p || esp_partition_mmap(p, 0, p->size, ESP_PARTITION_MMAP_DATA, &data, &handle) != ESP_OK)
    return nullptr;
  return p;
}

static void start() {
  esp_err_t e = nvs_flash_init_partition("tomo");
  if (e == ESP_ERR_NVS_NO_FREE_PAGES || e == ESP_ERR_NVS_NEW_VERSION_FOUND) {
    nvs_flash_erase_partition("tomo");
    e = nvs_flash_init_partition("tomo");
  }
  ESP_ERROR_CHECK(e);
  ESP_ERROR_CHECK(nvs_open_from_partition("tomo", "tomomix", NVS_READWRITE, &store));
  static SaveFile save;
  static AlbumEntry album[ALBUM_MAX];
  size_t size = sizeof save, albumSize = sizeof album;
  const bool saved = nvs_get_blob(store, "pet", &save, &size) == ESP_OK && size == sizeof save && save.version == SAVE_VERSION;
  if (nvs_get_blob(store, "album", album, &albumSize) != ESP_OK)
    albumSize = 0;
  const bool lost = clockMark != CLOCK_IS_RIGHT || board::now() < EARLIEST;
  if (lost)  // the power was gone: from where it stopped, until the player says what time it is
    board::setClock(saved ? save.savedAt : EARLIEST + 12 * 3600000);
  ESP_LOGI(TAG, "%s, %u in the album, clock %s", saved ? "Welcome back" : "First start", (unsigned)(albumSize / sizeof(AlbumEntry)), lost ? "unknown" : "right");
  game.begin(saved ? &save : nullptr, album, albumSize / sizeof(AlbumEntry), lost);
}

// How long the parts of the loop take: when one holds up the game, the diary says which.
struct Stopwatch {
  int64_t from = 0, worst = 0;
  const char *worstPart = "none";
  int told = 0;
  void go() { from = esp_timer_get_time(); }
  void part(const char *name) {
    const int64_t took = esp_timer_get_time() - from;
    if (took > worst)
      worst = took, worstPart = name;
    if (took > 250000 && told < 4) {
      told++;
      diary::note("%s took %d ms", name, (int)(took / 1000));
    }
    go();
  }
};

static void feed(const input::Event &e) {
  const bool flipped = game.s.settings.flipped;
  const int button = flipped ? 2 - e.button : e.button;
  if (e.kind == input::Event::press)
    game.press(button);
  else if (e.kind == input::Event::release)
    game.release(button);
  else
    game.tap(flipped ? 239 - e.x : e.x, flipped ? 239 - e.y : e.y);
}

extern "C" void app_main() {
  guard::begin();
  power::begin();
  const bool byTimer = power::wokeByTime();
  screen::begin();
  const void *art = nullptr;
  const esp_partition_t *p = findArt(art);
  if (!p || !gfx::openArt((const uint8_t *)art, p->size)) {
    // Half installed: a plain red screen says so.
    for (;;) {
      ESP_LOGE(TAG, "The pictures are missing or from another version: install again");
      guard::feed();
      screen::show([] { gfx::fill(gfx::RED); }, false);
      screen::brightness(3);
      vTaskDelay(pdMS_TO_TICKS(3000));
    }
  }
  input::begin();
  sound::begin();
  start();
  diary::note("started, reason %d", (int)esp_reset_reason());
  if (const char *tasks = guard::stuckIn())
    diary::note("stuck in %s", tasks);
  if (byTimer)
    game.wake(true);

  bool lit = true;
  int64_t litUntil = byTimer ? board::now() + CALL_SECONDS * 1000 : 0, checked = esp_timer_get_time(), reported = checked, drawing = 0;
  int brightness = -1, frames = 0;
  Stopwatch watch;
  called = false;
  TickType_t at = xTaskGetTickCount();
  esp_task_wdt_add(nullptr);  // stuck for 5 seconds: it starts again by itself
  for (;;) {
    esp_task_wdt_reset();
    guard::feed();
    watch.go();
    input::Event e;
    while (input::next(e)) {
      if (lit) {
        litUntil = 0;
        feed(e);
      } else if (e.kind == input::Event::press) {  // this one only turns the screen on. Not a touch: a dark panel may see fingers that aren't there
        diary::note("button %c", 'A' + e.button);
        lit = true;
        litUntil = 0;
        game.wake(false);
      }
    }
    game.update();
    watch.part("game");
    clockMark = game.clockUnknown() ? 0 : CLOCK_IS_RIGHT;
    const int64_t now = board::now();
    if (called && !lit) {
      diary::note("it called");
      lit = true;
      litUntil = now + CALL_SECONDS * 1000;
    }
    called = false;

    if (lit) {
      drawnAt = board::now();
      const int64_t before = esp_timer_get_time();
      screen::show([] { drawAll(game, drawnAt); }, game.s.settings.flipped);
      drawing += esp_timer_get_time() - before;
      if (brightness != game.s.settings.brightness)
        screen::brightness(brightness = game.s.settings.brightness);
      watch.part("picture");
      frames++;
      // litUntil: it lit up by itself, for a call. Otherwise: so long after the last touch.
      const int64_t quiet = SCREEN_OFF_SECONDS[game.s.settings.screenOff] * 1000;
      if (litUntil ? now >= litUntil : game.quietMs() >= quiet) {
        game.suspend();
        lit = false;
        screen::brightness(brightness = 0);
      }
    } else if (!sound::busy() && !power::computer()) {
      // Plugged into a computer it stays awake in the dark, so it can be reached there.
      const int64_t call = game.nextCall();
      power::sleep(call < 0 ? -1 : std::max<int64_t>(0, call - board::now()));
    }

    const int64_t t = esp_timer_get_time();
    if (t - checked > 5000000) {
      checked = t;
      watch.go();
      power::update();
      watch.part("battery");
      if (power::empty()) {
        game.suspend();
        power::off();
      }
    }
    if (t - reported > 10000000) {
      ESP_LOGI(TAG, "%.1f pictures a second, %.1f ms each, battery %d%%, longest %d ms (%s), %u bytes free", frames * 1e6 / (double)(t - reported), (double)drawing / 1000 / std::max(frames, 1), power::percent(), (int)(watch.worst / 1000), watch.worstPart, (unsigned)esp_get_free_heap_size());
      if (power::computer() || !ON_BOARD)
        diary::tell(), diary::tellCrash();
      reported = t;
      frames = 0;
      drawing = 0;
      watch.worst = 0;
    }
    if (xTaskGetTickCount() - at >= pdMS_TO_TICKS(lit ? 33 : 200)) {
      at = xTaskGetTickCount();
      vTaskDelay(1);  // the rest of the system gets a turn
    } else {
      vTaskDelayUntil(&at, pdMS_TO_TICKS(lit ? 33 : 200));
    }
  }
}
