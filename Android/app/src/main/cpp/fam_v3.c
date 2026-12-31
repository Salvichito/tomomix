/* Tamagotchi Connection V3: V3Emu. Port of the iOS V3EmulatorEngine.
 * Global-state core: a second one only on its other copy (Eng.copy, fam_gate). */
#include "host.h"
#include "ios_v3.h"
#include "icon_nav.h"
#include "audio.h"
#include <stdlib.h>
#include <string.h>

#define V3_W IOS_V3_LCD_WIDTH
#define V3_H IOS_V3_LCD_HEIGHT
#define V3_N (V3_W * V3_H + IOS_V3_ICONS + 1)

typedef struct {
    uint64_t frames;
    uint8_t last_mask;
    uint32_t last_seq;
    bool att_known, att;
    bool sick; /* like att */
    int sound_fast;
    bool capturing;
    icon_nav_t nav;
    uint16_t lights;
    bool clock_when_starts;
    int last_clock_second;
} V3;
#define V3P(e) ((V3 *)(e)->priv)

static bool set_clock_now(const Eng *e) {
    int t[6]; local_time_now(e, t);
    return ios_v3_set_time(t[1], t[2], t[3], t[4], t[5]);
}

static bool f3_boot(Eng *e) {
    char rom[600], st[600], ee[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".v3state");
    path_of(e, ee, sizeof ee, "saves", ".v3eeprom");
    uint32_t n = 0;
    uint8_t *data = read_file(rom, &n);
    if (!data) return false;
    bool ok = ios_v3_start(data, n);
    free(data);
    if (!ok) return false;
    bool resumed = false;
    uint8_t *state = read_file(st, &n);
    if (state) { resumed = ios_v3_load_state(state, n); free(state); }
    if (!resumed) {
        uint8_t *eep = read_file(ee, &n);
        if (eep) ios_v3_eeprom_load(eep, n);
        free(eep);
    }
    V3 *v = calloc(1, sizeof *v);
    v->last_seq = 0xFFFFFFFF;
    v->sound_fast = -1;
    v->last_clock_second = -1;
    v->clock_when_starts = !ios_v3_clock_running();
    e->priv = v;
    input_set_timing(&e->input, 150, 25);
    return true;
}

static double f3_catchup(Eng *e, double secs, double budget, bool *called) {
    V3 *v = V3P(e);
    if (secs < 0.5) return 0;
    double deadline = now_secs() + budget;
    long steps = (long)(secs * 2), done = 0;
    while (done < steps) {
        ios_v3_run_us(500000);
        done++;
        bool a = ios_v3_attention(), sick = ios_v3_is_sick();
        if (v->att_known && ((a && !v->att) || (sick && !v->sick))) *called = true;
        if (ios_v3_take_hatched()) *called = true;
        v->att = a; v->sick = sick; v->att_known = true;
        if (catch_up_look(e, ios_v3_stage(), done / 2.0, *called)) break;
        if (done % 32 == 0 && (now_secs() >= deadline || e->stop)) break;
    }
    return done / 2.0;
}

static void f3_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    V3 *v = V3P(e);
    uint32_t us = (uint32_t)(v->frames * 16667);
    pthread_mutex_lock(&e->req_lock);
    int light = e->req_nav_light; e->req_nav_light = -1;
    int points = e->req_points; e->req_points = -1;
    bool hearts = e->req_hearts; e->req_hearts = false;
    int nlen = e->req_name_len, kind = e->req_name_kind; uint8_t name[32];
    memcpy(name, e->req_name, sizeof name); e->req_name_len = 0;
    char password[11];
    memcpy(password, e->req_password, sizeof password); e->req_password[0] = 0;
    pthread_mutex_unlock(&e->req_lock);
    if (light >= 0) icon_nav_start(&v->nav, (uint8_t)light, 9, us);
    if (icon_nav_active(&v->nav)) {
        if (mask) icon_nav_cancel(&v->nav);
        else mask = icon_nav_tick(&v->nav, us, v->lights);
    }
    if (mask != v->last_mask) { ios_v3_set_buttons(mask & 7); v->last_mask = mask; }
    if (points >= 0) ios_v3_set_points(points);
    if (hearts) ios_v3_fill_hearts();
    if (nlen == 5) { if (kind == 1) ios_v3_set_pet_name(name); else ios_v3_set_owner_name(name); }
    if (password[0] && !e->link_on) ios_v3_type_password(password);

    if (e->link_on) {
        pthread_mutex_lock(&e->link_lock);
        if (e->link_in_len) { ios_v3_link_give(e->link_in, (uint32_t)e->link_in_len); e->link_in_len = 0; }
        pthread_mutex_unlock(&e->link_lock);
    }
    ios_v3_run_us(16667);
    v->frames++;
    e->live_secs += 1.0 / 60;
    {
        uint8_t buf[64];
        uint32_t n = ios_v3_link_take(buf, 64);
        if (e->link_on && n) {
            pthread_mutex_lock(&e->link_lock);
            if (e->link_out_len + (int)n <= (int)sizeof e->link_out) {
                memcpy(e->link_out + e->link_out_len, buf, n);
                e->link_out_len += n;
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
        ios_v3_run_us(16667);
        v->frames++;
        }
    } else if (fast) {
        ios_v3_run_us(16667);
        v->frames++;
        e->live_secs += 1.0 / 60;
        e->ff_extra_secs += 1.0 / 60;
    }
    int k = speed > 1 ? speed : fast ? 2 : 1;
    if (v->sound_fast != (k > 1)) { ios_v3_sound_speed(k > 1 ? 2 : 1); v->sound_fast = k > 1; }
    e->muted = k > 2;
    bool want = audio_wanted(e->audio);
    if (want != v->capturing) { ios_v3_sound_capture(want); v->capturing = want; }

    if (v->frames % 60 == 0) {
        bool a = ios_v3_attention();
        if (v->att_known && a && !v->att) *called = true;
        v->att = a; v->sick = ios_v3_is_sick(); v->att_known = true;
        /* Set the toy's clock for the player the moment its own setup has
         * started it, like the iOS engine. */
        if (v->clock_when_starts) {
            int t5[5] = {-1, -1, -1, -1, -1};
            ios_v3_get_time(t5);
            int second = t5[0] >= 0 ? t5[4] : -1;
            if (second >= 0 && v->last_clock_second >= 0 && second != v->last_clock_second && set_clock_now(e)) {
                v->clock_when_starts = false;
                *clock_set = true;
            }
            v->last_clock_second = second;
        }
    }
}

static int f3_render(Eng *e, uint8_t *out, bool *changed) {
    V3 *v = V3P(e);
    uint32_t seq = ios_v3_get_frame(out, out + V3_W * V3_H);
    out[V3_W * V3_H + IOS_V3_ICONS] = ios_v3_screen_on() ? 1 : 0;
    *changed = seq != v->last_seq;
    if (*changed) {
        v->last_seq = seq;
        v->lights = 0;
        for (int i = 0; i < IOS_V3_ICONS; i++) if (out[V3_W * V3_H + i]) v->lights |= 1 << i;
    }
    return V3_N;
}

static bool f3_save(Eng *e) {
    char st[600], ee[600];
    path_of(e, st, sizeof st, "saves", ".v3state");
    path_of(e, ee, sizeof ee, "saves", ".v3eeprom");
    bool ok = false;
    uint32_t need = ios_v3_save_state(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = ios_v3_save_state(b, need);
        ok = w && write_file_atomic(st, b, w);
        free(b);
    }
    uint8_t eep[IOS_V3_EEPROM_MAX];
    uint32_t w = ios_v3_eeprom_save(eep, sizeof eep);
    if (w) write_file_atomic(ee, eep, w);
    return ok;
}

static void f3_release(Eng *e) {
    ios_v3_sound_live(false, 0);
    ios_v3_stop();
    free(e->priv);
    e->priv = NULL;
}

static uint32_t f3_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    if (restarted) ios_v3_sound_skip_to(1920);
    return ios_v3_sound_pull(out, n, 1920);
}
static void f3_sound_live(Eng *e, bool on, int rate) { ios_v3_sound_live(on, (uint32_t)rate); }
static bool f3_busy(Eng *e) { return ios_v3_sound_busy(); }
static bool f3_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) { return ios_v3_set_time(mo, d, h, mi, s); }
static int f3_get_points(Eng *e) { return ios_v3_get_points(); }
static uint16_t f3_lights(Eng *e) { return V3P(e)->lights; }

const FamOps fam_v3_ops = {
    .boot = f3_boot, .catchup = f3_catchup, .frame = f3_frame, .render = f3_render,
    .save = f3_save, .release = f3_release, .pcm = f3_pcm, .sound_live = f3_sound_live,
    .sound_busy = f3_busy, .set_clock = f3_set_clock, .get_points = f3_get_points,
    .lights = f3_lights,
};
