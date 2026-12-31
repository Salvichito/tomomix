#include "two_copies.h" /* first: two of these toys can run at once */
/* Tomomix port: see include/ios_mix.h. Not upstream source (CREDITS.md). */
#include "ios_mix.h"
#include "pet_stats.h"
#include "colour.h"
#include "call_melody.h"
#include "call_news.h"

#include <stdlib.h>
#include <string.h>
#include <time.h>

static uint8_t *g_rom;
static uint32_t g_len;
static uint16_t g_last[IOS_MIX_LCD_SIDE * IOS_MIX_LCD_SIDE];
static uint32_t g_seq;

#define FRAME_CYCLES (CO_FCLK / 60u)
#define CORE_RATE 44100u

/* ---- sound ---- */
#define RING 16384u
static int16_t s_ring[RING];
static uint32_t s_w, s_r;
static int32_t s_last;
/* Audio thread: whether it waits for enough samples, and for how many samples
 * in a row the toy has been silent. */
static bool s_filling = true;
static uint32_t s_silent;
static bool s_live, s_capture;
static uint32_t s_rate = 48000, s_speed = 1, s_frame_no, s_quiet_ms = 100000;

static void push_frame_sound(void) {
    int16_t buf[4096];
    uint32_t n = (uint32_t)co_audio_take(buf, sizeof buf / sizeof *buf); /* s_rate / 60, give or take one */
    bool loud = false;
    for (uint32_t i = 0; i < n; i++) if (buf[i] > 64 || buf[i] < -64) { loud = true; break; }
    /* Level (Dec 2026): colour.c draws the m!x piezo square at +-0x1800,
     * 12.5 dB under the V3 core's 26000; x4 (+-0x6000) brings it level with
     * the other colour devices. Both apps share this. */
    for (uint32_t i = 0; i < n; i++) buf[i] = (int16_t)(buf[i] * 4);
    if (loud) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms += 17;
    if (!s_capture) return;
    if (s_speed > 1 && (s_frame_no++ % s_speed) != 0) return;
    uint32_t w = s_w;
    for (uint32_t i = 0; i < n; i++) { s_ring[w & (RING - 1)] = buf[i]; w++; }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_mix_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on;
    if (sample_rate) s_rate = sample_rate;
    co_audio_rate(s_rate);
    s_r = s_w = 0; s_last = 0; s_quiet_ms = 100000;
    s_filling = true; s_silent = 0;
}
void ios_mix_sound_capture(bool on) { s_capture = on && s_live; }
void ios_mix_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_mix_sound_busy(void) { return s_live && s_quiet_ms < 200; }
void ios_mix_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - s_r > keep) s_r = w - keep;
}

/* The ring holds samples at the phone's own rate, handed over as they are.
 * `target` is how many to keep waiting between the emulator and the speaker.
 * Until Dec 2026 a short ring was made up for by playing 4-8% slower, which
 * bent the pitch of the notes, on and off within one note. Now the wait is only
 * put right while the toy is silent, so a tune always keeps its pitch. */
uint32_t ios_mix_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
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

/* Connect: see ios_mix_link_enable. */
static bool g_linked;

/* Stay awake: see wake_before_frame. */
static unsigned g_host_mask;
static int g_wake_hold, g_wake_rest;
static int g_dark; /* live frames with the panel off, after one with it on */

/* Call alerts: see call_melody.h. */
static CallMelody g_melody;
static bool g_called;
bool ios_mix_take_call(void) { bool c = g_called; g_called = false; return c; }
static CallNews g_news;
static int g_newest;
static double g_news_secs;
int ios_mix_take_news(void) { int n = g_newest; g_newest = CALL_NONE; g_called = false; return n; }

/* Speed (a setting): only the toy's clock runs faster. The m!x lives by its
 * clock chip's one-second interrupt, so each live frame owes it the extra
 * seconds and they arrive as in catch-up, whenever the CPU rests; animation,
 * buttons and sound keep their pace. What it can't take in within
 * about a second (a busy screen) is dropped, so the clock doesn't race on
 * after Speed is back at 1x. */
static uint32_t g_speed = 1, g_speed_acc; /* acc in 1/60 s */
void ios_mix_set_speed(uint32_t k) { g_speed = k < 1 ? 1 : (k > 60 ? 60 : k); }
static void speed_before_frame(void) {
    if (g_linked) { g_speed_acc = 0; return; } /* both toys keep the same time */
    g_speed_acc += g_speed - 1;
    uint32_t extra = g_speed_acc / 60;
    g_speed_acc %= 60;
    if (extra && co_owed() <= g_speed) co_catch_up((int64_t)co_owed() + extra);
}

/* ---- the pet's data ----
 * The m!x keeps it in the same block as the Meets/On (ios_t18_fill_hearts),
 * but the block's place in RAM differs between versions of the firmware. It is
 * read from the routine that adds affection, which is the same code in all of
 * them (checked on Spacy, Melody Pink, Dream Purple, Sanrio and the 20th
 * Anniversary):
 *     ld r5,PARAM / ld.ub r4,[r5+0x11] / add r0,r4 / st.b [r5+0x11],r0 /
 *     zx.b r4,r0 / cmp r4,r6
 * with PARAM's upper bits in an ext prefix. */
static uint32_t g_param; /* 0 = not found */

static uint16_t rom16(uint32_t at) { return (uint16_t)(g_rom[at] | g_rom[at + 1] << 8); }

static uint32_t find_param(void) {
    static const uint16_t rest[] = { 0xC011, 0x2454, 0x2240, 0xC011, 0x3450, 0xA504, 0x2A64 };
    uint32_t found = 0;
    for (uint32_t at = 0; at + 4 + sizeof rest <= g_len; at += 2) {
        uint16_t ext = rom16(at), ld = rom16(at + 2);
        if ((ext & 0xE000) != 0xC000 || (ld & 0xFC0F) != 0x6C05) continue;
        unsigned i = 0;
        while (i < sizeof rest / sizeof *rest && rom16(at + 4 + 2 * i) == rest[i]) i++;
        if (i < sizeof rest / sizeof *rest) continue;
        uint32_t param = (uint32_t)(ext & 0x1FFF) << 6 | ((ld >> 4) & 63);
        if (found && found != param) return 0;
        found = param;
    }
    return found;
}

#define PET_HUNGER 0x05       /* 0-6 */
#define PET_HUNGER_TIME 0x06  /* 2 bytes: minutes since it last went down */
#define PET_HUNGRY_LEFT 0x09  /* minutes left to answer the call for food */
#define PET_CALLS 0x0C        /* 1 hungry, 2 unhappy, 8 another one */
#define PET_LOVE 0x11         /* 0-100, up to 30 before it is a teen */
#define PET_UNHAPPY_LEFT 0x13
#define PET_MISTAKES 0x14
#define PET_FLAGS 0x16        /* 1 = sick (it doesn't ring for that), 0x10 = gone */
#define PET_POINTS 0x20       /* 4 bytes */
#define PET_STAGE 0x52        /* 0 egg, 4 teen */
#define PET_OWNER 0x7A        /* 18 bytes */

static uint8_t pet(uint32_t off) { return co_test_peek(g_param + off); }
static void set_pet(uint32_t off, uint8_t v) { co_test_poke(g_param + off, v); }

bool ios_mix_fill_hearts(void) {
    if (!g_rom || !g_param) return false;
    unsigned stage = pet(PET_STAGE);
    if (stage < 1 || stage > 8 || (pet(PET_FLAGS) & 0x10)) return false;
    uint8_t full = stage >= 4 ? 100 : 30;
    if (pet(PET_HUNGER) < 6) set_pet(PET_HUNGER, 6);
    set_pet(PET_HUNGER_TIME, 0);
    set_pet(PET_HUNGER_TIME + 1, 0);
    if (pet(PET_LOVE) < full) set_pet(PET_LOVE, full);
    /* A call left open would count as ignored when its minutes ran out. */
    set_pet(PET_CALLS, pet(PET_CALLS) & (uint8_t)~3u);
    set_pet(PET_HUNGRY_LEFT, 0);
    set_pet(PET_UNHAPPY_LEFT, 0);
    return true;
}

/* Care mistakes: where the Meets/On keep them (TamaNest), the block being the same. */
int ios_mix_pet_stats(void) {
    if (!g_rom || !g_param) return PET_STATS_NO_PET;
    unsigned stage = pet(PET_STAGE);
    if (stage > 8) return PET_STATS_UNREADABLE;
    if (!stage || (pet(PET_FLAGS) & 0x10)) return PET_STATS_NO_PET;
    return pet_stats(pet(PET_HUNGER), 6, pet(PET_LOVE), stage >= 4 ? 100 : 30, pet(PET_MISTAKES));
}

bool ios_mix_set_points(int value) {
    if (!g_rom || !g_param) return false;
    if (value < 0) value = 0;
    if (value > 99999) value = 99999;
    for (uint32_t i = 0; i < 4; i++) set_pet(PET_POINTS + i, (uint8_t)((uint32_t)value >> (8 * i)));
    return true;
}

bool ios_mix_set_owner_name(const uint8_t *pairs, uint32_t len) {
    if (!g_rom || !g_param || !pairs || len != 18 || pet(PET_OWNER) != 4) return false;
    for (uint32_t i = 0; i < 18; i++) set_pet(PET_OWNER + i, pairs[i]);
    return true;
}

int ios_mix_stage(void) {
    if (!g_rom || !g_param || (pet(PET_FLAGS) & 0x10)) return 0;
    int stage = pet(PET_STAGE);
    return stage <= 8 ? stage : 0;
}

/* After every frame of a catch-up. */
static void look_for_news(bool rang) {
    int open = -1;
    unsigned stage = g_param ? pet(PET_STAGE) : 0xFF;
    if (stage <= 8) open = (pet(PET_CALLS) & 0x0B) | (stage ? CALL_HATCHED : 0) | ((pet(PET_FLAGS) & 1) ? CALL_SICK : 0);
    int n = call_news(&g_news, open, rang, g_news_secs += 1 / 60.0);
    if (n > g_newest) g_newest = n;
}

static bool g_owed_counted; /* see ios_mix_catch_up */

bool ios_mix_start(const uint8_t *rom, uint32_t len) {
    ios_mix_stop();
    if (!ios_mix_is_firmware(rom, len)) return false;
    g_rom = malloc(len);
    if (!g_rom) return false;
    memcpy(g_rom, rom, len);
    g_len = len;
    if (!co_init(g_rom, g_len)) { free(g_rom); g_rom = NULL; return false; }
    g_param = find_param();
    co_set_wall((time_t)time(NULL));
    memset(g_last, 0, sizeof g_last);
    g_host_mask = 0; g_wake_hold = g_wake_rest = 0;
    g_owed_counted = true;
    g_dark = 1000;
    memset(&g_melody, 0, sizeof g_melody);
    g_called = false;
    memset(&g_news, 0, sizeof g_news);
    g_newest = CALL_NONE;
    g_speed_acc = 0;
    g_seq++;
    return true;
}

/* Connect: colour.c models the infrared port and how two m!x hear each other;
 * here the other one is on another phone and the hosts carry its bytes. */
void ios_mix_link_enable(bool on) {
    g_linked = on && g_rom;
    co_host_link(g_linked);
}
void ios_mix_link_plain(bool on) { co_host_plain(on); }
void ios_mix_link_give(const uint8_t *events, uint32_t len) {
    if (!g_linked) return;
    co_host_frame();
    if (events) co_host_give(events, len);
}
uint32_t ios_mix_link_take(uint8_t *out, uint32_t max) {
    return g_linked && out ? (uint32_t)co_host_take(out, max) : 0;
}

void ios_mix_stop(void) {
    g_linked = false;
    if (!g_rom) return;
    co_deinit();
    free(g_rom);
    g_rom = NULL;
    g_len = 0;
}

bool ios_mix_running(void) { return g_rom != NULL; }

void ios_mix_set_wall(int64_t local_epoch) { if (g_rom) co_set_wall((time_t)local_epoch); }

/* The m!x reads the time from its clock chip and ages by its ticks, so
 * setting the chip is all its own clock menu does. */
void ios_mix_set_clock(int64_t local_epoch) { if (g_rom) co_set_clock(local_epoch - (int64_t)co_owed()); }

/* Stay awake (Salvador, Dec 2026): in live play, the moment the m!x turns
 * its panel off to sleep, C is pressed for 9 frames. With the panel off a
 * press only wakes it, so nothing is chosen, and the pet keeps moving. Then
 * 2 s before another try. Same as the color devices (EmulatorEngine.runLoop,
 * fam_ctama.c). Never during catch-up, which replays the toy as it was.
 * It dozes off after 30 of its own seconds, half a second at 60x Speed, so
 * with Speed the next try comes sooner. The panel is back within a frame or
 * two; the last picture stays up meanwhile instead of a black flash. */
#define WAKE_REST 120
#define WAKE_REST_MIN 12
#define DARK_SHOWN 15 /* frames with the panel off before the screen shows it */

void ios_mix_set_buttons(int mask) {
    if (!g_rom) return;
    g_host_mask = (unsigned)mask & 7u;
    co_set_buttons(g_host_mask | (g_wake_hold ? 4u : 0u));
}

static void wake_before_frame(void) {
    if (g_linked) return; /* a C press would leave the connection screen */
    if (!g_host_mask && !co_display_on() && !g_wake_hold && !g_wake_rest) {
        g_wake_hold = 9;
        co_set_buttons(4u);
    }
}

static void wake_after_frame(void) {
    if (g_wake_hold) {
        if (--g_wake_hold == 0) {
            g_wake_rest = WAKE_REST / (int)g_speed;
            if (g_wake_rest < WAKE_REST_MIN) g_wake_rest = WAKE_REST_MIN;
            co_set_buttons(g_host_mask);
        }
    } else if (g_wake_rest) {
        g_wake_rest--;
    }
    if (co_display_on()) g_dark = 0;
    else if (g_dark < DARK_SHOWN) g_dark++;
}

uint32_t ios_mix_run_frames(uint32_t frames, uint32_t max_ms) {
    if (!g_rom) return 0;
    clock_t start = clock();
    uint32_t done = 0;
    while (done < frames) {
        if (max_ms) { wake_before_frame(); speed_before_frame(); }
        co_run(FRAME_CYCLES);
        bool rang = call_melody(&g_melody, (float)co_tone_hz());
        if (rang) g_called = true;
        if (!max_ms) look_for_news(rang);
        if (max_ms) wake_after_frame();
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
    bool dozing = !co_display_on() && g_dark < DARK_SHOWN;
    if (!dozing && memcmp(fb, g_last, sizeof g_last) != 0) {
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

/* For a still picture of a saved pet (Devices drawer, widget, paused page):
 * left alone, the m!x turns its panel off, and the picture would be black.
 * Wakes this (throwaway) core as live play does, with C while the panel is
 * off, and gives it up to 2 s to draw. Never call it on a core whose state
 * will be saved afterwards. */
bool ios_mix_draw_for_peek(void) {
    if (!g_rom) return false;
    for (int i = 0; i < 120; i++) {
        bool lit = false;
        if (co_display_on()) {
            const uint16_t *fb = co_frame();
            for (uint32_t p = 1; p < IOS_MIX_LCD_SIDE * IOS_MIX_LCD_SIDE && !lit; p++) lit = fb[p] != fb[0];
        }
        if (lit && i % 30 >= 9) { co_set_buttons(0); return true; }
        if (i == 0 && lit) return true;
        co_set_buttons(!co_display_on() && i % 30 < 9 ? 4u : 0u);
        co_run(FRAME_CYCLES);
        co_audio(NULL, 0, CORE_RATE);
    }
    co_set_buttons(0);
    return false;
}

/* Time the app already counts as lived can still be owed inside the session
 * (ios_mix_catch_up_end), so new time away is added to it. Saves from before
 * Dec 2026 don't tell that apart from time the app still counts itself:
 * theirs is replaced, as it was then. */
#define OWED_TAG 0x4445574Fu /* "OWED", the last 4 bytes of a save */
#define OWED_MAX (7 * 86400) /* co_catch_up's cap */
static int64_t g_away, g_owed_before;

void ios_mix_catch_up(int64_t seconds) {
    if (!g_rom || seconds <= 0) return;
    g_owed_before = g_owed_counted ? (int64_t)co_owed() : 0;
    g_away = seconds;
    g_owed_counted = true;
    co_catch_up(g_owed_before + seconds);
}

int64_t ios_mix_catch_up_end(bool looking_ahead) {
    int64_t left = ios_mix_owed_seconds();
    if (!left) return g_away; /* past the cap, the rest is skipped */
    int64_t total = g_owed_before + g_away, away = g_away < OWED_MAX ? g_away : OWED_MAX;
    if (total > OWED_MAX) total = OWED_MAX;
    int64_t before = total - away, replayed = total - left, done;
    if (looking_ahead) done = replayed > before ? replayed - before : 0;
    else if (replayed > 0) done = replayed < away ? replayed : away;
    else done = away;
    /* What the app goes on counting isn't owed here too. */
    co_catch_up(left - (away - done));
    return done;
}

bool ios_mix_catching_up(void) { return g_rom && co_catching_up(); }
int64_t ios_mix_owed_seconds(void) { return g_rom ? (int64_t)co_owed() : 0; }

uint32_t ios_mix_save_state(uint8_t *buf, uint32_t len) {
    if (!g_rom) return 0;
    size_t n = co_state_size();
    if (!buf) return (uint32_t)n + 4;
    if (len < n + 4) return 0;
    co_state_save(buf);
    uint32_t tag = g_owed_counted ? OWED_TAG : 0;
    memcpy(buf + n, &tag, 4);
    return (uint32_t)n + 4;
}

bool ios_mix_load_state(const uint8_t *buf, uint32_t len) {
    if (!g_rom || !buf || !len) return false;
    if (!co_state_load(buf, len)) return false;
    uint32_t tag = 0;
    if (len >= 4) memcpy(&tag, buf + len - 4, 4);
    g_owed_counted = tag == OWED_TAG;
    memset(&g_news, 0, sizeof g_news);
    look_for_news(false);
    g_dark = 1000;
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
