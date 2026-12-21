/* Tomomix port: see include/ios_smart.h. Not upstream source (CREDITS.md). */
#include "ios_smart.h"
#include "smart.h"

#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <pthread.h>
static bool running;
static uint16_t g_last[IOS_SMART_LCD_SIDE * IOS_SMART_LCD_SIDE];
static uint32_t g_seq;
static bool skip_fades, fade_hold;

/* Time away (Dec 2026). The Smart never switches itself off and its pet
 * lives by the clock chip, so the gap is replayed like the m!x's: the game
 * runs with that clock CATCH_UP_MULT times faster than its CPU. It takes in
 * about one half-second tick per screen refresh (34.4 a second, see smart.c),
 * so 17x gives about one: on Raw EN the pet evolved on time at 17x and late
 * at 30x. owed is in 1/60 s; a replayed frame covers CATCH_UP_MULT of them.
 * Kept in the session (TMSMST02). */
#define CATCH_UP_MULT 17u
#define CATCH_UP_MAX (7u * 86400u * 60u)
static uint32_t owed;
static uint32_t fade_last, fade_ref, fade_steady, fade_frames;

#define CORE_RATE 44100u
#define FRAME_SAMPLES (CORE_RATE / 60u)

/* ---- sound ---- */
#define RING 16384u
static int16_t s_ring[RING];
static uint32_t s_w, s_r, s_rfrac;
static int32_t s_last;
static bool s_live, s_capture;
static uint32_t s_rate = 48000, s_speed = 1, s_frame_no, s_quiet_ms = 100000;

/* Level (Dec 2026): the SPU mix (MAME's headroom for 16 channels, then the
 * main volume) leaves the Smart's sounds around -40 dBFS, about 40 dB under
 * the other colour devices' beeps. Its output also sits on DC offsets that
 * jump when a channel starts or stops. So: a DC blocker (about 30 Hz), then
 * SOUND_GAIN (+36 dB, measured on Raw EN's menu sounds to land near the V3's
 * level), clamped. Both apps share this. */
#define SOUND_GAIN 64
static float s_dc_x, s_dc_y;
static void level_sound(int16_t *buf, uint32_t n) {
    for (uint32_t i = 0; i < n; i++) {
        float x = buf[i];
        s_dc_y = x - s_dc_x + 0.996f * s_dc_y;
        s_dc_x = x;
        float v = s_dc_y * SOUND_GAIN;
        buf[i] = (int16_t)(v > 32767.f ? 32767 : v < -32768.f ? -32768 : v);
    }
}

static void push_frame_sound(void) {
    int16_t buf[FRAME_SAMPLES];
    sm_audio(buf, FRAME_SAMPLES, CORE_RATE);
    bool loud = false;
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) if (buf[i] > 64 || buf[i] < -64) { loud = true; break; }
    level_sound(buf, FRAME_SAMPLES);
    if (loud) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms += 17;
    if (!s_capture) return;
    if (s_speed > 1 && (s_frame_no++ % s_speed) != 0) return;
    uint32_t w = s_w;
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) { s_ring[w & (RING - 1)] = buf[i]; w++; }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_smart_sound_live(bool on, uint32_t sample_rate) {
    s_dc_x = s_dc_y = 0;
    s_live = on; s_capture = on; s_speed = 1; s_frame_no = 0;
    if (sample_rate) s_rate = sample_rate;
    s_r = s_w = s_rfrac = 0; s_last = 0; s_quiet_ms = 100000;
}
void ios_smart_sound_capture(bool on) { s_capture = on && s_live; }
void ios_smart_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_smart_sound_busy(void) { return s_live && s_quiet_ms < 200; }
void ios_smart_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - s_r > keep) { s_r = w - keep; s_rfrac = 0; }
}

/* target is in output samples; the ring holds CORE_RATE samples. */
uint32_t ios_smart_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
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
/* The toy's screen is four touch pads, one per quarter. The host reports the
 * quarter under the finger as it moves; that pad is pressed while the finger
 * is on it, and only that one: two pads at once lose the stroke when petting.
 * A tap shorter than 12 frames is held for 12 after the finger lifts: the
 * firmware scans the pads in turn and misses shorter ones (as in
 * tamagotchi-libretro's core.c). */
static pthread_mutex_t touch_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t finger, last_quad; /* last_quad: the last quarter touched since the previous frame */
static uint8_t pad, pad_frames, home_frames; /* the pressed pad (quarter), for how long */
static bool home_down;
static uint32_t firmware_id;
static uint32_t fingerprint(const uint8_t *data, uint32_t n) {
    uint32_t h = 2166136261u;
    for (uint32_t i = 0; i < n; i++) h = (h ^ data[i]) * 16777619u;
    return h;
}

void ios_smart_touch(int quad) {
    if (quad < 0 || quad > 4) return;
    pthread_mutex_lock(&touch_lock);
    finger = (uint8_t)quad;
    if (quad) last_quad = (uint8_t)quad;
    pthread_mutex_unlock(&touch_lock);
}

void ios_smart_set_buttons(int mask) {
    if ((mask & 2) && !home_down) home_frames = 12;
    home_down = (mask & 2) != 0;
}

static void step_input(void) {
    pthread_mutex_lock(&touch_lock);
    uint8_t q = finger ? finger : last_quad; /* a tap that came and went within a frame still counts */
    last_quad = 0;
    pthread_mutex_unlock(&touch_lock);
    if (q) {
        if (q != pad) { pad = q; pad_frames = 0; }
        if (pad_frames < 255) pad_frames++;
    } else if (pad && pad_frames < 12) {
        pad_frames++;
    } else {
        pad = 0;
    }
    sm_set_input(pad ? 1u << (pad - 1) : 0, home_down || home_frames);
    if (home_frames) home_frames--;
}

bool ios_smart_start(const uint8_t *rom, uint32_t len) {
    ios_smart_stop();
    if (!rom || len != IOS_SMART_ROM_SIZE || !sm_probe(rom, len) || !sm_init(rom, len)) return false;
    if (!sm_boot_ok()) { sm_deinit(); return false; }
    firmware_id = fingerprint(rom, len);
    sm_set_wall(0);
    memset(g_last, 0, sizeof g_last);
    g_seq++;
    running = true;
    return true;
}

void ios_smart_stop(void) {
    if (running) { sm_set_rtc_mult(1); sm_deinit(); }
    running = false;
    pthread_mutex_lock(&touch_lock);
    finger = last_quad = 0;
    pthread_mutex_unlock(&touch_lock);
    pad = pad_frames = 0;
    fade_hold = false;
    fade_last = 0;
    owed = 0;
    home_frames = 0;
    home_down = false;
}

/* Skip fades (a setting): the game fades the screen out and back in by
 * darkening its palette around every scene change. When the picture dims, keep
 * showing the last one, run the toy up to 4x (sound of one frame in 4) until
 * the new scene has settled, then show that. A scene that really stays dark
 * (lights off) is shown after half a second. */
static uint32_t brightness(const uint16_t *fb) {
    uint32_t sum = 0;
    for (uint32_t i = 0; i < IOS_SMART_LCD_SIDE * IOS_SMART_LCD_SIDE; i += 7) {
        uint16_t p = fb[i];
        sum += ((p >> 11) & 31) + ((p >> 6) & 31) + (p & 31);
    }
    return sum;
}
static void fade_step(void) {
    uint32_t b = brightness(sm_frame());
    if (!skip_fades) {
        fade_hold = false;
    } else if (!fade_hold) {
        if (fade_last > 2000 && b * 20 < fade_last * 19) {
            fade_hold = true;
            fade_ref = fade_last;
            fade_steady = fade_frames = 0;
        }
    } else {
        uint32_t d = b > fade_last ? b - fade_last : fade_last - b;
        fade_steady = d <= fade_last / 64 + 1 ? fade_steady + 1 : 0;
        fade_frames++;
        if ((fade_steady >= 2 && b * 2 >= fade_ref) || fade_steady >= 30 || fade_frames >= 300)
            fade_hold = false;
    }
    fade_last = b;
}

void ios_smart_skip_fades(bool on) { skip_fades = on; }

/* One frame of time away: clock fast, sound dropped. */
static void replay_frame(void) {
    int16_t buf[FRAME_SAMPLES];
    sm_set_rtc_mult(CATCH_UP_MULT);
    step_input();
    sm_run_frame();
    sm_audio(buf, FRAME_SAMPLES, CORE_RATE);
    owed = owed > CATCH_UP_MULT ? owed - CATCH_UP_MULT : 0;
    if (!owed) sm_set_rtc_mult(1);
}

uint32_t ios_smart_run_frames(uint32_t frames, uint32_t max_ms) {
    if (!running) return 0;
    clock_t start = clock();
    uint32_t done = 0;
    /* Catch-up pass (no time limit): only replay, and those frames count. */
    if (owed && !max_ms) {
        while (owed && done < frames) { replay_frame(); done++; }
        return done;
    }
    /* Live play with time still owed: the whole budget replays (the app
     * shows "Catching up" with a percent and keeps the buttons off), and
     * no live frame runs until it's done. Replayed frames are not live time. */
    while (owed && (uint64_t)(clock() - start) * 1000u / CLOCKS_PER_SEC < max_ms) replay_frame();
    if (owed) return 0;
    sm_set_rtc_mult(1);
    for (uint32_t asked = 0; asked < frames; asked++) {
        /* While a fade is hidden, up to 3 more frames, without their sound. */
        for (int extra = 0; extra < 4; extra++) {
            step_input();
            sm_run_frame();
            done++;
            if (extra == 0) push_frame_sound();
            fade_step();
            if (!fade_hold) break;
        }
        if (max_ms && (uint64_t)(clock() - start) * 1000u / CLOCKS_PER_SEC >= max_ms) break;
    }
    return done;
}

uint32_t ios_smart_get_frame_rgba(uint8_t *out) {
    if (!running) return g_seq;
    const uint16_t *fb = sm_frame();
    if (!fade_hold && memcmp(fb, g_last, sizeof g_last) != 0) {
        memcpy(g_last, fb, sizeof g_last);
        g_seq++;
    }
    if (out) {
        for (uint32_t i = 0; i < IOS_SMART_LCD_SIDE * IOS_SMART_LCD_SIDE; i++) {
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

/* Snapshots freeze the RTC at zero host time. Only the gap supplied by
 * Tomomix advances it, replayed by run_frames, so pausing works even across
 * app launches. */
void ios_smart_catch_up(int64_t seconds) {
    if (!running || seconds <= 0) return;
    uint64_t t = (uint64_t)owed + (uint64_t)seconds * 60u;
    owed = t > CATCH_UP_MAX ? CATCH_UP_MAX : (uint32_t)t;
}
bool ios_smart_catching_up(void) { return running && owed; }
int64_t ios_smart_owed_seconds(void) { return running ? (int64_t)(owed / 60u) : 0; }

#define LCD_BYTES (SM_LCD_W * SM_LCD_H * 2u)
#define PREFIX 16u
/* Tag, firmware fingerprint and payload checksum. Sessions and flash
 * sectors are specific to the exact firmware imported by the player. */
static void stamp(uint8_t *buf, uint32_t n, const char *tag) {
    memcpy(buf, tag, 8);
    memcpy(buf + 8, &firmware_id, 4);
    uint32_t check = fingerprint(buf + PREFIX, n - PREFIX);
    memcpy(buf + 12, &check, 4);
}
static bool valid(const uint8_t *buf, uint32_t n, const char *tag, uint32_t expected) {
    if (!buf || n < PREFIX || memcmp(buf, tag, 8) || memcmp(buf + 8, &expected, 4)) return false;
    uint32_t check = fingerprint(buf + PREFIX, n - PREFIX);
    return !memcmp(buf + 12, &check, 4);
}

bool ios_smart_validate_save(const uint8_t *rom, uint32_t rom_len,
                             const uint8_t *game, uint32_t game_len,
                             const uint8_t *state, uint32_t state_len) {
    if (!rom || rom_len != IOS_SMART_ROM_SIZE || game_len < PREFIX + 276) return false;
    uint32_t id = fingerprint(rom, rom_len);
    if (!valid(game, game_len, "TMSMGM01", id) || memcmp(game + PREFIX, "SMSAVE01", 8)) return false;
    uint32_t sectors;
    memcpy(&sectors, game + PREFIX + 8, 4);
    if (sectors > IOS_SMART_ROM_SIZE / 4096) return false;
    uint32_t pos = PREFIX + 276;
    for (uint32_t i = 0; i < sectors; i++) {
        uint32_t sector;
        if (pos + 4 > game_len) return false;
        memcpy(&sector, game + pos, 4);
        if ((sector & 0x7fffffffu) >= IOS_SMART_ROM_SIZE / 4096) return false;
        pos += 4 + ((sector >> 31) ? 0 : 4096);
    }
    if (pos != game_len) return false;
    uint32_t core = PREFIX + LCD_BYTES + (uint32_t)sm_state_size();
    return state_len == 0 || (state_len == core && valid(state, state_len, "TMSMST01", id))
        || (state_len == core + 4 && valid(state, state_len, "TMSMST02", id));
}

/* TMSMST02 = TMSMST01 + the time still owed (4 bytes, 1/60 s) at the end. */
uint32_t ios_smart_save_state(uint8_t *buf, uint32_t len) {
    if (!running) return 0;
    uint32_t core = PREFIX + LCD_BYTES + (uint32_t)sm_state_size(), n = core + 4;
    if (!buf) return n;
    if (len < n) return 0;
    memcpy(buf + PREFIX, sm_frame(), LCD_BYTES);
    sm_state_save(buf + PREFIX + LCD_BYTES);
    memcpy(buf + core, &owed, 4);
    stamp(buf, n, "TMSMST02");
    return n;
}

bool ios_smart_load_state(const uint8_t *buf, uint32_t len) {
    if (!running) return false;
    uint32_t core = PREFIX + LCD_BYTES + (uint32_t)sm_state_size(), left = 0;
    if (len == core + 4 && valid(buf, len, "TMSMST02", firmware_id)) memcpy(&left, buf + core, 4);
    else if (len != core || !valid(buf, len, "TMSMST01", firmware_id)) return false;
    sm_set_rtc_mult(1);
    if (!sm_state_load(buf + PREFIX + LCD_BYTES, core - PREFIX - LCD_BYTES)) return false;
    owed = left > CATCH_UP_MAX ? CATCH_UP_MAX : left;
    sm_restore_lcd(buf + PREFIX);
    sm_set_wall(0);
    g_seq++;
    return true;
}

uint32_t ios_smart_save_game(uint8_t *buf, uint32_t len) {
    if (!running) return 0;
    uint32_t n = PREFIX + (uint32_t)sm_save_size();
    if (!buf) return n;
    if (len < n) return 0;
    sm_save(buf + PREFIX);
    stamp(buf, n, "TMSMGM01");
    return n;
}

bool ios_smart_load_game(const uint8_t *buf, uint32_t len) {
    if (!running || !valid(buf, len, "TMSMGM01", firmware_id) || !sm_load_save(buf + PREFIX, len - PREFIX)) return false;
    sm_reset();
    sm_set_wall(0);
    g_seq++;
    return true;
}
