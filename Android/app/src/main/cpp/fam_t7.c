/* Tama-Go / Tamagotchi Friends: T7Emu. Port of the iOS T7EmulatorEngine.
 * Global-state core: a second one only on its other copy (Eng.copy, fam_gate). */
#include "host.h"
#include "ios_t7.h"
#include "t7.h"
#include "icon_nav.h"
#include "audio.h"
#include <stdlib.h>
#include <string.h>

#define T7_W IOS_T7_LCD_WIDTH
#define T7_ROWS IOS_T7_LCD_HEIGHT
#define T7_N (T7_W * T7_ROWS + IOS_T7_ICON_COUNT)

typedef struct {
    uint8_t last_mask;
    uint64_t frames;
    icon_nav_t nav;
    bool att_known, att;
    uint8_t why; /* ios_t7_call_reasons */
    bool sick; /* like att */
    bool hatched; /* like att */
    int sound_fast;
    bool capturing;
    uint8_t last[T7_N];
    uint16_t lights;
    uint8_t *fig_wait;            /* a figure waiting to go on... */
    uint32_t fig_wait_len;
    uint64_t fig_at;              /* ...at this frame (swap = unplug, wait, plug) */
    uint32_t link_activity;       /* ios_t7_link_activity, last seen... */
    uint64_t link_listening;      /* ...going up at this frame */
} T7;

/* Like the real toy: a swap takes the old figure off and waits a moment. */
#define FIG_SWAP_FRAMES 150

/* A packet from the other Tama is only handed over while this one is
 * listening on its connection screen (1.5 s, as iOS), so an old one can't
 * wait around for the next connection. */
#define LINK_LISTEN_FRAMES 90

#define T7P(e) ((T7 *)(e)->priv)

static bool f7_boot(Eng *e) {
    char rom[600], st[600], ee[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".t7state");
    path_of(e, ee, sizeof ee, "saves", ".t7eeprom");
    uint32_t n = 0;
    uint8_t *data = read_file(rom, &n);
    if (!data) return false;
    bool ok = ios_t7_start(data, n);
    free(data);
    if (!ok) return false;
    uint8_t *eep = read_file(ee, &n);
    if (eep) { ios_t7_eeprom_load(eep, n); free(eep); }
    uint8_t *state = read_file(st, &n);
    if (state) { ios_t7_load_state(state, n); free(state); }
    T7 *t = calloc(1, sizeof *t);
    t->sound_fast = -1;
    e->priv = t;
    /* Plugged in from the start: no "figure arrived" scene each launch. */
    uint8_t *fig; uint32_t flen;
    if (take_figure(e, &fig, &flen) && fig) { ios_t7_figure_insert(fig, flen); free(fig); }
    /* The game looks at the buttons only between drawings: shorter presses
     * or gaps got lost (measured, see T7EmulatorEngine.swift). */
    input_set_timing(&e->input, 160, 70);
    input_set_fast_taps(&e->input, 100);
    return true;
}

static double f7_catchup(Eng *e, double secs, double budget, bool *called) {
    T7 *t = T7P(e);
    if (secs < 1.0 / 60) return 0;
    double deadline = now_secs() + budget;
    long target = (long)(secs * 60), f = 0;
    while (f < target) {
        /* Half a second at once: the core skips ahead further that way. */
        long n = target - f < 30 ? target - f : 30;
        ios_t7_step_frames((uint32_t)n);
        f += n;
        if (f % 30 == 0) {
            bool a = ios_t7_attention_on(), sick = ios_t7_is_sick();
            /* The bell stays lit when it wants something else too. */
            uint8_t why = ios_t7_call_reasons();
            /* Hatching is silent: it just waits for a button. */
            bool hatched = ios_t7_hatched();
            if (t->att_known && ((a && (!t->att || (why & ~t->why))) || (sick && !t->sick) || (hatched && !t->hatched))) *called = true;
            t->att = a; t->sick = sick; t->why = why; t->hatched = hatched; t->att_known = true;
            if (catch_up_look(e, ios_t7_stage(), f / 60.0, *called)) break;
        }
        if (now_secs() >= deadline || e->stop) break;
    }
    return f / 60.0;
}

static void write_points(int value) {
    int rest = value;
    for (int i = 0; i < 4; i++) {
        int low = rest % 10; rest /= 10;
        int high = rest % 10; rest /= 10;
        t7_ram_write((uint16_t)(0x320 + i), (uint8_t)(high << 4 | low));
    }
}

static void f7_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    T7 *t = T7P(e);
    uint32_t us = (uint32_t)(t->frames * 16667);
    pthread_mutex_lock(&e->req_lock);
    int light = e->req_nav_light; e->req_nav_light = -1;
    int points = e->req_points; e->req_points = -1;
    bool hearts = e->req_hearts; e->req_hearts = false;
    bool tap = e->req_tap; e->req_tap = false;
    int nlen = e->req_name_len; uint8_t name[32]; memcpy(name, e->req_name, sizeof name); e->req_name_len = 0;
    pthread_mutex_unlock(&e->req_lock);
    if (light >= 0) icon_nav_start(&t->nav, (uint8_t)light, 9, us);
    if (icon_nav_active(&t->nav)) {
        if (mask) icon_nav_cancel(&t->nav);
        else mask = icon_nav_tick(&t->nav, us, t->lights);
    }
    uint8_t changed = (mask ^ t->last_mask) & 7;
    for (int b = 0; b < 3; b++) if (changed & (1 << b)) ios_t7_set_button(b, (mask >> b) & 1);
    t->last_mask = mask;
    if (points >= 0) write_points(points);
    if (hearts) ios_t7_fill_hearts();
    if (tap && !e->link_on) ios_t7_random_tap(arc4random());
    for (int i = 0; i < nlen; i++) t7_ram_write((uint16_t)(0x308 + i), name[i]);
    uint8_t *fig; uint32_t flen;
    if (take_figure(e, &fig, &flen)) {
        ios_t7_figure_remove();
        free(t->fig_wait);
        t->fig_wait = fig; t->fig_wait_len = flen;
        t->fig_at = t->frames + FIG_SWAP_FRAMES;
    }
    if (t->fig_wait && t->frames >= t->fig_at) {
        ios_t7_figure_insert(t->fig_wait, t->fig_wait_len);
        free(t->fig_wait); t->fig_wait = NULL;
    }

    if (e->link_on) {
        pthread_mutex_lock(&e->link_lock);
        if (e->link_in_len >= 32) {
            if (t->frames - t->link_listening < LINK_LISTEN_FRAMES) ios_t7_link_give(e->link_in);
            memmove(e->link_in, e->link_in + 32, e->link_in_len - 32);
            e->link_in_len -= 32;
        }
        pthread_mutex_unlock(&e->link_lock);
    }
    ios_t7_step_frame();
    t->frames++;
    e->live_secs += 1.0 / 60;
    int tapped = ios_t7_random_tap_result();
    if (tapped == IOS_T7_TAP_MISSED) e->tap_event = EV_TAP_MISSED;
    if (tapped == IOS_T7_TAP_NONE_LEFT) e->tap_event = EV_TAP_NONE_LEFT;
    uint32_t activity = ios_t7_link_activity();
    if (activity != t->link_activity) { t->link_activity = activity; t->link_listening = t->frames; }
    if (e->link_on) {
        uint8_t pkt[32];
        if (ios_t7_link_take(pkt)) {
            pthread_mutex_lock(&e->link_lock);
            if (e->link_out_len + 32 <= (int)sizeof e->link_out) {
                memcpy(e->link_out + e->link_out_len, pkt, 32);
                e->link_out_len += 32;
            }
            pthread_mutex_unlock(&e->link_lock);
        }
    }
    /* Never while linked: the two toys step one frame for one frame, and any
     * extra frames made the connection fail. */
    if (e->link_on) fast = false;
    int speed = e->link_on ? 1 : whole_device_speed(e);
    if (speed > 1) {
        /* Settings → Speed: the extra frames, stopping once ~10 ms of this
         * 16.7 ms frame is used, so a slower phone runs it a bit slower
         * instead of falling behind. Not counted in live_secs: the lead is
         * kept for good, like Speed on the color devices. */
        int64_t t0 = host_mono_ns();
        for (int i = 1; i < speed && host_mono_ns() - t0 < 10000000; i++) {
        ios_t7_step_frame();
        t->frames++;
        }
    } else if (fast) {
        ios_t7_step_frame();
        t->frames++;
        e->live_secs += 1.0 / 60;
        e->ff_extra_secs += 1.0 / 60;
    }
    bool a = ios_t7_attention_on();
    if (t->att_known && a && !t->att) *called = true;
    t->att = a; t->sick = ios_t7_is_sick(); t->why = ios_t7_call_reasons(); t->hatched = ios_t7_hatched(); t->att_known = true;
    int k = speed > 1 ? speed : fast ? 2 : 1;
    if (t->sound_fast != (k > 1)) { ios_t7_sound_speed(k > 1 ? 2 : 1); t->sound_fast = k > 1; }
    e->muted = k > 2;
    bool want = audio_wanted(e->audio);
    if (want != t->capturing) { ios_t7_sound_capture(want); t->capturing = want; }
}

static int f7_render(Eng *e, uint8_t *out, bool *changed) {
    T7 *t = T7P(e);
    ios_t7_get_frame(out, out + T7_W * T7_ROWS);
    t->lights = 0;
    for (int i = 0; i < IOS_T7_ICON_COUNT; i++) if (out[T7_W * T7_ROWS + i]) t->lights |= 1 << i;
    *changed = memcmp(out, t->last, T7_N) != 0;
    if (*changed) memcpy(t->last, out, T7_N);
    return T7_N;
}

static bool f7_save(Eng *e) {
    char st[600], ee[600];
    path_of(e, st, sizeof st, "saves", ".t7state");
    path_of(e, ee, sizeof ee, "saves", ".t7eeprom");
    bool ok = false;
    uint32_t need = ios_t7_save_state(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = ios_t7_save_state(b, need);
        ok = w && write_file_atomic(st, b, w);
        free(b);
    }
    need = ios_t7_eeprom_save(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = ios_t7_eeprom_save(b, need);
        if (w) write_file_atomic(ee, b, w);
        free(b);
    }
    return ok;
}

static void f7_release(Eng *e) {
    ios_t7_sound_live(false, 0);
    ios_t7_stop();
    free(T7P(e)->fig_wait);
    free(e->priv);
    e->priv = NULL;
}

static uint32_t f7_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    if (restarted) ios_t7_sound_skip_to(1920);
    return ios_t7_sound_pull(out, n, 1920);
}
static void f7_sound_live(Eng *e, bool on, int rate) { ios_t7_sound_live(on, (uint32_t)rate); }
static bool f7_busy(Eng *e) { return ios_t7_sound_busy(); }
static bool f7_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) { return ios_t7_set_clock(h, mi, s); }
static uint16_t f7_lights(Eng *e) { return T7P(e)->lights; }

const FamOps fam_t7_ops = {
    .boot = f7_boot, .catchup = f7_catchup, .frame = f7_frame, .render = f7_render,
    .save = f7_save, .release = f7_release, .pcm = f7_pcm, .sound_live = f7_sound_live,
    .sound_busy = f7_busy, .set_clock = f7_set_clock, .lights = f7_lights,
};
