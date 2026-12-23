/* Tomomix port: see include/ios_smart.h. Not upstream source (CREDITS.md). */
#include "ios_smart.h"
#include "smart.h"
#include "gpl_spu.h"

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

/* Call alerts (Dec 2026). Hungry, unhappy or at bedtime, the pet says the
 * player's name (or asks to be petted) and one sound plays, the same in all
 * five firmwares but not at the same address, so it is found in the ROM by a
 * checksum of its first 32 words. While the pet keeps calling, the sound comes
 * back when the screen wakes, about every minute; CALL_QUIET frames without it
 * make the next one a new call. */
#define CALL_WORDS 32u
#define CALL_SUM 0x4ffd79f6u
#define CALL_QUIET 4500u
static uint32_t call_hits, call_quiet;
static bool called;
bool ios_smart_take_call(void) { bool c = called; called = false; return c; }
static uint32_t find_call_sound(const uint8_t *rom, uint32_t len) {
    for (uint32_t a = 0; a + CALL_WORDS * 2u <= len; a += 2) {
        if (rom[a] != 0x7f || rom[a + 1] != 0 || rom[a + 2] != 0 || rom[a + 3] != 0x7f) continue;
        uint32_t h = 2166136261u;
        for (uint32_t i = 0; i < CALL_WORDS; i++) h = (h ^ (uint32_t)(rom[a + 2 * i] | rom[a + 2 * i + 1] << 8)) * 16777619u;
        if (h == CALL_SUM) return a / 2;
    }
    return 0;
}
static void hear_call(void) { /* after every sm_run_frame */
    if (spu_watch_hits != call_hits) {
        call_hits = spu_watch_hits;
        if (call_quiet >= CALL_QUIET) called = true;
        call_quiet = 0;
    } else if (call_quiet < CALL_QUIET) call_quiet++;
}

/* Speed (a setting). Up to SPEED_CLOCK only the clock chip runs faster, which
 * the game keeps up with (see CATCH_UP_MULT), so animation, touch and sound
 * keep their pace. Beyond that the whole toy also runs extra frames. */
#define SPEED_CLOCK 15u
static uint32_t speed_clock = 1, speed_frames = 1;
/* Connect: see ios_smart_link_enable. */
static bool linked;
void ios_smart_set_speed(uint32_t k) {
    if (k < 1 || linked) k = 1; /* both toys keep the same time */
    if (k > 60) k = 60;
    speed_frames = (k + SPEED_CLOCK - 1) / SPEED_CLOCK;
    speed_clock = k / speed_frames;
}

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
 * The firmware misses a pad pressed for less than TAP_FRAMES, and from 13 on
 * a tap can count as a hold, which on the arrow screens (name, clock) scrolls
 * faster and faster. So a shorter tap is held for TAP_FRAMES, and before the
 * next one the pads rest for REST_FRAMES: with less, quick taps run together
 * into one hold. Measured on Raw EN with smart.c's CTS_TOUCH. */
#define TAP_FRAMES 11
#define REST_FRAMES 8
static pthread_mutex_t touch_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t finger, last_quad; /* last_quad: the last quarter touched and not pressed yet */
static bool new_tap; /* the finger came down and its pad isn't pressed yet */
static uint8_t pad, pad_frames, home_frames; /* the pressed pad (quarter), for how long */
static uint8_t rest_frames = REST_FRAMES; /* how long no pad has been pressed */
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
    if (quad && !finger) new_tap = true;
    finger = (uint8_t)quad;
    if (quad) last_quad = (uint8_t)quad;
    pthread_mutex_unlock(&touch_lock);
}

void ios_smart_set_buttons(int mask) {
    if ((mask & 2) && !home_down) home_frames = 12;
    home_down = (mask & 2) != 0;
}

/* Motion sensor and microphone (Dec 2026). The host reports the phone's
 * acceleration (in g, gravity included) and how loud the room is; a held
 * shake (the on-screen fallback) swings the toy about 3 times a second.
 * Replayed time away hears and feels nothing. The sensor raises an
 * interrupt when it has samples (smart.c acc_pin), and the games read it
 * from there. */
static float motion_g[3];
static bool motion_known, shake_held;
static float mic_level;
static uint32_t shake_frames, shake_t;

void ios_smart_motion(float x, float y, float z) {
    pthread_mutex_lock(&touch_lock);
    motion_g[0] = x; motion_g[1] = y; motion_g[2] = z;
    motion_known = true;
    pthread_mutex_unlock(&touch_lock);
}

void ios_smart_shake(bool on) {
    pthread_mutex_lock(&touch_lock);
    shake_held = on;
    if (on && shake_frames < 90) shake_frames = 90; /* even a tap shakes 1.5 s */
    pthread_mutex_unlock(&touch_lock);
}

void ios_smart_mic_level(float level) {
    pthread_mutex_lock(&touch_lock);
    mic_level = level < 0 ? 0 : level > 1 ? 1 : level;
    pthread_mutex_unlock(&touch_lock);
}

static int to_mg(float g) {
    if (g > 2.0f) g = 2.0f;
    if (g < -2.0f) g = -2.0f;
    return (int)(g * 1000.0f);
}

static void step_sensors(bool live) {
    pthread_mutex_lock(&touch_lock);
    float m[3] = { motion_g[0], motion_g[1], motion_g[2] };
    bool known = motion_known, held = shake_held;
    float level = mic_level;
    if (held && shake_frames < 2) shake_frames = 2;
    pthread_mutex_unlock(&touch_lock);
    if (!live) {
        sm_set_motion(0, 0, 0);
        sm_set_mic(0);
        return;
    }
    if (shake_frames) {
        /* about 3 swings a second, up to 1.5 g: like shaking the toy in a hand */
        static const int8_t wave[20] = { 0, 5, 9, 12, 14, 15, 14, 12, 9, 5, 0, -5, -9, -12, -14, -15, -14, -12, -9, -5 };
        int w = wave[shake_t++ % 20];
        sm_set_motion(w * 100, -w * 50, 1000 + w * 60);
        shake_frames--;
    } else {
        shake_t = 0;
        if (known) sm_set_motion(to_mg(m[0]), to_mg(m[1]), to_mg(m[2]));
        else sm_set_motion(0, 0, 0);
    }
    sm_set_mic((int)(level * 40000.0f)); /* the game hears past ~20000 (smart.c) */
}

static void step_input(void) {
    pthread_mutex_lock(&touch_lock);
    uint8_t q = finger ? finger : last_quad; /* a tap that came and went within a frame still counts */
    bool fresh = new_tap;
    bool finish = pad && pad_frames < TAP_FRAMES && (fresh || !q); /* the last tap isn't over */
    bool wait = finish || (fresh && (pad || rest_frames < REST_FRAMES));
    if (!wait) { last_quad = 0; new_tap = false; }
    pthread_mutex_unlock(&touch_lock);
    if (finish) {
        pad_frames++;
    } else if (q && !wait) {
        if (q != pad) { pad = q; pad_frames = 0; }
        if (pad_frames < 255) pad_frames++;
        rest_frames = 0;
    } else {
        pad = 0;
        if (rest_frames < REST_FRAMES) rest_frames++;
    }
    sm_set_input(pad ? 1u << (pad - 1) : 0, home_down || home_frames);
    if (home_frames) home_frames--;
}

bool ios_smart_start(const uint8_t *rom, uint32_t len) {
    ios_smart_stop();
    if (!rom || len != IOS_SMART_ROM_SIZE || !sm_probe(rom, len) || !sm_init(rom, len)) return false;
    if (!sm_boot_ok()) { sm_deinit(); return false; }
    firmware_id = fingerprint(rom, len);
    spu_watch = find_call_sound(rom, len);
    call_hits = spu_watch_hits;
    call_quiet = CALL_QUIET;
    called = false;
    sm_set_wall(0);
    memset(g_last, 0, sizeof g_last);
    g_seq++;
    running = true;
    return true;
}

/* Connect: two Smarts talk by sound, 17-18 kHz from one's speaker to the
 * other's microphone. smart.c models both; here the other one is on another
 * phone and the hosts carry what its speaker does. */
void ios_smart_link_enable(bool on) {
    linked = on && running;
    if (linked) { speed_clock = speed_frames = 1; fade_hold = false; }
    sm_host_link(linked);
}
void ios_smart_link_give(const uint8_t *events, uint32_t len) {
    if (linked && events) sm_host_give(events, len);
}
uint32_t ios_smart_link_take(uint8_t *out, uint32_t max) {
    return linked && out ? (uint32_t)sm_host_take(out, max) : 0;
}

void ios_smart_stop(void) {
    linked = false;
    if (running) { sm_set_rtc_mult(1); sm_deinit(); }
    running = false;
    pthread_mutex_lock(&touch_lock);
    finger = last_quad = 0;
    new_tap = false;
    pthread_mutex_unlock(&touch_lock);
    pad = pad_frames = 0;
    rest_frames = REST_FRAMES;
    fade_hold = false;
    fade_last = 0;
    owed = 0;
    home_frames = 0;
    home_down = false;
    pthread_mutex_lock(&touch_lock);
    shake_held = false;
    shake_frames = shake_t = 0;
    pthread_mutex_unlock(&touch_lock);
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
    if (!skip_fades || linked) { /* linked, every frame runs with the other toy's */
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
    sm_video_later(1);
    step_input();
    step_sensors(false);
    sm_run_frame();
    sm_video_later(0);
    hear_call();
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
    sm_set_rtc_mult(speed_clock);
    for (uint32_t asked = 0; asked < frames; asked++) {
        /* While a fade is hidden, up to 3 more frames, without their sound. */
        for (int extra = 0; extra < 4; extra++) {
            step_input();
            step_sensors(true);
            sm_run_frame();
            hear_call();
            done++;
            if (extra == 0) push_frame_sound();
            fade_step();
            if (!fade_hold) break;
        }
        /* Speed's extra frames: silent, and not counted as live time. */
        for (uint32_t extra = 1; extra < speed_frames; extra++) {
            if (max_ms && (uint64_t)(clock() - start) * 1000u / CLOCKS_PER_SEC >= max_ms) break;
            int16_t buf[FRAME_SAMPLES];
            step_input();
            step_sensors(true);
            sm_run_frame();
            hear_call();
            sm_audio(buf, FRAME_SAMPLES, CORE_RATE);
            fade_step();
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
/* ---- the pet's data ----
 * RAM words, read from the game's own routines for petting, feeding, earning
 * points and naming (Dec 2026). The same in Raw EN, SmaCard EN, Mint JP and
 * the Spanish patch. */
#define PET_OWNER 0x518      /* 8 letter codes, then 0 */
#define PET_NICKNAME 0x521   /* what the pet calls the player: 2 codes, then 0 */
#define PET_CALLS 0x526      /* 0x20 hungry, 0x40 unhappy */
#define PET_MISSED 0x527     /* the same bits, once a call went unanswered */
#define PET_POINTS 0x52C     /* 2 words, low first */
#define PET_STAGE 0x554      /* bits 1-3: 1 egg, 5 adult */
#define PET_FEELINGS 0x558   /* bits 0-7 fondness (signed), 8-10 hunger (0-6) */
#define PET_HUNGER_TIME 0x55A
#define GAME_FLAGS 0x5C9     /* 0x40 = something changed, save it */

static void pet_changed(void) { sm_poke(GAME_FLAGS, sm_test_peek(GAME_FLAGS) | 0x40); }

/* As the game does when the pet is fed or petted during a call. */
static void end_call(uint16_t bit) {
    if ((sm_test_peek(PET_CALLS) & bit) && !(sm_test_peek(PET_MISSED) & bit))
        sm_poke(PET_CALLS, sm_test_peek(PET_CALLS) & (uint16_t)~bit);
}

bool ios_smart_fill_hearts(void) {
    if (!running) return false;
    unsigned stage = (sm_test_peek(PET_STAGE) >> 1) & 7;
    if (stage < 2 || stage > 5) return false;
    uint16_t full = stage > 4 ? 50 : 30;
    sm_poke(PET_FEELINGS, (uint16_t)((sm_test_peek(PET_FEELINGS) & 0xF800) | 6 << 8 | full));
    sm_poke(PET_HUNGER_TIME, 0);
    end_call(0x20);
    end_call(0x40);
    pet_changed();
    return true;
}

bool ios_smart_set_points(int value) {
    if (!running) return false;
    if (value < 0) value = 0;
    if (value > 99999) value = 99999;
    sm_poke(PET_POINTS, (uint16_t)value);
    sm_poke(PET_POINTS + 1, (uint16_t)(value >> 16));
    pet_changed();
    return true;
}

/* At setup the toy makes the nickname from the name's first two letters. It
 * follows the new name here too, unless the player picked another one. */
bool ios_smart_set_owner_name(const uint8_t codes[8]) {
    if (!running || !codes || !codes[0] || !sm_test_peek(PET_OWNER)) return false;
    bool follows = sm_test_peek(PET_NICKNAME) == sm_test_peek(PET_OWNER)
                && sm_test_peek(PET_NICKNAME + 1) == sm_test_peek(PET_OWNER + 1);
    for (uint32_t i = 0; i < 8; i++) sm_poke(PET_OWNER + i, codes[i]);
    sm_poke(PET_OWNER + 8, 0);
    if (follows) for (uint32_t i = 0; i < 2; i++) sm_poke(PET_NICKNAME + i, codes[i]);
    pet_changed();
    return true;
}

void ios_smart_set_clock(int64_t local_epoch) { if (running) sm_set_clock(local_epoch - (int64_t)(owed / 60u)); }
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

/* TMSMST03: prefix, LCD, sector count, card state size, time owed (4 bytes
 * each), the snapshot, the card state. out: where the card state starts, and
 * its size. */
#define BIG_HEAD (PREFIX + LCD_BYTES + 12u)
static bool big_layout(const uint8_t *buf, uint32_t len, uint32_t out[2]) {
    uint32_t head[2];
    if (len < BIG_HEAD) return false;
    memcpy(head, buf + PREFIX + LCD_BYTES, 8);
    if (head[0] > IOS_SMART_ROM_SIZE / 4096 || head[1] > 65536) return false;
    out[0] = BIG_HEAD + (uint32_t)sm_state_size(head[0]);
    out[1] = head[1];
    return out[0] + out[1] == len;
}
static uint32_t save_big_state(uint8_t *buf, uint32_t len, uint32_t sectors, uint32_t card) {
    uint32_t at = BIG_HEAD + (uint32_t)sm_state_size(sectors), n = at + card;
    if (!buf) return n;
    if (len < n) return 0;
    memcpy(buf + PREFIX, sm_frame(), LCD_BYTES);
    memcpy(buf + PREFIX + LCD_BYTES, &sectors, 4);
    memcpy(buf + PREFIX + LCD_BYTES + 4, &card, 4);
    memcpy(buf + BIG_HEAD - 4, &owed, 4);
    sm_state_save(buf + BIG_HEAD, sectors);
    sm_card_state_save(buf + at);
    stamp(buf, n, "TMSMST03");
    return n;
}

int ios_smart_card_check(const uint8_t *data, uint32_t len) {
    long n = data ? sm_card_size(data, len) : 0;
    return n > 0 ? 1 : (int)n;
}
bool ios_smart_card_insert(const uint8_t *data, uint32_t len) {
    return running && data && sm_card_insert(data, len);
}
void ios_smart_card_eject(void) { if (running) sm_card_insert(NULL, 0); }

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
    uint32_t core = PREFIX + LCD_BYTES + (uint32_t)sm_state_size(SM_STATE_SECTORS), layout[2];
    return state_len == 0 || (valid(state, state_len, "TMSMST03", id) && big_layout(state, state_len, layout))
        || (state_len == core && valid(state, state_len, "TMSMST01", id))
        || (state_len == core + 4 && valid(state, state_len, "TMSMST02", id));
}

/* TMSMST02 = TMSMST01 + the time still owed (4 bytes, 1/60 s) at the end.
 * TMSMST03 (Dec 2026) is for a toy that took in a TamaSma Card's content, or
 * has a card in its slot: written only then, so older versions of the app can
 * still read every other session. */
uint32_t ios_smart_save_state(uint8_t *buf, uint32_t len) {
    if (!running) return 0;
    uint32_t sectors = sm_state_sectors(), card = (uint32_t)sm_card_state_size();
    if (sectors > SM_STATE_SECTORS || card) return save_big_state(buf, len, sectors, card);
    uint32_t core = PREFIX + LCD_BYTES + (uint32_t)sm_state_size(SM_STATE_SECTORS), n = core + 4;
    if (!buf) return n;
    if (len < n) return 0;
    memcpy(buf + PREFIX, sm_frame(), LCD_BYTES);
    sm_state_save(buf + PREFIX + LCD_BYTES, SM_STATE_SECTORS);
    memcpy(buf + core, &owed, 4);
    stamp(buf, n, "TMSMST02");
    return n;
}

bool ios_smart_load_state(const uint8_t *buf, uint32_t len) {
    if (!running) return false;
    uint32_t core = PREFIX + LCD_BYTES + (uint32_t)sm_state_size(SM_STATE_SECTORS), left = 0, big[2] = { 0, 0 };
    if (valid(buf, len, "TMSMST03", firmware_id)) {
        if (!big_layout(buf, len, big)) return false;
        core = big[0];
        memcpy(&left, buf + BIG_HEAD - 4, 4);
    } else if (len == core + 4 && valid(buf, len, "TMSMST02", firmware_id)) memcpy(&left, buf + core, 4);
    else if (len != core || !valid(buf, len, "TMSMST01", firmware_id)) return false;
    sm_set_rtc_mult(1);
    uint32_t at = big[0] ? BIG_HEAD : PREFIX + LCD_BYTES;
    if (!sm_state_load(buf + at, core - at)) return false;
    sm_card_state_load(buf + core, big[1]);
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
