/* Tamagotchi m!x: TryTheSauceBoss's tamagotchi-libretro colour core
 * (Packages/MixEmuCore). Port of the iOS MixEmulatorEngine.
 * Global-state core: one per process (fam_gate). */
#include "host.h"
#include "ios_mix.h"
#include "audio.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define MIX_N (IOS_MIX_LCD_SIDE * IOS_MIX_LCD_SIDE * 4)

typedef struct {
    uint8_t last_mask;
    uint32_t last_seq;
    int sound_fast;
    bool capturing;
    bool link_core;   /* the core is connected to another one (ios_mix_link_enable) */
} Mix;
#define MIXP(e) ((Mix *)(e)->priv)

static int64_t local_epoch_now(void) {
    time_t now = time(NULL);
    struct tm lt;
    localtime_r(&now, &lt);
    return (int64_t)now + (int64_t)lt.tm_gmtoff;
}

static bool fm_boot(Eng *e) {
    char rom[600], st[600], gm[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".mixstate");
    path_of(e, gm, sizeof gm, "saves", ".mixsav");
    uint32_t n = 0;
    uint8_t *data = read_file(rom, &n);
    if (!data) return false;
    bool ok = ios_mix_start(data, n);
    free(data);
    if (!ok) return false;
    ios_mix_set_wall(local_epoch_now());
    bool resumed = false;
    uint8_t *state = read_file(st, &n);
    if (state) { resumed = ios_mix_load_state(state, n); free(state); }
    if (!resumed) {
        uint8_t *game = read_file(gm, &n);
        if (game && n) ios_mix_load_game(game, n);
        free(game);
    }
    Mix *m = calloc(1, sizeof *m);
    m->last_seq = 0xFFFFFFFF;
    m->sound_fast = -1;
    e->priv = m;
    return true;
}

/* The m!x counts its own clock, so the core replays the time away as
 * clock ticks (capped at 7 days upstream) while it runs. */
static double fm_catchup(Eng *e, double secs, double budget, bool *called) {
    if (secs < 1) return 0;
    double deadline = now_secs() + budget;
    ios_mix_catch_up((int64_t)secs);
    while (ios_mix_catching_up()) {
        ios_mix_run_frames(30, 0);
        if (ios_mix_take_call()) *called = true;
        if (now_secs() >= deadline || e->stop) break;
    }
    /* Only what was replayed, so the caller runs another pass for the rest
     * (as with Meets) instead of the clock racing in play. Past the core's
     * 7-day cap, the time away is skipped once that much is replayed. */
    int64_t owed = (int64_t)secs, cap = 7 * 86400, left = ios_mix_owed_seconds();
    if (left == 0) return (double)owed;
    int64_t done = (owed < cap ? owed : cap) - left;
    /* None of it replayed (the toy never sat idle on a normal screen): keep it
     * all owed inside the session; play replays it on a normal screen. */
    return done > 0 ? (double)done : (double)owed;
}

static void fm_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    (void)clock_set;
    Mix *m = MIXP(e);
    if (mask != m->last_mask) { ios_mix_set_buttons(mask & 7); m->last_mask = mask; }
    pthread_mutex_lock(&e->req_lock);
    int points = e->req_points; e->req_points = -1;
    bool hearts = e->req_hearts; e->req_hearts = false;
    int nlen = e->req_name_len; uint8_t name[32];
    memcpy(name, e->req_name, sizeof name); e->req_name_len = 0;
    pthread_mutex_unlock(&e->req_lock);
    if (points >= 0) (void)ios_mix_set_points(points);
    if (hearts) (void)ios_mix_fill_hearts();
    if (nlen == 18) (void)ios_mix_set_owner_name(name, 18);
    /* Connected to another one (host.c link_before/after): the two step one
     * frame per frame together, so no fast-forward and no Speed. */
    bool linked = e->link_on;
    if (linked != m->link_core) { m->link_core = linked; ios_mix_link_enable(linked); }
    if (linked) {
        fast = false;
        pthread_mutex_lock(&e->link_lock);
        /* Every frame, also with nothing: it tells the core where the frame starts. */
        ios_mix_link_give(e->link_in, (uint32_t)e->link_in_len);
        e->link_in_len = 0;
        pthread_mutex_unlock(&e->link_lock);
    }
    ios_mix_set_speed(linked ? 1 : (uint32_t)whole_device_speed(e)); /* its clock only */
    /* At most ~12 ms of the 16.7 ms frame, so a slower phone runs the toy
     * a little slower instead of falling behind. */
    if (ios_mix_run_frames(1, 12)) e->live_secs += 1.0 / 60;
    if (fast && ios_mix_run_frames(1, 4)) {
        e->live_secs += 1.0 / 60;
        e->ff_extra_secs += 1.0 / 60;
    }
    if (linked) {
        uint8_t out[LP_MAXEV];
        uint32_t n = ios_mix_link_take(out, sizeof out);
        pthread_mutex_lock(&e->link_lock);
        if (n && e->link_out_len + (int)n <= (int)sizeof e->link_out) {
            memcpy(e->link_out + e->link_out_len, out, n);
            e->link_out_len += (int)n;
        }
        pthread_mutex_unlock(&e->link_lock);
    }
    if (ios_mix_take_call()) *called = true;
    int k = fast ? 2 : 1;
    if (m->sound_fast != k) { ios_mix_sound_speed((uint32_t)k); m->sound_fast = k; }
    bool want = audio_wanted(e->audio);
    if (want != m->capturing) { ios_mix_sound_capture(want); m->capturing = want; }
}

static int fm_render(Eng *e, uint8_t *out, bool *changed) {
    Mix *m = MIXP(e);
    uint32_t seq = ios_mix_get_frame_rgba(NULL);
    *changed = seq != m->last_seq;
    if (*changed) {
        m->last_seq = seq;
        ios_mix_get_frame_rgba(out);
    }
    return MIX_N;
}

static bool fm_save(Eng *e) {
    char st[600], gm[600];
    path_of(e, st, sizeof st, "saves", ".mixstate");
    path_of(e, gm, sizeof gm, "saves", ".mixsav");
    bool ok = false;
    uint32_t need = ios_mix_save_state(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = b ? ios_mix_save_state(b, need) : 0;
        ok = w && write_file_atomic(st, b, w);
        free(b);
    }
    need = ios_mix_save_game(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = b ? ios_mix_save_game(b, need) : 0;
        if (w) write_file_atomic(gm, b, w);
        free(b);
    }
    return ok;
}

static void fm_release(Eng *e) {
    ios_mix_sound_live(false, 0);
    ios_mix_stop();
    free(e->priv);
    e->priv = NULL;
}

static uint32_t fm_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    (void)e;
    if (restarted) ios_mix_sound_skip_to(1920);
    return ios_mix_sound_pull(out, n, 1920);
}
static void fm_sound_live(Eng *e, bool on, int rate) { (void)e; ios_mix_sound_live(on, (uint32_t)rate); }
static bool fm_busy(Eng *e) { (void)e; return ios_mix_sound_busy(); }
static bool fm_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) {
    (void)e;
    struct tm t = { .tm_year = y - 1900, .tm_mon = mo - 1, .tm_mday = d, .tm_hour = h, .tm_min = mi, .tm_sec = s };
    ios_mix_set_clock((int64_t)timegm(&t));
    return true;
}

const FamOps fam_mix_ops = {
    .boot = fm_boot, .catchup = fm_catchup, .frame = fm_frame, .render = fm_render,
    .save = fm_save, .release = fm_release, .pcm = fm_pcm, .sound_live = fm_sound_live,
    .sound_busy = fm_busy, .set_clock = fm_set_clock,
};
