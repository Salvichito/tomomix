/* Tomomix port: see include/ios_pix.h. Not upstream source (CREDITS.md). */
#include "ios_pix.h"
#include "pix_internal.h"
#include "call_melody.h"
#include <zlib.h>
#include <stdatomic.h>

#include <stdlib.h>
#include <string.h>
#include <time.h>

#include <pthread.h>
static bool running;
static uint16_t g_last[IOS_PIX_LCD_SIDE * IOS_PIX_LCD_SIDE];
static uint32_t g_seq;

#define CORE_RATE 48000u
#define FRAME_SAMPLES (1024u)

/* ---- sound ---- */
#define RING 16384u
static int16_t s_ring[RING];
static uint32_t s_w, s_r;
static uint32_t s_rfrac;
static int32_t s_last;
static _Atomic bool s_live;
static bool s_capture;
static uint32_t s_rate = 48000, s_speed = 1, s_frame_no;
static _Atomic uint32_t s_quiet_ms = 100000;

static void push_frame_sound(void) {
    int16_t buf[FRAME_SAMPLES];
    uint32_t count = pix_audio(buf, FRAME_SAMPLES);
    bool loud = false;
    for (uint32_t i = 0; i < count; i++) if (buf[i] > 64 || buf[i] < -64) { loud = true; break; }
    if (loud) s_quiet_ms = 0; else if (s_quiet_ms < 100000) s_quiet_ms += 13;
    if (!s_capture) return;
    if (s_speed > 1 && (s_frame_no++ % s_speed) != 0) return;
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_RELAXED);
    if (w - __atomic_load_n(&s_r, __ATOMIC_ACQUIRE) + count > RING) return;
    for (uint32_t i = 0; i < count; i++) { s_ring[w & (RING - 1)] = buf[i]; w++; }
    __atomic_store_n(&s_w, w, __ATOMIC_RELEASE);
}

void ios_pix_sound_live(bool on, uint32_t sample_rate) {
    s_live = on; s_capture = on; s_speed = 1; s_frame_no = 0;
    if (sample_rate) s_rate = sample_rate;
    s_r = s_w = s_rfrac = 0; s_last = 0; s_quiet_ms = 100000;
}
void ios_pix_sound_capture(bool on) { s_capture = on && s_live; }
void ios_pix_sound_speed(uint32_t k) { s_speed = k < 1 ? 1 : (k > 8 ? 8 : k); }
bool ios_pix_sound_busy(void) { return s_live && s_quiet_ms < 200; }
void ios_pix_sound_skip_to(uint32_t keep) {
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE);
    if (w - __atomic_load_n(&s_r, __ATOMIC_RELAXED) > keep) { __atomic_store_n(&s_r, w - keep, __ATOMIC_RELEASE); s_rfrac = 0; }
}

/* target is in output samples; the ring holds CORE_RATE samples. */
uint32_t ios_pix_sound_pull(int16_t *out, uint32_t n, uint32_t target) {
    uint32_t read = __atomic_load_n(&s_r, __ATOMIC_RELAXED);
    uint32_t w = __atomic_load_n(&s_w, __ATOMIC_ACQUIRE), have = w - read;
    uint32_t base = (uint32_t)(((uint64_t)CORE_RATE << 16) / (s_rate ? s_rate : 48000)), step = base;
    uint32_t t = (uint32_t)((uint64_t)target * CORE_RATE / (s_rate ? s_rate : 48000));
    if (t) {
        uint32_t hard = RING * 3 / 4;
        if (have > hard) { read = w - t; have = t; s_rfrac = 0; }
        if      (have < t / 2)     step = (uint32_t)((uint64_t)base * 60293 >> 16);
        else if (have < t * 3 / 4) step = (uint32_t)((uint64_t)base * 62915 >> 16);
        else if (have > t * 3)     step = (uint32_t)((uint64_t)base * 66847 >> 16);
    }
    uint32_t real = 0;
    for (uint32_t i = 0; i < n; i++) {
        have = w - read;
        if (have >= 2) {
            int32_t a = s_ring[read & (RING - 1)], b = s_ring[(read + 1) & (RING - 1)];
            int32_t v = a + (int32_t)(((int64_t)(b - a) * s_rfrac) >> 16);
            out[i] = (int16_t)v; s_last = v;
            s_rfrac += step; read += s_rfrac >> 16; s_rfrac &= 0xFFFF;
            real++;
        } else {
            s_last = (s_last * 255) / 256;
            out[i] = (int16_t)s_last;
        }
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

static void update_sensor(void) {
    pthread_mutex_lock(&camera_lock);
    if (camera_pending) {
        memcpy(camera, incoming, sizeof camera);
        camera_pending = false;
    }
    pthread_mutex_unlock(&camera_lock);
}

/* Deliver short taps long enough for the firmware to sample them. A slide
 * visits each contact in order, including B even on a very quick flick. */
static pthread_mutex_t input_lock = PTHREAD_MUTEX_INITIALIZER;
static uint8_t queue[16], held;
static int head, tail, ticks, action;
void ios_pix_gesture(int code) {
    if (code != 1 && code != 2 && code != 4 && code != 5 && code != 6 && code != 8) return;
    pthread_mutex_lock(&input_lock);
    int next = (tail + 1) % 16;
    if (next != head) {
        queue[tail] = code;
        tail = next;
    }
    pthread_mutex_unlock(&input_lock);
}
void ios_pix_set_buttons(int mask) { held = mask & 7; }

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
    if (!action) return held;
    bool slide = action == 5 || action == 6;
    int duration = slide ? 15 : 9;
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
static void hear_call(void) {
    const Sound *s = &M.snd;
    bool on = pix_power() && s->on && s->P;
    if (call_melody(&melody, on ? (float)(hw_cpu_hz() / s->P) : 0)) called = true;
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

bool ios_pix_start(const uint8_t *rom, uint32_t len) {
    if (running || !firmware_id(rom, len)) return false;
    flash = malloc(len);
    if (!flash) return false;
    memcpy(flash, rom, len);
    base_crc = (uint32_t)crc32(0, rom, len);
    memset(changed, 0, sizeof changed);
    memset(g_last, 0, sizeof g_last);
    g_seq++;
    phase = held = action = camera_ttl = last_camera_count = 0;
    memset(&melody, 0, sizeof melody);
    called = false;
    pthread_mutex_lock(&input_lock);
    head = tail = 0;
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

/* Host ticks at 60 Hz. The Pix display/RTC runs at 75 Hz. */
uint32_t ios_pix_run_frames(uint32_t frames, uint32_t max_ms) {
    (void)max_ms; /* One complete host step per call. */
    if (!running) return 0;
    for (uint32_t i = 0; i < frames; i++) {
        update_sensor();
        phase += 75;
        while (phase >= 60) {
            phase -= 60;
            int pressed = contacts();
            /* Tomomix: keep the screen on while the page is shown. The toy switches itself off when idle and a
               button press wakes it; give it that press for one frame (released before it reads the buttons). */
            if (!pressed && !pix_power()) pressed = PIX_BUTTON_A;
            pix_buttons(pressed);
            if (pix_frame()) return i;
            hear_call();
            if (speed > 1) pix_set_clock(pix_clock() + (int64_t)(speed - 1) * PIX_FRAME_TICKS);
            push_frame_sound();
            uint64_t count = pix_stat(PIX_STAT_CAMERA_FRAMES);
            if (count > last_camera_count) camera_ttl = 18;
            else if (camera_ttl) camera_ttl--;
            last_camera_count = count;
        }
    }
    picture();
    return frames;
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
        hear_call();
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
    uint32_t layout = (4u << 24) ^ (uint32_t)sizeof(PixState) ^ ((uint32_t)sizeof(void *) << 20);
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
    last_camera_count = pix_stat(PIX_STAT_CAMERA_FRAMES);
    pix_buttons(0);
    picture();
    return true;
}
