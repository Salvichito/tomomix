/* Tamagotchi Meets / On: T18Emu. Port of the iOS T18EmulatorEngine.
 * Global-state core: a second one only on its other copy (Eng.copy, fam_gate). */
#include "host.h"
#include "ios_t18.h"
void web_ble_frame(void);
bool web_ble_on(void);
void web_ble_write_one(void);
#include "audio.h"
#include <stdlib.h>
#include <string.h>

#define T18_N (128 * 128 * 4)

typedef struct {
    uint64_t frames;
    bool link_core;   /* the core's infrared port is plugged in (ios_t18_link_enable) */
    uint8_t last_mask;
    uint32_t last_seq;
    int last_backlight;
    bool att_known, att;
    uint64_t wake_tap_until, next_wake_allowed;
    bool want_hearts;          /* "Fill Hearts" asked for, see f18_frame */
    uint64_t frames_on;
    bool off_known; uint64_t off_since;
    int sound_fast;
    uint64_t boost_until;
    bool boosted;
    bool capturing;
} T18;
#define T18P(e) ((T18 *)(e)->priv)

static void set_clock_now(const Eng *e) {
    int t[6]; local_time_now(e, t);
    ios_t18_set_time(t[0], t[1], t[2], t[3], t[4], t[5]);
}

static bool f18_boot(Eng *e) {
    char rom[600], st[600], fl[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".t18state");
    path_of(e, fl, sizeof fl, "saves", ".t18flash");
    uint32_t n = 0;
    uint8_t *data = read_file(rom, &n);
    if (!data) return false;
    bool ok = ios_t18_start(data, n);
    free(data);
    if (!ok) return false;
    uint8_t *flash = read_file(fl, &n);
    if (flash) { ios_t18_flash_load(flash, n); free(flash); }
    bool resumed = false;
    uint8_t *state = read_file(st, &n);
    if (state) { resumed = ios_t18_load_state(state, n); free(state); }
    if (!resumed) set_clock_now(e);
    T18 *t = calloc(1, sizeof *t);
    t->last_seq = 0xFFFFFFFF;
    t->last_backlight = -1;
    t->next_wake_allowed = 36;
    t->sound_fast = -1;
    e->priv = t;
    input_set_timing(&e->input, 60, 25);
    return true;
}

static double f18_catchup(Eng *e, double secs, double budget, bool *called) {
    T18 *t = T18P(e);
    if (secs < 0.1) return 0;
    double deadline = now_secs() + budget;
    long steps = (long)(secs * 2), done = 0;
    while (done < steps) {
        if (ios_t18_run_calls(500000)) *called = true;
        done++;
        catch_up_look(e, ios_t18_stage(), done / 2.0, *called);
        if (done % 8 == 0 && (now_secs() >= deadline || e->stop)) break;
    }
    t->att = ios_t18_attention(); t->att_known = true;
    return done / 2.0;
}

static void f18_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    T18 *t = T18P(e);
    /* Live play starts: keep-awake, and Settings -> Speed (the game clock
     * only). Never during catch-up, which runs before the first frame on a
     * fresh core and so stays at real time, like iOS. */
    if (t->frames == 0) { ios_t18_set_keep_awake(e->stay_awake); ios_t18_set_clock_mult(e->rtc_mult > 0 ? e->rtc_mult : 1); }
    uint64_t f = t->frames;
    /* The game switches itself off; one short C press wakes it (like the
     * iOS engine), at most once a minute. */
    if (mask == 0 && f >= t->next_wake_allowed && !ios_t18_power()) {
        if (t->off_known && (f - t->off_since >= 30 || f < 60)) {
            t->wake_tap_until = f + 6;
            t->next_wake_allowed = f + 3600;
            t->off_known = false;
        } else if (!t->off_known) { t->off_known = true; t->off_since = f; }
    } else if (ios_t18_power()) t->off_known = false;
    /* "Fill Hearts": a toy that is off reloads the pet from its flash ~0.2 s
     * after it wakes, over anything written before, so wake it and fill
     * once it has been on for half a second (like the iOS engine). */
    t->frames_on = ios_t18_power() ? t->frames_on + 1 : 0;
    if (t->want_hearts && mask == 0 && !t->frames_on && f >= t->wake_tap_until + 60) t->wake_tap_until = f + 6;
    if (mask == 0 && f < t->wake_tap_until) mask = 1 << 2;
    if (mask) t->boost_until = f + 90;
    bool want_boost = f < t->boost_until;
    if (want_boost != t->boosted) { ios_t18_set_cpu_boost(want_boost ? 4 : 1); t->boosted = want_boost; }
    if (mask != t->last_mask) { ios_t18_set_buttons(mask & 7); t->last_mask = mask; }

    /* In a quick connection this frame may be taken back, and what was asked for with it: later. */
    if (!e->copies) {
        pthread_mutex_lock(&e->req_lock);
        int points = e->req_points; e->req_points = -1;
        if (e->req_hearts) { t->want_hearts = true; e->req_hearts = false; }
        int nlen = e->req_name_len; uint8_t name[32]; memcpy(name, e->req_name, sizeof name); e->req_name_len = 0;
        pthread_mutex_unlock(&e->req_lock);
        if (points >= 0) ios_t18_set_points(points);
        if (t->want_hearts && t->frames_on >= 30) { ios_t18_fill_hearts(); t->want_hearts = false; }
        if (nlen) ios_t18_set_owner_name(name, (uint32_t)nlen);
        /* a marriage asked for (marry_jni.c); its steps then run inside ios_t18_run_us */
        pthread_mutex_lock(&e->req_lock);
        int mm = e->req_mm; e->req_mm = 0;
        ios_t18_mm_spec spec;
        memset(&spec, 0, sizeof spec);
        memcpy(spec.ids, e->req_mm_ids, sizeof spec.ids); memcpy(spec.palette, e->req_mm_pal, sizeof spec.palette);
        spec.baby_sex = (uint8_t)e->req_mm_sex; spec.english = e->req_mm_english != 0; spec.dna_type = e->req_mm_dna;
        uint32_t seed = (uint32_t)e->req_mm_seed;
        pthread_mutex_unlock(&e->req_lock);
        if (mm == -1) ios_t18_mm_cancel();
        else if (mm > 0) { ios_t18_mm_seed(seed); ios_t18_mm_begin(&spec, mm - 1); }
    }

    /* Connect (as fam_v3.c): the other Tama's infrared in before the frame, this one's out after it. Fast-forward
     * runs no extra frame while linked: the two Tamas step one frame per frame together. */
    if (e->link_on != t->link_core) { t->link_core = e->link_on; ios_t18_link_enable(t->link_core); }
    if (e->link_on) {
        pthread_mutex_lock(&e->link_lock);
        if (e->link_in_len) { ios_t18_link_give(e->link_in, (uint32_t)e->link_in_len); e->link_in_len = 0; }
        pthread_mutex_unlock(&e->link_lock);
    }
    if (web_ble_on() && !e->quiet) { web_ble_write_one(); ios_t18_run_us(8333); web_ble_write_one(); ios_t18_run_us(8334); }
    else ios_t18_run_us(16667);
    t->frames++;
    e->live_secs += 1.0 / 60;
    if (!e->quiet) web_ble_frame();   /* Mixing Meets in the app's browser (web_ble.c) */
    {
        uint8_t buf[512];
        uint32_t n = ios_t18_link_take(buf, sizeof buf);
        if (e->link_on && n) {
            pthread_mutex_lock(&e->link_lock);
            if (e->link_out_len + (int)n <= (int)sizeof e->link_out) {
                memcpy(e->link_out + e->link_out_len, buf, n);
                e->link_out_len += n;
            }
            pthread_mutex_unlock(&e->link_lock);
        }
    }
    if (fast && !e->link_on) {
        ios_t18_run_us(16667);
        t->frames++;
        e->live_secs += 1.0 / 60;
        e->ff_extra_secs += 1.0 / 60;
    }
    if (t->sound_fast != fast) { ios_t18_sound_speed(fast ? 2 : 1); t->sound_fast = fast; }
    bool want = audio_wanted(e->audio) && !e->hush;
    if (want != t->capturing) { ios_t18_sound_capture(want); t->capturing = want; }
    if (t->frames % 30 == 0) {
        bool a = ios_t18_attention();
        if (t->att_known && a && !t->att) *called = true;
        t->att = a; t->att_known = true;
    }
}

/* Quick connections (link_quick.c). */
static size_t f18_copy_size(Eng *e) { (void)e; return sizeof(T18) + ios_t18_copy_size(); }

static void f18_copy_save(Eng *e, uint8_t *to, uint32_t frame, uint32_t settled) {
    memcpy(to, T18P(e), sizeof(T18));
    ios_t18_copy_save(to + sizeof(T18), frame, settled);
}

static void f18_copy_load(Eng *e, const uint8_t *from, uint32_t frame) {
    T18 *t = T18P(e), now = *t;
    memcpy(t, from, sizeof *t);
    /* What the screen and the speaker last got isn't the toy's. */
    t->last_seq = now.last_seq; t->last_backlight = now.last_backlight;
    t->sound_fast = now.sound_fast; t->capturing = now.capturing;
    ios_t18_copy_load(from + sizeof *t, frame);
}

static void f18_copy_end(Eng *e) { (void)e; ios_t18_copy_end(); }

static int f18_render(Eng *e, uint8_t *out, bool *changed) {
    T18 *t = T18P(e);
    uint32_t seq = ios_t18_get_frame(NULL);
    int bl = ios_t18_backlight();
    *changed = seq != t->last_seq || bl != t->last_backlight;
    if (*changed) {
        t->last_seq = seq;
        t->last_backlight = bl;
        ios_t18_get_frame_rgba(out);
        for (int i = 0; i < 128 * 128; i++) out[i * 4 + 3] = 0xFF;
    }
    return T18_N;
}

static bool f18_save(Eng *e) {
    char st[600], fl[600];
    path_of(e, st, sizeof st, "saves", ".t18state");
    path_of(e, fl, sizeof fl, "saves", ".t18flash");
    bool ok = false;
    uint32_t need = ios_t18_save_state(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = ios_t18_save_state(b, need);
        ok = w && write_file_atomic(st, b, w);
        free(b);
    }
    need = ios_t18_flash_save(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = ios_t18_flash_save(b, need);
        if (w) write_file_atomic(fl, b, w);
        free(b);
    }
    return ok;
}

static void f18_release(Eng *e) {
    ios_t18_sound_live(false, 0);
    ios_t18_stop();
    free(e->priv);
    e->priv = NULL;
}

static uint32_t f18_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    if (restarted) ios_t18_sound_skip_to(1920);
    return ios_t18_sound_pull(out, n, 1920);
}
static void f18_sound_live(Eng *e, bool on, int rate) { ios_t18_sound_live(on, (uint32_t)rate); }
static bool f18_busy(Eng *e) { return ios_t18_sound_busy(); }
static bool f18_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) {
    ios_t18_set_time(y, mo, d, h, mi, s);
    return true;
}
static int f18_get_points(Eng *e) { return ios_t18_get_points(); }
static void f18_apply(Eng *e) {
    if (T18P(e) && T18P(e)->frames) { ios_t18_set_keep_awake(e->stay_awake); ios_t18_set_clock_mult(e->rtc_mult > 0 ? e->rtc_mult : 1); }
}

const FamOps fam_t18_ops = {
    .boot = f18_boot, .catchup = f18_catchup, .frame = f18_frame, .render = f18_render,
    .save = f18_save, .release = f18_release, .pcm = f18_pcm, .sound_live = f18_sound_live,
    .sound_busy = f18_busy, .set_clock = f18_set_clock, .get_points = f18_get_points,
    .apply_settings = f18_apply,
    .copy_size = f18_copy_size, .copy_save = f18_copy_save, .copy_load = f18_copy_load, .copy_end = f18_copy_end,
};
