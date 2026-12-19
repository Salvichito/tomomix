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
    sm_audio(buf, FRAME_SAMPLES, CORE_RATE);
    bool loud = false;
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) if (buf[i] > 64 || buf[i] < -64) { loud = true; break; }
    if (loud) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms += 17;
    if (!s_capture) return;
    if (s_speed > 1 && (s_frame_no++ % s_speed) != 0) return;
    uint32_t w = s_w;
    for (uint32_t i = 0; i < FRAME_SAMPLES; i++) { s_ring[w & (RING - 1)] = buf[i]; w++; }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_smart_sound_live(bool on, uint32_t sample_rate) {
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
/* The same input sequencer runs on iOS and Android. The host only reports
 * completed gestures. Lengths are in emulated frames, including at 2x.
 * Never send a speculative tap when a swipe begins. */
static pthread_mutex_t queue_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t queue[4], queued, active, age, home_frames;
static uint8_t hold_quad, hold_frames; /* a finger resting on a corner */
static bool home_down;
static uint32_t firmware_id;
static uint32_t fingerprint(const uint8_t *data, uint32_t n) {
    uint32_t h = 2166136261u;
    for (uint32_t i = 0; i < n; i++) h = (h ^ data[i]) * 16777619u;
    return h;
}

/* 1..4 tap a corner, 5..8 swipe, 9..12 finger down and held on a corner,
 * 13 finger up. */
void ios_smart_gesture(int gesture) {
    if (gesture < 1 || gesture > 13) return;
    pthread_mutex_lock(&queue_lock);
    if (gesture >= 9) {
        hold_quad = gesture == 13 ? 0 : (uint8_t)(gesture - 8);
        if (hold_quad) hold_frames = 0;
    } else if (queued < sizeof queue) {
        queue[queued++] = (uint8_t)gesture;
    }
    pthread_mutex_unlock(&queue_lock);
}

void ios_smart_set_buttons(int mask) {
    if ((mask & 2) && !home_down) home_frames = 12;
    home_down = (mask & 2) != 0;
}

/* Same timings as tamagotchi-libretro's core.c. The firmware scans the pads
 * in turn and misses a touch shorter than about 10 frames, so a tap is held
 * for 12. A swipe is 4 frames on the first pad, one frame off, then 16 on
 * the second: a longer first contact is taken as a tap. */
static void step_input(void) {
    unsigned pads = 0;
    pthread_mutex_lock(&queue_lock);
    uint8_t q = hold_quad;
    if (!active && !q && !hold_frames && queued) {
        active = queue[0];
        queued--;
        memmove(queue, queue + 1, queued);
        age = 0;
    }
    pthread_mutex_unlock(&queue_lock);
    if (q || hold_frames) {
        /* Held while the finger is down, and at least 12 frames in all. */
        static uint8_t last_quad;
        if (q) last_quad = q;
        pads = 1u << (last_quad - 1);
        if (hold_frames < 255) hold_frames++;
        if (!q && hold_frames >= 12) hold_frames = 0;
    } else if (active) {
        if (active <= 4) {
            if (age < 12) pads = 1u << (active - 1);
            if (++age >= 18) active = 0;
        } else {
            static const uint8_t from[] = {1, 2, 2, 8}, to[] = {2, 1, 8, 2};
            if (age < 4) pads = from[active - 5];
            else if (age >= 5 && age < 21) pads = to[active - 5];
            if (++age >= 27) active = 0;
        }
    }
    sm_set_input(pads, home_down || home_frames);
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
    if (running) sm_deinit();
    running = false;
    pthread_mutex_lock(&queue_lock);
    queued = active = age = home_frames = hold_quad = hold_frames = 0;
    home_down = false;
    pthread_mutex_unlock(&queue_lock);
}

uint32_t ios_smart_run_frames(uint32_t frames, uint32_t max_ms) {
    if (!running) return 0;
    clock_t start = clock();
    uint32_t done = 0;
    while (done < frames) {
        step_input();
        sm_run_frame();
        done++;
        push_frame_sound();
        if (max_ms && (uint64_t)(clock() - start) * 1000u / CLOCKS_PER_SEC >= max_ms) break;
    }
    return done;
}

uint32_t ios_smart_get_frame_rgba(uint8_t *out) {
    if (!running) return g_seq;
    const uint16_t *fb = sm_frame();
    if (memcmp(fb, g_last, sizeof g_last) != 0) {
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
 * Tomomix advances it, so pausing works even across app launches. */
void ios_smart_catch_up(int64_t seconds) {
    if (running && seconds > 0) sm_set_wall(seconds);
}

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
    return state_len == 0 || (state_len == PREFIX + LCD_BYTES + sm_state_size()
        && valid(state, state_len, "TMSMST01", id));
}

uint32_t ios_smart_save_state(uint8_t *buf, uint32_t len) {
    if (!running) return 0;
    uint32_t n = PREFIX + LCD_BYTES + (uint32_t)sm_state_size();
    if (!buf) return n;
    if (len < n) return 0;
    memcpy(buf + PREFIX, sm_frame(), LCD_BYTES);
    sm_state_save(buf + PREFIX + LCD_BYTES);
    stamp(buf, n, "TMSMST01");
    return n;
}

bool ios_smart_load_state(const uint8_t *buf, uint32_t len) {
    if (!running || len != ios_smart_save_state(NULL, 0) || !valid(buf, len, "TMSMST01", firmware_id)) return false;
    if (!sm_state_load(buf + PREFIX + LCD_BYTES, len - PREFIX - LCD_BYTES)) return false;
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
