/* Tomomix port: see include/ios_mix.h. Not upstream source (CREDITS.md). */
#include "ios_mix.h"
#include "colour.h"

#include <stdlib.h>
#include <string.h>
#include <time.h>

static uint8_t *g_rom;
static uint32_t g_len;
static uint16_t g_last[IOS_MIX_LCD_SIDE * IOS_MIX_LCD_SIDE];
static uint32_t g_seq;

#define FRAME_CYCLES (CO_FCLK / 60u)
#define CORE_RATE 44100u
#define FRAME_SAMPLES (CORE_RATE / 60u)

/* ---- sound ---- */
#define RING 16384u
static int16_t s_ring[RING];
static uint32_t s_w, s_r, s_rfrac;
static int32_t s_last;
static bool s_live, s_capture;
static uint32_t s_rate = 48000, s_speed = 1, s_frame_no, s_quiet_ms = 100000;

static void push_frame_sound(void) {
    int16_t buf[FRAME_SAMPLES];
    co_audio(buf, FRAME_SAMPLES, CORE_RATE);
    bool loud = false;
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) if (buf[i] > 64 || buf[i] < -64) { loud = true; break; }
    /* Level (Dec 2026): colour.c draws the m!x piezo square at +-0x1800,
     * 12.5 dB under the V3 core's 26000; x4 (+-0x6000) brings it level with
     * the other colour devices. Both apps share this. */
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) buf[i] = (int16_t)(buf[i] * 4);
    if (loud) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms += 17;
    if (!s_capture) return;
    if (s_speed > 1 && (s_frame_no++ % s_speed) != 0) return;
    uint32_t w = s_w;
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) { s_ring[w & (RING - 1)] = buf[i]; w++; }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_mix_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on;
    if (sample_rate) s_rate = sample_rate;
    s_r = s_w = s_rfrac = 0; s_last = 0; s_quiet_ms = 100000;
}
void ios_mix_sound_capture(bool on) { s_capture = on && s_live; }
void ios_mix_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_mix_sound_busy(void) { return s_live && s_quiet_ms < 200; }
void ios_mix_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - s_r > keep) { s_r = w - keep; s_rfrac = 0; }
}

/* target is in output samples; the ring holds CORE_RATE samples. */
uint32_t ios_mix_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE), have = w - s_r;
    uint32_t base = (uint32_t)(((uint64_t)CORE_RATE << 16) / (s_rate ? s_rate : 48000)), step = base;
    uint32_t t = (uint32_t)((uint64_t)target * CORE_RATE / (s_rate ? s_rate : 48000));
    if (t) {
        uint32_t hard = RING * 3 / 4;
        if (have > hard) { s_r = w - t; have = t; s_rfrac = 0; }
        if      (have < t / 2)     step = (uint32_t)((uint64_t)base * 60293 >> 16);
        else if (have < t * 3 / 4) step = (uint32_t)((uint64_t)base * 62915 >> 16);
        else if (have > t * 3)     step = (uint32_t)((uint64_t)base * 66847 >> 16);
    }
    uint32_t real = 0;
    for (uint32_t i = 0; i < n; i++) {
        have = w - s_r;
        if (have >= 2) {
            int32_t a = s_ring[s_r & (RING - 1)], b = s_ring[(s_r + 1) & (RING - 1)];
            int32_t v = a + (int32_t)(((int64_t)(b - a) * s_rfrac) >> 16);
            out[i] = (int16_t)v; s_last = v;
            s_rfrac += step; s_r += s_rfrac >> 16; s_rfrac &= 0xFFFF;
            real++;
        } else {
            s_last = (s_last * 255) / 256;
            out[i] = (int16_t)s_last;
        }
    }
    return real;
}

/* ---- life cycle ---- */
static int layout_mix(const uint8_t *rom, uint32_t len) {
    uint32_t rst, dflt;
    if (!rom || len != IOS_MIX_ROM_SIZE) return 0;
    /* the iD / P's / 4U full dump layout: trap table at 0x400000 */
    rst  = rom[0x400000] | rom[0x400001] << 8 | rom[0x400002] << 16 | (uint32_t)rom[0x400003] << 24;
    dflt = rom[0x400004] | rom[0x400005] << 8 | rom[0x400006] << 16 | (uint32_t)rom[0x400007] << 24;
    if (rst >= 0x2400000u && rst < 0x2800000u && !(rst & 1) && dflt >= 0x2400000u && dflt < 0x2800000u)
        return 0;
    rst  = rom[0] | rom[1] << 8 | rom[2] << 16 | (uint32_t)rom[3] << 24;
    dflt = rom[4] | rom[5] << 8 | rom[6] << 16 | (uint32_t)rom[7] << 24;
    return rst >= 0x2000000u && rst < 0x2000000u + len && !(rst & 1)
        && dflt >= 0x2000000u && dflt < 0x2000000u + len;
}

bool ios_mix_is_firmware(const uint8_t *rom, uint32_t len) { return layout_mix(rom, len) != 0; }

bool ios_mix_start(const uint8_t *rom, uint32_t len) {
    ios_mix_stop();
    if (!ios_mix_is_firmware(rom, len)) return false;
    g_rom = malloc(len);
    if (!g_rom) return false;
    memcpy(g_rom, rom, len);
    g_len = len;
    if (!co_init(g_rom, g_len)) { free(g_rom); g_rom = NULL; return false; }
    co_set_wall((time_t)time(NULL));
    memset(g_last, 0, sizeof g_last);
    g_seq++;
    return true;
}

void ios_mix_stop(void) {
    if (!g_rom) return;
    co_deinit();
    free(g_rom);
    g_rom = NULL;
    g_len = 0;
}

bool ios_mix_running(void) { return g_rom != NULL; }

void ios_mix_set_wall(int64_t local_epoch) { if (g_rom) co_set_wall((time_t)local_epoch); }

void ios_mix_set_buttons(int mask) { if (g_rom) co_set_buttons((unsigned)mask & 7u); }

uint32_t ios_mix_run_frames(uint32_t frames, uint32_t max_ms) {
    if (!g_rom) return 0;
    clock_t start = clock();
    uint32_t done = 0;
    while (done < frames) {
        co_run(FRAME_CYCLES);
        done++;
        if (s_live) push_frame_sound();
        else co_audio(NULL, 0, CORE_RATE);
        if (max_ms && (uint64_t)(clock() - start) * 1000u / CLOCKS_PER_SEC >= max_ms) break;
    }
    return done;
}

uint32_t ios_mix_get_frame_rgba(uint8_t *out) {
    if (!g_rom) return g_seq;
    const uint16_t *fb = co_frame();
    if (memcmp(fb, g_last, sizeof g_last) != 0) {
        memcpy(g_last, fb, sizeof g_last);
        g_seq++;
    }
    if (out) {
        for (uint32_t i = 0; i < IOS_MIX_LCD_SIDE * IOS_MIX_LCD_SIDE; i++) {
            uint16_t p = g_last[i];
            uint8_t r = (uint8_t)((p >> 11) & 31), g = (uint8_t)((p >> 5) & 63), b = (uint8_t)(p & 31);
            out[4 * i]     = (uint8_t)(r << 3 | r >> 2);
            out[4 * i + 1] = (uint8_t)(g << 2 | g >> 4);
            out[4 * i + 2] = (uint8_t)(b << 3 | b >> 2);
            out[4 * i + 3] = 255;
        }
    }
    return g_seq;
}

void ios_mix_catch_up(int64_t seconds) { if (g_rom && seconds > 0) co_catch_up(seconds); }
bool ios_mix_catching_up(void) { return g_rom && co_catching_up(); }
int64_t ios_mix_owed_seconds(void) { return g_rom ? (int64_t)co_owed() : 0; }

uint32_t ios_mix_save_state(uint8_t *buf, uint32_t len) {
    if (!g_rom) return 0;
    size_t n = co_state_size();
    if (!buf) return (uint32_t)n;
    if (len < n) return 0;
    co_state_save(buf);
    return (uint32_t)n;
}

bool ios_mix_load_state(const uint8_t *buf, uint32_t len) {
    if (!g_rom || !buf || !len) return false;
    if (!co_state_load(buf, len)) return false;
    g_seq++;
    return true;
}

uint32_t ios_mix_save_game(uint8_t *buf, uint32_t len) {
    if (!g_rom) return 0;
    size_t n = co_save_size();
    if (!buf) return (uint32_t)n;
    if (len < n) return 0;
    co_save(buf);
    return (uint32_t)n;
}

bool ios_mix_load_game(const uint8_t *buf, uint32_t len) {
    if (!g_rom || !buf || !len) return false;
    if (!co_load_save(buf, len)) return false;
    co_reset();
    g_seq++;
    return true;
}

int64_t ios_mix_saved_wall(void) { return g_rom ? co_saved_wall() : 0; }
