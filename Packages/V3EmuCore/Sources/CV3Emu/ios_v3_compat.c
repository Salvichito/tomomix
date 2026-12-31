#include "two_copies.h" /* first: two of these toys can run at once */
/* iOS port: platform side of the V3Emu core for TamaEmu. Not upstream
 * source (see CREDITS.md). Screen and icon layout, clock and points
 * addresses follow upstream's Paradise program (v3/src/app/main.c). */
#include "ios_v3.h"
#include "pet_stats.h"
#include "v3cpu.h"
#include <stdlib.h>
#include <string.h>

#include "v3lcd.inc"   /* V3_LCD[30][32]: LCD RAM bit of each dot */

/* The ten icons: LCD RAM byte and bit (BrickEmuPy's "n_b"), top row left
 * to right, then the bottom row (upstream main.c, ICO_SEG). */
static const uint8_t ICO_SEG[IOS_V3_ICONS][2] = {
    { 0, 7 }, { 1, 0 }, { 1, 1 }, { 1, 2 }, { 1, 3 }, { 6, 3 }, { 6, 2 }, { 6, 1 }, { 6, 0 }, { 5, 7 }
};

/* Measured on Uratama v16.0. Row 7 is the icon strip. The bottom
 * half of the matrix scans backwards across the segment 0/63 seam. */
static const uint8_t URA_SEG[IOS_V3_ICONS][2] = {
    {114,3}, {114,4}, {114,5}, {114,6}, {114,7}, {119,7}, {119,6}, {119,5}, {119,4}, {119,3}
};
static int ura_dot(int y, int x) {
    static const uint8_t rows[] = {6,5,4,3,2,1,0,15,14,13,12,11,10,9,8,
                                   8,9,10,11,12,13,14,15,0,1,2,3,4,5,6};
    return rows[y] * 128 + (y < 15 ? 12 + x : (75 - x) % 64);
}

static uint8_t *g_rom;
static bool g_ura;
static uint32_t ee_size(void) { return g_ura ? URA_EE_SIZE : V3_EE_SIZE; }
bool ios_v3_uratama_running(void) { return g_rom && g_ura; }

/* The three start addresses (NMI, reset, IRQ) of Uratama v16.0, also used
 * by the Android catalog. Translations and mods don't move them, so patched
 * ROMs match too. Only this revision has verified clock offsets. Never
 * infer it from size alone. */
bool ios_v3_is_uratama(const uint8_t *rom, uint32_t len) {
    static const uint8_t vectors[6] = {0xED, 0xDF, 0x00, 0xC8, 0xB5, 0xDF};
    return ios_v3_is_firmware(rom, len) && !memcmp(rom + 0x7FFA, vectors, sizeof vectors);
}
static uint32_t g_seq;
static uint8_t g_last[IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT + IOS_V3_ICONS];

#define TICKS_PER_US (V3_CLOCK / 1000000u * V3_TICKS)   /* 4 cycles of 128 ticks */

bool ios_v3_is_firmware(const uint8_t *rom, uint32_t len) {
    if (!rom || len != IOS_V3_ROM_SIZE) return false;
    uint32_t reset = rom[0x7FFC] | (uint32_t)rom[0x7FFD] << 8;
    return reset >= 0xC000u && reset < 0xFFFAu;
}

static bool s_typing;   /* a password is being typed for the player */
static int s_egg; /* 1 = an egg, 0 = hatched, -1 = not looked yet */
bool ios_v3_start(const uint8_t *rom, uint32_t len) {
    s_egg = -1; s_typing = false;
    if (!ios_v3_is_firmware(rom, len)) return false;
    ios_v3_stop();
    g_rom = malloc(len);
    if (!g_rom) return false;
    memcpy(g_rom, rom, len);
    g_ura = ios_v3_is_uratama(g_rom, len);
    if (g_ura) v3_init_uratama(g_rom, len);
    else v3_init(g_rom, len);
    g_seq = 1;
    memset(g_last, 0xFF, sizeof g_last);
    return true;
}

void ios_v3_stop(void) { free(g_rom); g_rom = NULL; g_ura = false; }
bool ios_v3_running(void) { return g_rom != NULL; }

/* ---- sound (same scheme as ios_t18_compat.c) ---- */
#define RING 16384u
static int16_t s_ring[RING];
static volatile uint32_t s_w, s_r;
static int32_t s_last;
/* Audio thread: whether it waits for enough samples, and for how many samples
 * in a row the toy has been silent. */
static bool s_filling = true;
static uint32_t s_silent;
static bool s_live, s_capture;
static uint32_t s_rate = 48000, s_frac_us, s_speed = 1;
static double s_phase;
static uint32_t s_quiet_ms = 1000;
#define AMP 26000

/* How much an edge of the square bends the sample `t` (in turns) after or
 * before it: a PolyBLEP. Plain samples of a square can only change on a sample,
 * so the edges jitter, heard as a faint rough sound under the note that isn't in
 * tune with it. */
static double edge(double t, double turn) {
    if (t < turn) { t /= turn; return t + t - t * t - 1; }
    if (t > 1 - turn) { t = (t - 1) / turn; return t * t + t + t + 1; }
    return 0;
}

static void snd_render(uint32_t hz, uint32_t us) {
    s_frac_us += us * s_rate / s_speed;
    uint32_t n = s_frac_us / 1000000u; s_frac_us %= 1000000u;
    uint32_t w = s_w;
    double turn = (double)hz / s_rate;
    for (uint32_t i = 0; i < n; i++) {
        int16_t v = 0;
        if (hz) {
            double level = s_phase < 0.5 ? 1 : -1;
            if (turn < 0.25) level += edge(s_phase, turn) - edge(s_phase < 0.5 ? s_phase + 0.5 : s_phase - 0.5, turn);
            v = (int16_t)(level * AMP);
            s_phase += turn;
            if (s_phase >= 1.0) s_phase -= 1.0;
        }
        s_ring[w & (RING - 1)] = v; w++;
    }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_v3_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on;
    if (sample_rate) s_rate = sample_rate;
    s_filling = true; s_silent = 0;
    s_frac_us = 0; s_phase = 0; s_quiet_ms = 1000; s_speed = 1;
}
void ios_v3_sound_capture(bool on) { s_capture = on && s_live; }
void ios_v3_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_v3_sound_busy(void) { return s_live && s_quiet_ms < 200; }
/* After the audio thread was away (engine restarted): drop all but the
 * newest `keep` samples, so sound doesn't play late. */
void ios_v3_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - s_r > keep) s_r = w - keep;
}

/* The ring holds samples at the phone's own rate, handed over as they are.
 * `target` is how many to keep waiting between the emulator and the speaker.
 * Until Dec 2026 a short ring was made up for by playing 4-8% slower, which
 * bent the pitch of a note. Now the wait is only put right while the toy is
 * silent, so a tune always keeps its pitch (the same as ios_mix_sound_pull). */
uint32_t ios_v3_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE), have = w - s_r, frame = s_rate / 60;
    if (target < n + 2 * frame) target = n + 2 * frame; /* or a big chunk runs dry every time */
    if (target > RING / 2) target = RING / 2;
    if (have > RING * 3 / 4) { s_r = w - target; have = target; }
    if (s_silent > s_rate / 10) {
        /* too far behind: skip silence, never into the next note */
        while (have > target + frame && s_ring[s_r & (RING - 1)] == 0) { s_r++; have--; }
        if (have < target / 2) s_filling = true;
    }
    if (s_filling && have >= target) s_filling = false;
    uint32_t real = 0;
    for (uint32_t i = 0; i < n; i++) {
        if (!s_filling && have) {
            s_last = s_ring[s_r++ & (RING - 1)];
            have--; real++;
        } else {
            s_filling = true;
            s_last = (s_last * 255) / 256;
        }
        out[i] = (int16_t)s_last;
        s_silent = s_last ? 0 : s_silent + 1;
    }
    return real;
}

/* ---- running ---- */
/* The apps carry the bytes between two toys once per frame, so an answer comes
 * about 100 ms later than between real ones. A toy that has just sent a packet
 * asked again by then, talking over the answer. So it stands still for up to
 * this many frames after sending, until the answer comes (headless,
 * 2026-12-24: connections took 6.3 packets on average, now 4.9; 4 is the
 * least possible). */
#define LINK_WAIT_FRAMES 6
static int s_link_wait;
static bool s_link_sending;

static void type_frame(void);
void ios_v3_run_us(uint32_t us) {
    if (!g_rom) return;
    if (us < 20000) type_frame();   /* live frames only */
    if (s_link_wait > 0) {
        s_link_wait--;
        if (us < 20000) return;   /* live frames only, never catch-up */
    }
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

/* The player's own press ends a password being typed. */
void ios_v3_set_buttons(int mask) { s_typing = false; if (g_rom) v3_set_keys((uint32_t)mask & 7u); }
uint32_t ios_v3_tone_hz(void) { return g_rom ? v3_tone_hz() : 0; }

/* The attention icon (the last one) is lit. */
static bool icon_on(const uint8_t *v, int i) {
    const uint8_t *seg = g_ura ? URA_SEG[i] : ICO_SEG[i];
    return (v[seg[0]] >> seg[1]) & 1;
}

bool ios_v3_attention(void) {
    if (!g_rom) return false;
    int mode; const uint8_t *v = v3_vram(&mode);
    return mode == 2 || (mode == 1 && icon_on(v, IOS_V3_ICONS - 1));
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
            int k = g_ura ? ura_dot(y, x) : V3_LCD[y][x];
            now[y * IOS_V3_LCD_WIDTH + x] = (uint8_t)(mode == 2 || (mode == 1 && ((v[k >> 3] >> (k & 7)) & 1)));
        }
    for (int i = 0; i < IOS_V3_ICONS; i++)
        now[IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT + i] =
            (uint8_t)(mode == 2 || (mode == 1 && icon_on(v, i)));
    if (memcmp(now, g_last, sizeof now) != 0) { memcpy(g_last, now, sizeof now); g_seq++; }
    if (dots) memcpy(dots, now, IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT);
    if (icons) memcpy(icons, now + IOS_V3_LCD_WIDTH * IOS_V3_LCD_HEIGHT, IOS_V3_ICONS);
    return g_seq;
}

/* ---- infrared link ---- */
void ios_v3_link_give(const uint8_t *bytes, uint32_t n) {
    if (n) { s_link_wait = 0; s_link_sending = false; }
    if (g_rom && bytes && n) v3_ir_rx(bytes, (int)(n > 64 ? 64 : n));
}
uint32_t ios_v3_link_take(uint8_t *out, uint32_t max) {
    if (!g_rom || !out || !max) return 0;
    uint32_t n = (uint32_t)v3_ir_tx(out, (int)(max > 64 ? 64 : max));
    if (n) s_link_sending = true;
    else if (s_link_sending) { s_link_sending = false; s_link_wait = LINK_WAIT_FRAMES; }
    return n;
}

/* ---- clock and points (RAM addresses from upstream main.c) ---- */
static uint8_t *ram(uint32_t a) { return v3_ram() + (a - 0x40u); }

/* v16: confirmed by changing the date, AM/PM and minutes in setup.
 * Both models use separate decimal digits, except for hour and month. */
static uint8_t *clock_digits(void) { return ram(g_ura ? 0x80 : 0x81); }
static uint8_t *date_digits(void) { return ram(g_ura ? 0x140 : 0x13D); }

/* Found headless on 2026-12-24: turns on with the skull, and clearing it
 * takes the skull away. */
bool ios_v3_is_sick(void) {
    return g_rom && (ram(g_ura ? 0x6B : 0x6C)[0] & 1);
}

/* Three bytes the game fills in when the pet hatches and keeps for life (the
 * first two are the hours it gets up and goes to bed), all 0 in an egg.
 * Followed headless on V3 and Uratama, from the egg on and for days. */
bool ios_v3_take_hatched(void) {
    if (!g_rom) return false;
    int filled = !!*ram(0xC9) + !!*ram(0xCA) + !!*ram(0xCF);
    bool hatched = s_egg == 1 && filled == 3;
    if (filled == 3) s_egg = 0;
    else if (!filled && s_egg) s_egg = 1; /* nothing turns back into an egg */
    return hatched;
}

/* 1 baby, 2 child, 3 teen, 4 adult (followed headless for six days on the V3,
 * from baby to child on the Uratama). */
int ios_v3_stage(void) {
    int stage = g_rom ? *ram(0xCF) : 0;
    return stage <= 8 ? stage : 0;
}

bool ios_v3_set_time(int month, int day, int hour, int minute, int second) {
    if (!ios_v3_clock_running()) return false;   /* never set in the game: leave it */
    if (month < 1 || month > 12 || day < 1 || day > 31 || hour < 0 || hour > 23 ||
        minute < 0 || minute > 59 || second < 0 || second > 59) return false;
    uint8_t *t = clock_digits(), *d = date_digits();
    t[0] = second % 10; t[1] = second / 10;
    t[2] = minute % 10; t[3] = minute / 10;
    t[4] = hour % 12 ? hour % 12 : 12; t[5] = hour >= 12;
    d[0] = day % 10; d[1] = day / 10; d[2] = month;
    return true;
}

/* The owner name is 5 letters: RAM 0x394-0x398 and EEPROM 0x3F0-0x3F4
 * (measured 2026-11-29 by typing ABCDE on the toy's own USER NAME screen).
 * An earlier version wrote 3 letters from 0x396/0x3F2, i.e. into slots
 * 3-5, so a toy named "A" became "A SAL". Unused slots are 0, as the
 * toy leaves them. */
void ios_v3_set_owner_name(const uint8_t codes[5]) {
    if (!g_rom || g_ura || !codes) return;
    uint8_t *ee = v3_eeprom();
    for (int i = 0; i < 5; i++) { ram(0x394 + i)[0] = codes[i]; ee[0x3F0 + i] = codes[i]; }
}

void ios_v3_set_pet_name(const uint8_t codes[5]) {
    if (!g_rom || !codes) return;
    uint8_t *ee = v3_eeprom();
    const uint32_t drawn = g_ura ? 0x136 : 0x133;
    for (int i = 0; i < 5; i++) {
        uint8_t c = codes[i];
        ee[0x003 + i] = c;
        /* the drawn copy: 0x5n -> 0x050n, 0x6n -> 0x060n, none -> 0 */
        ram(drawn + 2 * i)[0] = c ? (uint8_t)(c & 0x0F) : 0;
        ram(drawn + 1 + 2 * i)[0] = c ? (uint8_t)(c >> 4) : 0;
    }
}

bool ios_v3_clock_running(void) {
    if (!g_rom) return false;
    // Uratama already displays 12 while stopped. Setup and Load both
    // turn on bit 2 of $6E when the game starts running. The other bits
    // are the game's own (bit 1 = the clock shows 24 hours).
    if (g_ura && !(ram(0x6E)[0] & 4)) return false;
    uint8_t h = clock_digits()[4];
    return h >= 1 && h <= 12;
}

void ios_v3_get_time(int out5[5]) {
    for (int i = 0; i < 5; i++) out5[i] = -1;
    if (!ios_v3_clock_running()) return;
    const uint8_t *t = clock_digits(), *d = date_digits();
    out5[0] = d[2]; out5[1] = d[0] + 10 * d[1];
    out5[2] = t[4] % 12 + (t[5] ? 12 : 0);
    out5[3] = t[2] + 10 * t[3]; out5[4] = t[0] + 10 * t[1];
}

/* Lowest digits first, two to a byte. The Uratama's spot measured headless
 * 2026-12-22 on its Status page; its limit is in its own add routine. */
int ios_v3_get_points(void) {
    if (!g_rom) return -1;
    const uint8_t *p = ram(g_ura ? 0x157 : 0x154);
    int n = 0;
    for (int i = g_ura ? 2 : 1; i >= 0; i--) n = n * 100 + (p[i] >> 4) * 10 + (p[i] & 15);
    return n;
}

void ios_v3_set_points(int n) {
    if (!g_rom) return;
    const int max = g_ura ? 99999 : 9999;   /* where each game stops counting */
    if (n < 0) n = 0;
    if (n > max) n = max;
    uint8_t *p = ram(g_ura ? 0x157 : 0x154);
    for (int i = 0; i < (g_ura ? 3 : 2); i++, n /= 100)
        p[i] = (uint8_t)((n / 10 % 10) << 4 | n % 10);
}

/* Happiness and hunger are 4 hearts each. An open call would still count as
 * ignored when its counters ran out, full hearts or not, so the two calls
 * for food and play end here as the game ends them. Addresses from Paramix
 * Studio's V3Emu. The Uratama's game has the same routine (stock 0xF58D, its
 * own 0x80F9) with everything below 0xA3 one byte lower. */
bool ios_v3_fill_hearts(void) {
    if (!g_rom) return false;
    const uint32_t low = g_ura ? 1 : 0;
    ram(0xA1 - low)[0] = 4;
    ram(0xA2 - low)[0] = 4;
    uint8_t *reasons = ram(0xC8), *bell = ram(0x6D - low);
    reasons[0] &= (uint8_t)~6u;                  /* unhappy 2, hungry 4 (1 = lights) */
    memset(ram(0xDC), 0x0F, 4);                  /* their counters; 0x0F = stopped */
    bool lights = reasons[0] & 1, scolding = ram(0x94 - low)[0] & 1, sick = ram(0xDB)[0] != 0x0F;
    if (!lights && !scolding && !sick) bell[0] &= (uint8_t)~1u;
    if (!sick && ram(0xDA)[0] == 0x0F && ram(0xE0)[0] == 0x0F && ram(0xE1)[0] == 0x0F) bell[0] &= 7;
    return true;
}

int ios_v3_pet_stats(void) {
    if (!ios_v3_stage()) return PET_STATS_NO_PET;
    const uint32_t low = g_ura ? 1 : 0;
    return pet_stats(ram(0xA2 - low)[0], 4, ram(0xA1 - low)[0], 4, -1);
}

/* ---- passwords (Connection V3's PASSWORD menu; Tamagotchi Town's codes) ----
 * Read from the game's own check (bank 12, 0x73F0) on 2026-12-31. The ten
 * digits, second half first, are a number of five bytes: kind, item, a free
 * byte, one that makes the five add up to 0, and which of two keys hides the
 * first four. Those are also mixed with the owner's name, five bits a letter,
 * so a password works for one name only. */
#define PW_ITEM 0x81          /* an ordinary password: no ticket or relative needed */
#define EE_OWNER 0x3F0

bool ios_v3_password(const uint8_t *eeprom, int item, char out[11]) {
    static const uint8_t KEY[2] = { 0x46, 0x2C };
    if (!eeprom || !out || item < 0 || item > 0xFF) return false;
    uint32_t name = 0;
    for (int i = 0; i < 5; i++) {
        uint8_t c = eeprom[EE_OWNER + i];
        name |= (uint32_t)((c >= 0x50 ? c - 0x50 : 0x1D) & 0x1F) << (5 * i);
    }
    /* Any free byte and either key will do: the ones that take the fewest
     * presses to type. */
    int fewest = 1000;
    for (int k = 0; k < 2; k++)
        for (int any = 0; any < 256; any++) {
            uint32_t sum = (uint32_t)(0 - (PW_ITEM + item + any + k)) & 0xFF;
            uint32_t low = (PW_ITEM | (uint32_t)item << 8 | (uint32_t)any << 16 | sum << 24) ^ name ^ KEY[k] * 0x01010101u;
            uint64_t n = low | (uint64_t)k << 32;
            char digits[10];
            int presses = 0;
            for (int i = 9; i >= 0; i--, n /= 10) { digits[i] = (char)('0' + n % 10); presses += (int)(n % 10); }
            if (presses >= fewest) continue;
            fewest = presses;
            memcpy(out, digits + 5, 5);
            memcpy(out + 5, digits, 5);
            out[10] = 0;
        }
    return true;
}

/* Types a password for the player: presses the toy's own buttons, choosing
 * each press by what the game shows ($71 is its screen, $75 the digit being
 * set, 0x3A9 on the digits), so it can start from any screen. */
enum { SCR_HOME = 0x00, SCR_REFUSED = 0x08, SCR_PASSWORD_ROW = 0x40, SCR_PASSWORD = 0x41, SCR_DIGITS = 0x42 };
#define GAME_ICON 3           /* its menu: GAME, ITEM, SHOP, PASSWORD, SOUVENIR
                                 * ($71: 0x01, 0x3C, 0x3F, 0x40, 0x3E) */
#define TYPE_HOLD 6           /* frames down, then up */
#define TYPE_GAP 8
#define TYPE_MAX_WAYS 40      /* presses to get there, or it gives up */
static uint8_t s_type[10];
static int s_type_frames, s_type_ways;

bool ios_v3_type_password(const char *digits) {
    if (!g_rom || g_ura || !digits || strlen(digits) != 10) return false;
    for (int i = 0; i < 10; i++) {
        if (digits[i] < '0' || digits[i] > '9') return false;
        s_type[i] = (uint8_t)(digits[i] - '0');
    }
    s_typing = true;
    s_type_frames = TYPE_GAP;
    s_type_ways = 0;
    v3_set_keys(0);
    return true;
}

/* The button to press now: 1 A, 2 B, 4 C. */
static uint32_t type_next(void) {
    uint8_t screen = ram(0x71)[0], at = ram(0x75)[0];
    if (screen == SCR_DIGITS && at < 10) {
        const uint8_t *typed = ram(0x3A9);
        if (memcmp(typed, s_type, at)) return 4;     /* it was half typed */
        if (typed[at] != s_type[at]) return 1;
        if (at == 9) s_typing = false;               /* the last press */
        return 2;
    }
    if (++s_type_ways > TYPE_MAX_WAYS) { s_typing = false; return 0; }
    /* The game says no: a pet that is asleep, sick or calling won't open it. */
    if (screen == SCR_REFUSED) { s_typing = false; return 0; }
    if (screen == SCR_PASSWORD || screen == SCR_PASSWORD_ROW) return 2;
    int mode; const uint8_t *v = v3_vram(&mode);
    /* $70: 1 while it shows the clock, which only B leaves (A there changes
     * it to 24 hours). */
    if (screen == SCR_HOME && ram(0x70)[0] == 1) return 2;
    if (!icon_on(v, GAME_ICON)) return screen == SCR_HOME ? 1 : 4;
    if (screen == SCR_HOME) return 2;
    return screen == 0x01 || screen == 0x3C || screen == 0x3F || screen == 0x3E ? 1 : 4;
}

/* Before each live frame. */
static void type_frame(void) {
    if (s_type_frames > 0 && --s_type_frames == TYPE_GAP) v3_set_keys(0);
    if (s_type_frames || !s_typing) return;
    uint32_t key = type_next();
    if (!key) return;
    v3_set_keys(key);
    s_type_frames = TYPE_HOLD + TYPE_GAP;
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
    if (!buf) return ee_size();
    if (len < ee_size()) return 0;
    memcpy(buf, v3_eeprom(), ee_size());
    return ee_size();
}

bool ios_v3_eeprom_load(const uint8_t *buf, uint32_t len) {
    if (!g_rom || !buf || len != ee_size()) return false;
    memcpy(v3_eeprom(), buf, ee_size());
    v3_reset();   /* keeps the EEPROM, starts the game from it */
    return true;
}

bool ios_v3_eeprom_dirty(bool clear) { return g_rom && v3_eeprom_dirty(clear ? 1 : 0); }
