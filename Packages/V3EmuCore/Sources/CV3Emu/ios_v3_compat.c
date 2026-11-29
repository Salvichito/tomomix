/* iOS port: platform side of the V3Emu core for TamaEmu. Not upstream
 * source (see CREDITS.md). Screen and icon layout, clock and points
 * addresses follow upstream's Paradise program (v3/src/app/main.c). */
#include "ios_v3.h"
#include "v3cpu.h"
#include <stdlib.h>
#include <string.h>

#include "v3lcd.inc"   /* V3_LCD[30][32]: LCD RAM bit of each dot */

/* The ten icons: LCD RAM byte and bit (BrickEmuPy's "n_b"), top row left
 * to right, then the bottom row (upstream main.c, ICO_SEG). */
static const uint8_t ICO_SEG[IOS_V3_ICONS][2] = {
    { 0, 7 }, { 1, 0 }, { 1, 1 }, { 1, 2 }, { 1, 3 }, { 6, 3 }, { 6, 2 }, { 6, 1 }, { 6, 0 }, { 5, 7 }
};

static uint8_t *g_rom;
static uint32_t g_seq;
static uint8_t g_last[IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT + IOS_V3_ICONS];

#define TICKS_PER_US (V3_CLOCK / 1000000u * V3_TICKS)   /* 4 cycles of 128 ticks */

bool ios_v3_is_firmware(const uint8_t *rom, uint32_t len) {
    if (!rom || len != IOS_V3_ROM_SIZE) return false;
    uint32_t reset = rom[0x7FFC] | (uint32_t)rom[0x7FFD] << 8;
    return reset >= 0xC000u && reset < 0xFFFAu;
}

bool ios_v3_start(const uint8_t *rom, uint32_t len) {
    if (!ios_v3_is_firmware(rom, len)) return false;
    ios_v3_stop();
    g_rom = malloc(len);
    if (!g_rom) return false;
    memcpy(g_rom, rom, len);
    v3_init(g_rom, len);
    g_seq = 1;
    memset(g_last, 0xFF, sizeof g_last);
    return true;
}

void ios_v3_stop(void) { free(g_rom); g_rom = NULL; }
bool ios_v3_running(void) { return g_rom != NULL; }

/* ---- sound (same scheme as ios_t18_compat.c) ---- */
#define RING 16384u
static int16_t s_ring[RING];
static volatile uint32_t s_w, s_r;
static uint32_t s_rfrac;
static int32_t s_last;
static bool s_live, s_capture;
static uint32_t s_rate = 48000, s_frac_us, s_speed = 1;
static double s_phase;
static uint32_t s_quiet_ms = 1000;
#define AMP 26000

static void snd_render(uint32_t hz, uint32_t us) {
    s_frac_us += us * s_rate / s_speed;
    uint32_t n = s_frac_us / 1000000u; s_frac_us %= 1000000u;
    uint32_t w = s_w;
    for (uint32_t i = 0; i < n; i++) {
        int16_t v = 0;
        if (hz) { v = s_phase < 0.5 ? AMP : -AMP; s_phase += (double)hz / s_rate; if (s_phase >= 1.0) s_phase -= 1.0; }
        s_ring[w & (RING - 1)] = v; w++;
    }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_v3_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on;
    if (sample_rate) s_rate = sample_rate;
    s_frac_us = 0; s_phase = 0; s_quiet_ms = 1000; s_speed = 1;
}
void ios_v3_sound_capture(bool on) { s_capture = on && s_live; }
void ios_v3_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_v3_sound_busy(void) { return s_live && s_quiet_ms < 200; }
/* After the audio thread was away (engine restarted): drop all but the
 * newest `keep` samples, so sound doesn't play late. */
void ios_v3_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - s_r > keep) { s_r = w - keep; s_rfrac = 0; }
}

uint32_t ios_v3_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE), have = w - s_r, step = 65536;
    if (target) {
        uint32_t hard = RING * 3 / 4;
        if (have > hard) { s_r = w - target; have = target; s_rfrac = 0; }
        if      (have < target / 2)     step = 60293;
        else if (have < target * 3 / 4) step = 62915;
        else if (have > target * 3)     step = 66847;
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

/* ---- running ---- */
void ios_v3_run_us(uint32_t us) {
    if (!g_rom) return;
    if (!s_live || !s_capture) {
        /* in 1 s pieces: v3_run's 32-bit fast path takes up to ~1 s */
        uint32_t total = us;
        while (us) {
            uint32_t step = us < 1000000u ? us : 1000000u;
            v3_run((uint64_t)step * TICKS_PER_US);
            us -= step;
        }
        if (s_live) {
            uint32_t hz = v3_tone_hz();
            if (hz >= 20 && hz <= 20000) s_quiet_ms = 0;
            else if (s_quiet_ms < 100000) s_quiet_ms += total / 1000u;
        }
        return;
    }
    while (us) {
        uint32_t step = us < 1000 ? us : 1000;
        v3_run((uint64_t)step * TICKS_PER_US);
        us -= step;
        uint32_t hz = v3_tone_hz();
        if (hz < 20 || hz > 20000) hz = 0;
        if (hz) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms++;
        snd_render(hz, step);
    }
}

void ios_v3_set_buttons(int mask) { if (g_rom) v3_set_keys((uint32_t)mask & 7u); }
uint32_t ios_v3_tone_hz(void) { return g_rom ? v3_tone_hz() : 0; }

/* The attention icon (the last one) is lit. */
bool ios_v3_attention(void) {
    if (!g_rom) return false;
    int mode; const uint8_t *v = v3_vram(&mode);
    return mode == 2 || (mode == 1 && ((v[ICO_SEG[IOS_V3_ICONS - 1][0]] >> ICO_SEG[IOS_V3_ICONS - 1][1]) & 1));
}

bool ios_v3_screen_on(void) {
    if (!g_rom) return false;
    int mode; v3_vram(&mode);
    return mode != 0;
}

uint32_t ios_v3_get_frame(uint8_t *dots, uint8_t *icons) {
    if (!g_rom) return 0;
    int mode; const uint8_t *v = v3_vram(&mode);
    uint8_t now[sizeof g_last];
    for (int y = 0; y < IOS_V3_LCD_HEIGHT; y++)
        for (int x = 0; x < IOS_V3_LCD_WIDTH; x++) {
            int k = V3_LCD[y][x];
            now[y * IOS_V3_LCD_WIDTH + x] = (uint8_t)(mode == 2 || (mode == 1 && ((v[k >> 3] >> (k & 7)) & 1)));
        }
    for (int i = 0; i < IOS_V3_ICONS; i++)
        now[IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT + i] =
            (uint8_t)(mode == 2 || (mode == 1 && ((v[ICO_SEG[i][0]] >> ICO_SEG[i][1]) & 1)));
    if (memcmp(now, g_last, sizeof now) != 0) { memcpy(g_last, now, sizeof now); g_seq++; }
    if (dots) memcpy(dots, now, IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT);
    if (icons) memcpy(icons, now + IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT, IOS_V3_ICONS);
    return g_seq;
}

/* ---- infrared link ---- */
void ios_v3_link_give(const uint8_t *bytes, uint32_t n) {
    if (g_rom && bytes && n) v3_ir_rx(bytes, (int)(n > 64 ? 64 : n));
}
uint32_t ios_v3_link_take(uint8_t *out, uint32_t max) {
    if (!g_rom || !out || !max) return 0;
    return (uint32_t)v3_ir_tx(out, (int)(max > 64 ? 64 : max));
}

/* ---- clock and points (RAM addresses from upstream main.c) ---- */
static uint8_t *ram(uint32_t a) { return v3_ram() + (a - 0x40u); }

bool ios_v3_set_time(int month, int day, int hour, int minute, int second) {
    if (!ios_v3_clock_running()) return false;   /* never set in the game: leave it */
    if (month < 1 || month > 12 || day < 1 || day > 31 || hour < 0 || hour > 23 ||
        minute < 0 || minute > 59 || second < 0 || second > 59) return false;
    ram(0x81)[0] = (uint8_t)(second % 10); ram(0x82)[0] = (uint8_t)(second / 10);
    ram(0x83)[0] = (uint8_t)(minute % 10); ram(0x84)[0] = (uint8_t)(minute / 10);
    ram(0x85)[0] = (uint8_t)(hour % 12 ? hour % 12 : 12); ram(0x86)[0] = (uint8_t)(hour >= 12);
    ram(0x13D)[0] = (uint8_t)(day % 10); ram(0x13E)[0] = (uint8_t)(day / 10); ram(0x13F)[0] = (uint8_t)month;
    return true;
}

/* The owner name is 5 letters: RAM 0x394-0x398 and EEPROM 0x3F0-0x3F4
 * (measured 2026-11-29 by typing ABCDE on the toy's own USER NAME screen).
 * An earlier version wrote 3 letters from 0x396/0x3F2, i.e. into slots
 * 3-5, so a toy named "A" became "A SAL". Unused slots are 0, as the
 * toy leaves them. */
void ios_v3_set_owner_name(const uint8_t codes[5]) {
    if (!g_rom || !codes) return;
    uint8_t *ee = v3_eeprom();
    for (int i = 0; i < 5; i++) { ram(0x394 + i)[0] = codes[i]; ee[0x3F0 + i] = codes[i]; }
}

void ios_v3_set_pet_name(const uint8_t codes[5]) {
    if (!g_rom || !codes) return;
    uint8_t *ee = v3_eeprom();
    for (int i = 0; i < 5; i++) {
        uint8_t c = codes[i];
        ee[0x003 + i] = c;
        /* the drawn copy: 0x5n -> 0x050n, 0x6n -> 0x060n, none -> 0 */
        ram(0x133 + 2 * i)[0] = c ? (uint8_t)(c & 0x0F) : 0;
        ram(0x134 + 2 * i)[0] = c ? (uint8_t)(c >> 4) : 0;
    }
}

bool ios_v3_clock_running(void) {
    if (!g_rom) return false;
    uint8_t h = ram(0x85)[0];
    return h >= 1 && h <= 12;
}

void ios_v3_get_time(int out5[5]) {
    for (int i = 0; i < 5; i++) out5[i] = -1;
    if (!g_rom || ram(0x85)[0] == 0) return;
    int h = ram(0x85)[0] % 12 + (ram(0x86)[0] ? 12 : 0);
    out5[0] = ram(0x13F)[0];
    out5[1] = ram(0x13D)[0] + 10 * ram(0x13E)[0];
    out5[2] = h;
    out5[3] = ram(0x83)[0] + 10 * ram(0x84)[0];
    out5[4] = ram(0x81)[0] + 10 * ram(0x82)[0];
}

int ios_v3_get_points(void) {
    if (!g_rom) return -1;
    uint8_t l = ram(0x154)[0], h = ram(0x155)[0];
    return (h >> 4) * 1000 + (h & 15) * 100 + (l >> 4) * 10 + (l & 15);
}

void ios_v3_set_points(int n) {
    if (!g_rom) return;
    if (n < 0) n = 0;
    if (n > 9999) n = 9999;
    ram(0x154)[0] = (uint8_t)((n / 10 % 10) << 4 | n % 10);
    ram(0x155)[0] = (uint8_t)((n / 1000) << 4 | n / 100 % 10);
}

/* ---- saves ---- */
uint32_t ios_v3_save_state(uint8_t *buf, uint32_t len) {
    if (!g_rom) return 0;
    uint32_t need = v3_state_size();
    if (!buf) return need;
    if (len < need) return 0;
    v3_state_save(buf);
    return need;
}

bool ios_v3_load_state(const uint8_t *buf, uint32_t len) {
    if (!g_rom || !buf) return false;
    if (!v3_state_load(buf, len)) return false;
    memset(g_last, 0xFF, sizeof g_last);
    g_seq++;
    return true;
}

uint32_t ios_v3_eeprom_save(uint8_t *buf, uint32_t len) {
    if (!g_rom) return 0;
    if (!buf) return IOS_V3_EEPROM_SIZE;
    if (len < IOS_V3_EEPROM_SIZE) return 0;
    memcpy(buf, v3_eeprom(), IOS_V3_EEPROM_SIZE);
    return IOS_V3_EEPROM_SIZE;
}

bool ios_v3_eeprom_load(const uint8_t *buf, uint32_t len) {
    if (!g_rom || !buf || len != IOS_V3_EEPROM_SIZE) return false;
    memcpy(v3_eeprom(), buf, IOS_V3_EEPROM_SIZE);
    v3_reset();   /* keeps the EEPROM, starts the game from it */
    return true;
}

bool ios_v3_eeprom_dirty(bool clear) { return g_rom && v3_eeprom_dirty(clear ? 1 : 0); }
