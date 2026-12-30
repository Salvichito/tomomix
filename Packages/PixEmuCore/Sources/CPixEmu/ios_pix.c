#include "two_copies.h" /* first: two of these toys can run at once */
/* Tomomix port: see include/ios_pix.h. Not upstream source (CREDITS.md). */
#include "ios_pix.h"
#include "pet_stats.h"
#include "pix_internal.h"
#include "call_melody.h"
#include "call_news.h"
#include <zlib.h>
#include <stdatomic.h>

#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <pthread.h>
static bool running;
static uint16_t g_last[IOS_PIX_LCD_SIDE * IOS_PIX_LCD_SIDE];
static uint32_t g_seq;
static uint32_t doze; /* hiding that the toy goes off and on: see doze_step */

#define CORE_RATE 48000u
#define FRAME_SAMPLES 4096u /* room for 1/75 s at any phone's rate */

/* ---- sound ---- */
#define RING 16384u
static int16_t s_ring[RING];
static uint32_t s_w, s_r;
static int32_t s_last;
/* Audio thread: whether it waits for enough samples, and for how many samples
 * in a row the toy has been silent. */
static bool s_filling = true;
static uint32_t s_silent;
static _Atomic bool s_live;
static bool s_capture;
static uint32_t s_rate = 48000, s_speed = 1, s_frame_no;
static _Atomic uint32_t s_quiet_ms = 100000;

/* extra: a frame between two shown ones, heard only if it isn't silent. */
static bool push_frame_sound(bool extra) {
    int16_t buf[FRAME_SAMPLES];
    if (M.audio_rate != s_rate) snd_set_rate(s_rate); /* a loaded session comes back at CORE_RATE */
    uint32_t count = pix_audio(buf, FRAME_SAMPLES);
    bool loud = false;
    for (uint32_t i = 0; i < count; i++) if (buf[i] > 64 || buf[i] < -64) { loud = true; break; }
    if (loud) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms += 13;
    if (!s_capture || (extra && !loud)) return loud;
    if (s_speed > 1 && (s_frame_no++ % s_speed) != 0) return loud;
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_RELAXED);
    if (w - __atomic_load_n(&s_r, __ATOMIC_ACQUIRE) + count > RING) return loud;
    for (uint32_t i = 0; i < count; i++) { s_ring[w & (RING - 1)] = buf[i]; w++; }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
    return loud;
}

void ios_pix_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on; s_speed = 1; s_frame_no = 0;
    if (sample_rate) s_rate = sample_rate;
    s_r = s_w = 0; s_last = 0; s_quiet_ms = 100000;
    s_filling = true; s_silent = 0;
}
void ios_pix_sound_capture(bool on) { s_capture = on && s_live; }
void ios_pix_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_pix_sound_busy(void) { return s_live && s_quiet_ms < 200; }
void ios_pix_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - __atomic_load_n(&s_r, __ATOMIC_RELAXED) > keep) __atomic_store_n(&s_r, w - keep, __ATOMIC_RELEASE);
    s_filling = true;
}

/* The ring holds samples at the phone's own rate, handed over as they are.
 * `target` is how many to keep waiting between the emulator and the speaker.
 * The toy's 75 steps a second arrive as one or two per 1/60 s tick, so the ring
 * swings a lot. Until Dec 2026 a short ring was made up for by playing 4-8%
 * slower, which bent the pitch of the notes, on and off within one note. Now
 * the wait is only put right while the toy is silent, so a tune always keeps
 * its pitch (the same as ios_mix_sound_pull). */
uint32_t ios_pix_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    uint32_t read = __atomic_load_n(&s_r, __ATOMIC_RELAXED);
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE), have = w - read, frame = s_rate / 60;
    if (target < n + 3 * frame) target = n + 3 * frame; /* the chunk, the toy's rhythm, a late tick */
    if (target > RING / 2) target = RING / 2;
    if (have > RING * 3 / 4) { read = w - target; have = target; }
    if (s_silent > s_rate / 10) {
        /* too far behind: skip silence, never into the next note */
        while (have > target + 2 * frame && s_ring[read & (RING - 1)] == 0) { read++; have--; }
        if (have < target / 2) s_filling = true;
    }
    if (s_filling && have >= target) s_filling = false;
    uint32_t real = 0;
    for (uint32_t i = 0; i < n; i++) {
        if (!s_filling && have) {
            s_last = s_ring[read++ & (RING - 1)];
            have--; real++;
        } else {
            s_filling = true;
            s_last = (s_last * 255) / 256;
        }
        out[i] = (int16_t)s_last;
        s_silent = s_last ? 0 : s_silent + 1;
    }
    __atomic_store_n(&s_r, read, __ATOMIC_RELEASE);
    return real;
}


/* All machine calls run under the Pix family gate, except for the UI
 * queue and the camera producer. Both are drained on the emulation thread. */
static uint8_t *flash;
static uint8_t boot[PIX_BOOT_BYTES], changed[PIX_FLASH_PAGES];
static uint32_t base_crc, phase;
static uint8_t *page(void *ctx, uint32_t n) {
    return n < PIX_FLASH_PAGES ? flash + n * 4096 : NULL;
}
static uint8_t *allocate(void *ctx) { return calloc(1, 4096); }
static void release_page(void *ctx, uint8_t *p) { free(p); }
static const PixHost host = {
    .flash_page = page, .ram_page = allocate, .ram_free = release_page, .audio_rate = CORE_RATE
};

#define CAM_PIXELS (PIX_CAM_W * PIX_CAM_H)
static uint8_t camera[CAM_PIXELS * 2], incoming[CAM_PIXELS * 2];
static pthread_mutex_t camera_lock = PTHREAD_MUTEX_INITIALIZER;
static bool camera_pending;
static _Atomic int camera_ttl;
static uint64_t last_camera_count;

bool ios_pix_camera_active(void) { return camera_ttl > 0; }

/* The toy always has a sensor, even on simulators and without permission. */
void ios_pix_camera_reset(void) {
    static const uint16_t palette[] = {0xfbd7, 0xafff, 0xff92, 0xbcff};
    pthread_mutex_lock(&camera_lock);
    pix_camera_from_rgb565(incoming, palette, 2, 2);
    camera_pending = true;
    pthread_mutex_unlock(&camera_lock);
}

void ios_pix_camera_bgra(const uint8_t *p, uint32_t stride) {
    if (!p || stride < 4 * PIX_CAM_W) return;
    uint16_t *rgb = malloc(CAM_PIXELS * 2);
    if (!rgb) return;
    for (int y = 0; y < PIX_CAM_H; y++)
        for (int x = 0; x < PIX_CAM_W; x++) {
            const uint8_t *q = p + y * stride + x * 4;
            rgb[y * PIX_CAM_W + x] = (q[2] >> 3) << 11 | (q[1] >> 2) << 5 | (q[0] >> 3);
        }
    pthread_mutex_lock(&camera_lock);
    pix_camera_from_rgb565(incoming, rgb, PIX_CAM_W, PIX_CAM_H);
    camera_pending = true;
    pthread_mutex_unlock(&camera_lock);
    free(rgb);
}

/* Android preview buffers are NV21, sensor-oriented. Center crop to 4:3. */
void ios_pix_camera_nv21(const uint8_t *p, int w, int h, int rot, bool mirror) {
    if (!p || w < 4 || h < 4 || (w | h) & 1 || w > 8192 || h > 8192) return;
    int rw = rot == 90 || rot == 270 ? h : w, rh = rw == w ? h : w;
    int cw = rw * 3 > rh * 4 ? rh * 4 / 3 : rw, ch = cw * 3 / 4;
    pthread_mutex_lock(&camera_lock);
    for (int y = 0; y < PIX_CAM_H; y++)
        for (int x = 0; x < PIX_CAM_W; x++) {
            int u = (rw - cw) / 2 + (mirror ? PIX_CAM_W - x - 1 : x) * cw / PIX_CAM_W;
            int v = (rh - ch) / 2 + y * ch / PIX_CAM_H;
            int sx = rot == 90 ? v : rot == 180 ? w - u - 1 : rot == 270 ? w - v - 1 : u;
            int sy = rot == 90 ? h - u - 1 : rot == 180 ? h - v - 1 : rot == 270 ? u : v;
            int uv = w * h + sy / 2 * w + (sx & ~1);
            int i = (y * PIX_CAM_W + x) * 2;
            incoming[i] = p[sy * w + sx];
            incoming[i + 1] = p[uv + 1 - (x & 1)];
        }
    camera_pending = true;
    pthread_mutex_unlock(&camera_lock);
}

/* Connect. Two Pix visit and give presents by code: one shows it on its
 * screen, the other reads it with its camera. With a Pix on another phone,
 * a code on either screen travels as black and white dots, and the other
 * toy's camera sees it, instead of the phone's, for as long as it is up. The
 * toy's own reader and checks do the rest. An event is the picture's side in
 * dots, then the dots, 8 a byte, row by row. */
#define CODE_MAX 120                /* dots a side */
#define CODE_REPEAT 60              /* frames between sends of a code that stays up */
#define CODE_SEEN (3 * CODE_REPEAT) /* frames the camera keeps one after the last send */
static bool linked;
static int code_wait, code_seen;
static uint8_t code_camera[CAM_PIXELS * 2];

static bool dark(int x, int y) {
    unsigned p = g_last[y * 128 + x];
    unsigned r = p >> 11 << 3, g = (p >> 5 & 63) << 2, b = (p & 31) << 3;
    return 299 * r + 587 * g + 114 * b < 128000;
}
/* A corner square of a code whose outer corner is at x, y (dx, dy point into
 * it): 7 modules of dark, light, 3 dark, light, dark. Returns its width. */
static int finder(int x, int y, int dx, int dy) {
    int n = 0;
    while (n < CODE_MAX / 2 && x + dx * n >= 0 && x + dx * n < 128 && dark(x + dx * n, y)) n++;
    if (n < 10) return 0;
    int mid = n / 2, light = n * 3 / 14;
    bool ok = dark(x + dx * mid, y + dy * mid) && dark(x, y + dy * mid) && dark(x + dx * (n - 1), y + dy * mid)
        && !dark(x + dx * light, y + dy * mid) && !dark(x + dx * (n - 1 - light), y + dy * mid)
        && !dark(x + dx * mid, y + dy * light);
    return ok ? n : 0;
}
/* The code on the screen, if there is one: its side, and its top left dot. */
static int find_code(int *left, int *top) {
    int x0 = 128, x1 = -1, y0 = 128, y1 = -1;
    for (int y = 0; y < 128; y++)
        for (int x = 0; x < 128; x++)
            if (dark(x, y)) {
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
            }
    int w = x1 - x0 + 1, h = y1 - y0 + 1, side = w > h ? w : h;
    if (w < 40 || h < 40 || side > CODE_MAX || w - h > 2 || h - w > 2 || x0 + side > 128 || y0 + side > 128) return 0;
    int a = finder(x0, y0, 1, 1), b = finder(x1, y0, -1, 1), c = finder(x0, y1, 1, -1);
    if (!a || !b || !c || abs(a - b) > 2 || abs(a - c) > 2) return 0;
    *left = x0;
    *top = y0;
    return side;
}

void ios_pix_link_enable(bool on) {
    linked = on;
    code_wait = code_seen = 0;
}
void ios_pix_link_give(const uint8_t *ev, uint32_t len) {
    if (code_seen) code_seen--;
    if (!linked || !ev || len < 1) return;
    int side = ev[0], k = 2 * side <= 184 ? 2 : 1; /* the reader looks at the middle 192 x 192 */
    if (side < 40 || side > CODE_MAX || len < 1u + (uint32_t)(side * side + 7) / 8) return;
    int left = (PIX_CAM_W - side * k) / 2, top = (PIX_CAM_H - side * k) / 2;
    memset(code_camera, 0x80, sizeof code_camera);
    for (int y = 0; y < PIX_CAM_H; y++)
        for (int x = 0; x < PIX_CAM_W; x++) {
            bool in = x >= left && y >= top && x < left + side * k && y < top + side * k;
            int i = in ? (y - top) / k * side + (x - left) / k : 0;
            code_camera[2 * (y * PIX_CAM_W + x)] = in && (ev[1 + i / 8] >> (i & 7) & 1) ? 16 : 235;
        }
    code_seen = CODE_SEEN;
}
uint32_t ios_pix_link_take(uint8_t *out, uint32_t max) {
    if (!linked || !out) return 0;
    if (code_wait) { code_wait--; return 0; }
    int left, top, side = find_code(&left, &top);
    uint32_t n = 1 + (uint32_t)(side * side + 7) / 8;
    code_wait = side ? CODE_REPEAT : 10;
    if (!side || n > max) return 0;
    memset(out, 0, n);
    out[0] = (uint8_t)side;
    for (int i = 0; i < side * side; i++)
        if (dark(left + i % side, top + i / side)) out[1 + i / 8] |= (uint8_t)(1 << (i & 7));
    return n;
}

static void update_sensor(void) {
    pix_set_camera(code_seen ? code_camera : camera);
    pthread_mutex_lock(&camera_lock);
    if (camera_pending) {
        memcpy(camera, incoming, sizeof camera);
        camera_pending = false;
    }
    pthread_mutex_unlock(&camera_lock);
}

/* Whole presses and slides, for the menu and accessibility: held
 * long enough for the firmware to sample them, a slide visiting each pad. */
static pthread_mutex_t input_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t queue[16], held;
static int head, tail, ticks, action;
void ios_pix_gesture(int code) {
    if (code != 1 && code != 2 && code != 4 && code != 5 && code != 6 && code != 7 && code != 8) return;
    pthread_mutex_lock(&input_lock);
    int next = (tail + 1) % 16;
    if (next != head) {
        queue[tail] = code;
        tail = next;
    }
    pthread_mutex_unlock(&input_lock);
}
void ios_pix_set_buttons(int mask) { held = mask & 7; }

/* A finger on the pads. The toy reads them every 3 frames and counts a slide
 * once A, B and C (or C, B, A) were each touched on their own, no more than 0.2 s
 * on B, so the pads follow the finger, each for at least TOUCH_FRAMES however
 * quick it is. Never one slide made up per stretch moved: a long stroke then
 * counted twice, which spoiled the games played with slides (Dec 2026).
 * TOUCH_FRAMES is two reads: the ping pong game wants the first pad read twice,
 * and with 5 it lost one quick swipe in three. */
#define TOUCH_FRAMES 6
#define TOUCH_SLOW 13
/* A, B and C together: a hand laid over the pads gives a sick pet its medicine,
 * and the toy only counts it after about 0.6 s. So a quick tap with three
 * fingers, and the menu item, last long enough too. */
#define ALL_FRAMES 60
static uint8_t t_queue[32], t_mask, t_before; /* contacts to come; now; the one before */
static uint32_t t_head, t_tail, t_ticks;
static uint8_t t_last;                        /* the last one queued */
static int t_pad = -1;
static bool t_moved, t_all;
static float t_from;

/* Under input_lock. When full, the newest replaces the last, so that a lifted
 * finger always gets through. */
static void touch_put(uint8_t mask) {
    if (mask == t_last) return;
    if (t_tail - t_head == sizeof t_queue) t_tail--;
    t_queue[t_tail++ % sizeof t_queue] = t_last = mask;
}
int ios_pix_touch(float x) {
    int pad = t_pad;
    if (!(x >= 0)) pad = -1;
    else if (t_pad < 0) {
        pad = x < 1 / 3.0f ? 0 : x < 2 / 3.0f ? 1 : 2;
        t_from = x;
        t_moved = false;
    } else {
        /* A tap may wobble. Once it moves, the outer pads reach further in, so
         * a slide needn't go from edge to edge. */
        if (x - t_from > 0.10f || t_from - x > 0.10f) t_moved = true;
        if (t_moved) {
            if (x < 0.44f) pad = 0;
            else if (x > 0.56f) pad = 2;
            else if ((t_pad == 0 && x > 0.50f) || (t_pad == 2 && x < 0.50f)) pad = 1;
        }
    }
    if (pad != t_pad || (pad < 0 && t_all)) {
        pthread_mutex_lock(&input_lock);
        if (!t_all) {
            if (pad >= 0 && t_pad >= 0 && pad + t_pad == 2 && pad != 1) touch_put(2);
            touch_put(pad < 0 ? 0 : (uint8_t)(1 << pad));
        } else if (pad < 0) {
            touch_put(0);
            t_all = false;
        }
        pthread_mutex_unlock(&input_lock);
        t_pad = pad;
    }
    return pad;
}
void ios_pix_touch_all(void) {
    pthread_mutex_lock(&input_lock);
    t_all = true;
    touch_put(7);
    pthread_mutex_unlock(&input_lock);
}
static void touch_reset(void) { /* under input_lock */
    t_head = t_tail = t_ticks = 0;
    t_mask = t_before = t_last = 0;
    t_pad = -1;
    t_moved = t_all = false;
}
/* The shutter follows the finger too, each press held long enough for the
 * firmware to sample it. */
#define SHUTTER_FRAMES 9
static bool s_down;
static int s_left; /* frames this press still has to last */
void ios_pix_shutter(bool down) {
    pthread_mutex_lock(&input_lock);
    if (down && !s_down) s_left = SHUTTER_FRAMES;
    s_down = down;
    pthread_mutex_unlock(&input_lock);
}
static int shutter_step(void) {
    pthread_mutex_lock(&input_lock);
    bool on = s_down || s_left > 0;
    if (s_left > 0) s_left--;
    pthread_mutex_unlock(&input_lock);
    return on ? PIX_SHUTTER : 0;
}

/* The contact for this frame. */
static int touch_step(void) {
    pthread_mutex_lock(&input_lock);
    if (t_ticks < 1000) t_ticks++;
    if (t_head != t_tail && t_ticks >= (t_mask == 7 ? ALL_FRAMES : TOUCH_FRAMES)) {
        uint8_t next = t_queue[t_head % sizeof t_queue];
        /* Too slow over B for the toy: it sees the slide again, at its pace. */
        if (t_mask == 2 && t_ticks > TOUCH_SLOW && (t_before | next) == 5) {
            t_mask = t_before;
        } else if (t_mask && t_mask == t_before && t_mask != 2) {
            t_mask = 2;
        } else {
            t_before = t_mask;
            t_mask = next;
            t_head++;
        }
        t_ticks = 0;
    }
    int mask = t_mask;
    pthread_mutex_unlock(&input_lock);
    return mask;
}

static int contacts(void) {
    if (!action) {
        pthread_mutex_lock(&input_lock);
        if (head != tail) {
            action = queue[head];
            head = (head + 1) % 16;
            ticks = 0;
        }
        pthread_mutex_unlock(&input_lock);
    }
    if (!action) return held | touch_step() | shutter_step();
    bool slide = action == 5 || action == 6;
    int duration = slide ? 15 : action == 7 ? ALL_FRAMES : 9;
    int value = 0;
    if (ticks < duration)
        value = slide ? (1 << (action == 5 ? ticks / 5 : 2 - ticks / 5)) : action;
    if (++ticks >= duration + 6) action = 0;
    return value;
}

/* Match the ID used by pix_init and pix_state_load. The full-image CRC
 * still binds an overlay to its exact base dump, including any user data. */
static uint32_t firmware_id(const uint8_t *rom, uint32_t len) {
    if (!rom || len != PIX_FLASH_BYTES || memcmp(rom, "SNC7320A", 8)) return 0;
    uint32_t id = (uint32_t)crc32(0, rom + 0x1000, 0x20000);
    return id == PIX_ROM_ID_V3 || id == PIX_ROM_ID_PARTY ? id : 0;
}

int ios_pix_firmware(const uint8_t *rom, uint32_t len) {
    switch (firmware_id(rom, len)) {
        case PIX_ROM_ID_V3: return IOS_PIX_WAVE2;
        case PIX_ROM_ID_PARTY: return IOS_PIX_PARTY;
    }
    // This other Pix board starts with ARM instructions rather than Sonix code.
    if (rom && len == PIX_FLASH_BYTES && !memcmp(rom, "PGpssiipps", 10) &&
        crc32(0, rom + 0x1000, 0x20000) == 0xEE60E4A1u) return IOS_PIX_GENERALPLUS;
    return IOS_PIX_UNKNOWN;
}

bool ios_pix_is_v3(const uint8_t *rom, uint32_t len) {
    return firmware_id(rom, len) == PIX_ROM_ID_V3;
}

static bool reset(void) {
    if (pix_init(&host, boot, time(NULL))) return false;
    pix_set_camera(camera);
    pix_buttons(0);
    return true;
}

/* Call alerts: see call_melody.h. After every toy frame. */
static CallMelody melody;
static bool called;
bool ios_pix_take_call(void) { bool c = called; called = false; return c; }
static CallNews news;
static int newest;
int ios_pix_take_news(void) { int n = newest; newest = CALL_NONE; called = false; return n; }
static bool hear_call(void) {
    const Sound *s = &M.snd;
    bool on = pix_power() && s->on && s->P;
    if (!call_melody(&melody, on ? (float)(hw_cpu_hz() / s->P) : 0)) return false;
    called = true;
    return true;
}

/* Speed (a setting): only the clock chip runs faster, and the pet lives by
 * it; animation, buttons and sound keep their pace. */
static uint32_t speed = 1;
void ios_pix_set_speed(uint32_t k) { speed = k < 1 ? 1 : (k > 600 ? 600 : k); }

/* Set clock. The pet ages by the time gone by on the clock chip since the game
 * last looked. It keeps that moment twice in RAM (seconds since 2021): at each
 * look and about once a minute. Its own clock menu moves both along with the
 * chip; without that, a jump forward is time lived. */
static void move_time(uint32_t address, int64_t by) {
    uint8_t **slot = ram_slot(address & ~4095u);
    if (!slot || !*slot) return;
    uint32_t v;
    memcpy(&v, *slot + (address & 4095), 4);
    if (!v) return; /* not started yet */
    v += (uint32_t)by;
    memcpy(*slot + (address & 4095), &v, 4);
}
void ios_pix_set_clock(int64_t local_epoch) {
    if (!running) return;
    int64_t offset = local_epoch * PIX_TICKS_PER_SECOND - M.clock;
    int64_t by = (offset - M.rtc.offset) / PIX_TICKS_PER_SECOND;
    /* Whole seconds, so the game's copies stay exactly in step. */
    M.rtc.offset += by * PIX_TICKS_PER_SECOND;
    M.rtc.has_alarm_checked = 0;
    bool party = pix_rom_id() == PIX_ROM_ID_PARTY;
    move_time(party ? 0x301299f4u : 0x30126e90u, by);
    move_time(party ? 0x30001478u : 0x30001380u, by);
}

/* ---- the pet's data ----
 * One block of RAM, the same in both firmwares but for a few places. The toy
 * keeps it in flash too: it writes it before switching itself off and reads it
 * back when it wakes. Everything here does what the game's own routines for
 * food, happiness and points do (Party 0x12046, 0x1208a and 0x11f9a). */
typedef struct {
    uint32_t name, points;
    uint32_t character;  /* 16 bits, 0 = no pet in memory */
    uint32_t hunger;     /* 16 bits, 0-6; happiness follows, 0-100 (30 before it is a teen) */
    uint32_t timers;     /* seconds until hunger, then happiness, next goes down */
    uint32_t starving;   /* seconds left at zero hunger */
    uint32_t calls;      /* hungry, then unhappy: seconds left to answer, flags (1 = answered) */
    uint32_t state;      /* 16 bits: 8 = sick, 0x20 = asleep */
    uint32_t characters, count; /* table in flash, 40 bytes each */
} PetData;
static const PetData party_pet = { 0x30001484u, 0x300014ccu, 0x30001f42u, 0x30001f4cu, 0x30001f58u,
                                   0x30001f70u, 0x30002010u, 0x30001ffau, 0x848dcu, 125 };
static const PetData wave2_pet = { 0x30001390u, 0x300013d8u, 0x30001e2au, 0x30001e34u, 0x30001e40u,
                                   0x30001e58u, 0x30001ee4u, 0x30001eceu, 0x7baf4u, 117 };
#define REQUEST_FRAMES 600
static int want_hearts, want_points, want_name; /* frames left to try */
static int new_points;
static uint16_t new_name[9];

static uint32_t pet_get(uint32_t address, uint32_t bytes) {
    uint8_t **slot = ram_slot(address & ~4095u);
    uint32_t v = 0;
    if (slot && *slot) memcpy(&v, *slot + (address & 4095), bytes);
    return v;
}
static void pet_set(uint32_t address, uint32_t v, uint32_t bytes) {
    uint8_t **slot = ram_slot(address & ~4095u);
    if (slot && *slot) memcpy(*slot + (address & 4095), &v, bytes);
}

/* The pet's line in the table of characters; NULL if none is in memory.
 * every: seconds between losing a heart; both 0 for an egg. */
static const uint8_t *pet_row(const PetData *d, uint32_t every[2]) {
    uint32_t character = pet_get(d->character, 2);
    for (uint32_t i = 0; character && i < d->count; i++) {
        const uint8_t *r = flash + d->characters + 40 * i;
        if ((uint32_t)(r[0] | r[1] << 8) != character) continue;
        memcpy(every, r + 0x14, 2 * sizeof *every);
        return r;
    }
    return NULL;
}

int ios_pix_stage(void) {
    uint32_t every[2];
    const uint8_t *row = pix_power() ? pet_row(pix_rom_id() == PIX_ROM_ID_PARTY ? &party_pet : &wave2_pet, every) : NULL;
    return row && every[0] && every[1] ? row[8] | row[9] << 8 : 0;
}

/* After every frame of a catch-up. */
static void look_for_news(bool rang) {
    const PetData *d = pix_rom_id() == PIX_ROM_ID_PARTY ? &party_pet : &wave2_pet;
    uint32_t every[2];
    int open = -1;
    if (pix_power() && pet_row(d, every)) {
        open = every[0] && every[1] ? CALL_HATCHED : 0;
        for (uint32_t i = 0; i < 2; i++)
            if (pet_get(d->calls + 8 * i, 4) && !(pet_get(d->calls + 8 * i + 4, 4) & 1)) open |= 1 << i;
        if (pet_get(d->state, 2) & 8) open |= CALL_SICK;
    }
    int n = call_news(&news, open, rang, (double)pix_clock() / PIX_TICKS_PER_SECOND);
    if (n > newest) newest = n;
}

static bool fill_hearts(const PetData *d) {
    uint32_t every[2];
    const uint8_t *row = pet_row(d, every);
    if (!row) return false;
    if (!every[0] || !every[1]) return false; /* an egg: neither goes down */
    const uint32_t full[2] = { 6, (row[8] | row[9] << 8) >= 4 ? 100 : 30 };
    for (uint32_t i = 0; i < 2; i++) {
        if (pet_get(d->hunger + 2 * i, 2) < full[i]) pet_set(d->hunger + 2 * i, full[i], 2);
        pet_set(d->timers + 4 * i, every[i], 4);
        /* A call left open would count as ignored when its time ran out. */
        pet_set(d->calls + 8 * i, 0, 4);
        pet_set(d->calls + 8 * i + 4, pet_get(d->calls + 8 * i + 4, 4) & ~1u, 4);
    }
    pet_set(d->starving, 0, 4);
    return true;
}

int ios_pix_pet_stats(void) {
    const PetData *d = pix_rom_id() == PIX_ROM_ID_PARTY ? &party_pet : &wave2_pet;
    uint32_t every[2];
    const uint8_t *row = running && pix_power() ? pet_row(d, every) : NULL;
    if (!row) return PET_STATS_UNREADABLE;
    if (!every[0] || !every[1]) return PET_STATS_NO_PET;
    return pet_stats((int)pet_get(d->hunger, 2), 6, (int)pet_get(d->hunger + 2, 2), (row[8] | row[9] << 8) >= 4 ? 100 : 30, -1);
}

/* Before a toy frame. */
static void do_requests(void) {
    if (!(want_hearts | want_points | want_name) || !pix_power()) return;
    const PetData *d = pix_rom_id() == PIX_ROM_ID_PARTY ? &party_pet : &wave2_pet;
    bool here = pet_get(d->character, 2) != 0;
    if (want_hearts) want_hearts = here && fill_hearts(d) ? 0 : want_hearts - 1;
    if (want_points) {
        if (here) pet_set(d->points, (uint32_t)new_points, 4);
        want_points = here ? 0 : want_points - 1;
    }
    if (want_name) {
        bool named = here && pet_get(d->name, 2);
        if (named) for (uint32_t i = 0; i < 9; i++) pet_set(d->name + 2 * i, new_name[i], 2);
        want_name = named ? 0 : want_name - 1;
    }
}

void ios_pix_fill_hearts(void) { if (running) want_hearts = REQUEST_FRAMES; }
void ios_pix_set_points(int value) {
    if (!running) return;
    new_points = value < 0 ? 0 : value > 99999 ? 99999 : value;
    want_points = REQUEST_FRAMES;
}
void ios_pix_set_owner_name(const uint16_t codes[9]) {
    if (!running || !codes || !codes[0]) return;
    memcpy(new_name, codes, sizeof new_name);
    new_name[8] = 0;
    want_name = REQUEST_FRAMES;
}

bool ios_pix_start(const uint8_t *rom, uint32_t len) {
    if (running || !firmware_id(rom, len)) return false;
    flash = malloc(len);
    if (!flash) return false;
    memcpy(flash, rom, len);
    base_crc = (uint32_t)crc32(0, rom, len);
    memset(changed, 0, sizeof changed);
    memset(g_last, 0, sizeof g_last);
    g_seq++;
    phase = held = action = camera_ttl = last_camera_count = doze = 0;
    memset(&melody, 0, sizeof melody);
    memset(&news, 0, sizeof news);
    newest = CALL_NONE;
    called = false;
    want_hearts = want_points = want_name = 0;
    pthread_mutex_lock(&input_lock);
    head = tail = 0;
    touch_reset();
    s_down = false;
    s_left = 0;
    pthread_mutex_unlock(&input_lock);
    ios_pix_camera_reset();
    update_sensor();
    running = reset();
    if (!running) { free(flash); flash = NULL; }
    return running;
}
void ios_pix_stop(void) {
    if (!running) return;
    running = false;
    ios_pix_link_enable(false);
    camera_ttl = 0;
    ram_free_all();
    free(flash);
    flash = NULL;
    ios_pix_camera_reset();
    update_sensor();
}

static void picture(void) {
    uint16_t frame[128 * 128];
    pix_picture565(frame);
    if (memcmp(frame, g_last, sizeof frame)) {
        memcpy(g_last, frame, sizeof frame);
        g_seq++;
    }
}
uint32_t ios_pix_get_frame_rgba(uint8_t *out) {
    if (out) for (int i = 0; i < 128 * 128; i++) {
        unsigned p = g_last[i];
        out[i*4] = (p >> 11) * 255 / 31;
        out[i*4+1] = ((p >> 5) & 63) * 255 / 63;
        out[i*4+2] = (p & 31) * 255 / 31;
        out[i*4+3] = 255;
    }
    return g_seq;
}

/* No black screen (Salvador, Dec 2026). Left alone, the toy switches itself off
 * and a press wakes it (toy_frame), but it then took 1.2 s through black and
 * its title to show the room again. The last picture stays up instead and the
 * toy hurries through it, up to DOZE_SPEED extra frames at a time while it is
 * silent, with its clock standing still so its time stays right. Buttons
 * meanwhile wait. If the room isn't back after DOZE_MAX frames, the screen
 * shows what there is. */
#define DOZE_SPEED 7
#define DOZE_MAX 225
static uint32_t doze_steady, doze_last;
static bool doze_lit, doze_titled;
static uint32_t brightness(void) {
    uint16_t frame[128 * 128];
    uint32_t sum = 0;
    pix_picture565(frame);
    for (uint32_t i = 0; i < 128 * 128; i += 7) sum += (frame[i] >> 11) + ((frame[i] >> 6) & 31) + (frame[i] & 31);
    return sum;
}
static void doze_step(void) {
    if (!pix_power()) {
        if (!doze) { doze = 1; doze_last = 0; }
        doze_steady = 0;
        doze_lit = doze_titled = false;
    }
    if (!doze) return;
    uint32_t b = pix_power() ? brightness() : 0;
    if (b) doze_lit = true;
    else if (doze_lit) doze_titled = true; /* the title has come and gone */
    uint32_t d = b > doze_last ? b - doze_last : doze_last - b;
    doze_steady = b && d <= doze_last / 64 + 1 ? doze_steady + 1 : 0;
    doze_last = b;
    /* the title only shows for a moment: anything that stays is a screen too */
    if (++doze > DOZE_MAX || doze_steady >= (doze_titled ? 6u : 40u)) doze = 0;
}

/* One frame of the toy. extra: hurried, see above. */
static bool toy_frame(bool extra, bool *loud) {
    int pressed = doze ? 0 : contacts();
    /* Tomomix: keep the screen on while the page is shown. The toy switches itself off when idle and a
       button press wakes it; give it that press for one frame (released before it reads the buttons). */
    if (!pressed && !pix_power()) pressed = PIX_BUTTON_A;
    pix_buttons(pressed);
    do_requests();
    if (extra) pix_set_clock(pix_clock() - PIX_FRAME_TICKS); /* pix_frame adds it back first */
    if (pix_frame()) return false;
    hear_call();
    if (speed > 1 && !extra) pix_set_clock(pix_clock() + (int64_t)(speed - 1) * PIX_FRAME_TICKS);
    *loud = push_frame_sound(extra);
    uint64_t count = pix_stat(PIX_STAT_CAMERA_FRAMES);
    if (count > last_camera_count) camera_ttl = 18;
    else if (camera_ttl) camera_ttl--;
    last_camera_count = count;
    doze_step();
    return true;
}

/* Host ticks at 60 Hz. The Pix display/RTC runs at 75 Hz. */
uint32_t ios_pix_run_frames(uint32_t frames, uint32_t max_ms) {
    /* One complete host step per call. */
    if (!running) return 0;
    clock_t start = clock();
    bool loud = false;
    for (uint32_t i = 0; i < frames; i++) {
        update_sensor();
        phase += 75;
        while (phase >= 60) {
            phase -= 60;
            if (!toy_frame(false, &loud)) return i;
        }
        /* Live only, and not connected: there both toys' frames go in step. */
        for (int extra = 0; doze && !loud && !linked && max_ms && extra < DOZE_SPEED; extra++) {
            if ((uint64_t)(clock() - start) * 1000u / CLOCKS_PER_SEC >= max_ms) break;
            if (!toy_frame(true, &loud)) return i;
        }
    }
    if (!doze) picture();
    return frames;
}

double ios_pix_fill_hearts_closed(void) {
    const PetData *d = pix_rom_id() == PIX_ROM_ID_PARTY ? &party_pet : &wave2_pet;
    uint32_t here = 0;
    for (uint32_t i = 1; i <= REQUEST_FRAMES; i++) {
        if (ios_pix_run_frames(1, 0) != 1) return -1;
        here = pix_power() && pet_get(d->character, 2) ? here + 1 : 0;
        /* Two seconds, so the toy is done reading it back. */
        if (here >= 120) return fill_hearts(d) ? i / 60.0 : -1;
    }
    return -1;
}

/* Fast-forward sleeping intervals only up to the next RTC interrupt. */
uint32_t ios_pix_advance(uint32_t frames) {
    uint32_t done = 0;
    pix_buttons(0);
    while (done < frames) {
        if (!pix_power()) {
            int64_t wake = pix_wake_frames();
            uint32_t skip = frames - done;
            if (wake > 0 && wake <= skip) skip = (uint32_t)wake - 1;
            if (skip) {
                pix_set_clock(pix_clock() + (int64_t)skip * PIX_FRAME_TICKS);
                done += skip;
                continue;
            }
        }
        if (pix_frame()) break;
        look_for_news(hear_call());
        int16_t discard[1024];
        pix_audio(discard, 1024);
        done++;
    }
    picture();
    return done;
}


/* Both saves carry a sparse flash overlay. A session is self-contained
 * even if the application was terminated between the two atomic writes.
 * All supported targets use little-endian words. */
static uint32_t word(const uint8_t *p) { uint32_t v; memcpy(&v,p,4); return v; }
static void put_word(uint8_t *p, uint32_t v) { memcpy(p,&v,4); }

typedef struct { uint8_t *p; uint32_t left; } Stream;
static int write_chunk(void *ctx, const void *p, uint32_t n) {
    Stream *s = ctx;
    if (n > s->left) return 1;
    memcpy(s->p, p, n);
    s->p += n;
    s->left -= n;
    return 0;
}
static int read_chunk(void *ctx, void *p, uint32_t n) {
    Stream *s = ctx;
    if (n > s->left) return 1;
    memcpy(p, s->p, n);
    s->p += n;
    s->left -= n;
    return 0;
}

uint32_t ios_pix_save_game(uint8_t *out, uint32_t len) {
    if (!running) return 0;
    for (int n = pix_flash_dirty(0); n >= 0; n = pix_flash_dirty(n+1)) changed[n] = 1;
    uint32_t count = 0;
    for (int n = 0; n < PIX_FLASH_PAGES; n++) count += changed[n];
    uint32_t need = 20 + count * 4100;
    if (!out) return need;
    if (len < need) return 0;
    memcpy(out, "TMPXGM01", 8);
    put_word(out+8, base_crc);
    put_word(out+12, count);
    uint8_t *p = out + 16;
    for (int n = 0; n < PIX_FLASH_PAGES; n++) if (changed[n]) {
        put_word(p, n);
        memcpy(p+4, page(NULL,n), 4096);
        p += 4100;
    }
    put_word(p, (uint32_t)crc32(0,out,need-4));
    return need;
}

uint32_t ios_pix_save_state(uint8_t *out, uint32_t len) {
    if (!running) return 0;
    snd_set_rate(CORE_RATE); /* always saved so (session_ok); push_frame_sound sets the phone's again */
    uint32_t game = ios_pix_save_game(NULL,0);
    uint32_t need = game + pix_state_size();
    if (!out) return need;
    if (len < need || ios_pix_save_game(out,game) != game) return 0;
    Stream s = {out + game, need - game};
    if (pix_state_save(write_chunk,&s) || s.left) return 0;
    return need;
}

static uint32_t overlay_size(const uint8_t *p, uint32_t len, uint32_t id) {
    if (!p || len < 20 || memcmp(p,"TMPXGM01",8) || word(p+8) != id) return 0;
    uint32_t count = word(p+12);
    if (count > PIX_FLASH_PAGES) return 0;
    uint32_t n = 20 + count * 4100;
    if (len < n || word(p+n-4) != crc32(0,p,n-4)) return 0;
    uint32_t previous = 0;
    for (uint32_t i = 0; i < count; i++) {
        uint32_t index = word(p+16+4100*i);
        if (index >= PIX_FLASH_PAGES || (i && index <= previous)) return 0;
        previous = index;
    }
    return n;
}
static bool session_ok(const uint8_t *p, uint32_t len, uint32_t expected_id) {
    if (len < 36 || word(p) != PIX_STATE_MAGIC || word(p+8) != expected_id ||
        word(p+12) != sizeof(PixState) || word(p+16) != arm_state_size() ||
        word(p+20) != CORE_RATE || word(p+24) > 2161) return false;
    uint32_t layout = (4u << 24) ^ (uint32_t)sizeof(PixState) ^ (PIX_PTR_BYTES << 20);
    if (word(p+4) != layout || len != 36 + arm_state_size() + sizeof(PixState) +
        PIX_BOOT_BYTES + 4100 * word(p+24)) return false;
    return word(p+len-4) == crc32(0,p,len-4);
}
bool ios_pix_validate_save(const uint8_t *rom, uint32_t len, const uint8_t *game,
                           uint32_t glen, const uint8_t *state, uint32_t slen) {
    uint32_t id = firmware_id(rom, len);
    if (!id || !glen || overlay_size(game,glen,(uint32_t)crc32(0,rom,len)) != glen) return false;
    return !slen || (state && slen > glen && !memcmp(game,state,glen) && session_ok(state+glen,slen-glen,id));
}
static void apply_overlay(const uint8_t *p) {
    for (uint32_t i = 0; i < word(p+12); i++) {
        const uint8_t *record = p+16+4100*i;
        uint32_t n = word(record);
        changed[n] = 1;
        memcpy(page(NULL,n),record+4,4096);
    }
}
bool ios_pix_load_game(const uint8_t *game, uint32_t len) {
    if (!running || !len || overlay_size(game,len,base_crc) != len) return false;
    apply_overlay(game);
    return reset();
}
bool ios_pix_load_state(const uint8_t *buf, uint32_t len) {
    if (!running) return false;
    uint32_t n = overlay_size(buf,len,base_crc);
    if (!n || !session_ok(buf+n,len-n,pix_rom_id())) return false;
    Stream s = {(uint8_t *)buf+n,len-n};
    if (pix_state_load(read_chunk,&s) || s.left) {
        reset();
        return false;
    }
    apply_overlay(buf);
    memset(&news, 0, sizeof news);
    look_for_news(false);
    last_camera_count = pix_stat(PIX_STAT_CAMERA_FRAMES);
    pix_buttons(0);
    doze = 0;
    picture();
    return true;
}
