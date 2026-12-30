/* Tamagotchi Smart: TryTheSauceBoss's tamagotchi-libretro Smart core
 * (Packages/SmartEmuCore). Port of the iOS SmartEmulatorEngine.
 * Global-state core: a second one only on its other copy (Eng.copy, fam_gate). */
#include "host.h"
#include "ios_smart.h"
#include "audio.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define SMART_N (IOS_SMART_LCD_SIDE * IOS_SMART_LCD_SIDE * 4)

typedef struct {
    uint8_t last_mask;
    uint32_t last_seq;
    int sound_fast;
    bool capturing;
    bool link_core;   /* the core is connected to another one (ios_smart_link_enable) */
} Smart;
#define SMARTP(e) ((Smart *)(e)->priv)

static bool fm_boot(Eng *e) {
    char rom[600], st[600], gm[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".smartstate");
    path_of(e, gm, sizeof gm, "saves", ".smartsav");
    uint32_t n = 0;
    uint8_t *data = read_file(rom, &n);
    if (!data) return false;
    bool ok = ios_smart_start(data, n);
    free(data);
    if (!ok) return false;
    /* Before the session: one saved in the middle of a download goes on. */
    uint8_t *card; uint32_t clen;
    if (take_figure(e, &card, &clen) && card) { (void)ios_smart_card_insert(card, clen); free(card); }
    bool resumed = false;
    uint8_t *state = read_file(st, &n);
    bool had_state = state != NULL;
    if (state) { resumed = ios_smart_load_state(state, n); free(state); }
    if (!resumed) {
        uint8_t *game = read_file(gm, &n);
        if ((game && !ios_smart_load_game(game, n)) || (had_state && !game)) {
            free(game);
            ios_smart_stop();
            return false;
        }
        free(game);
    }
    Smart *m = calloc(1, sizeof *m);
    if (!m) { ios_smart_stop(); return false; }
    m->last_seq = 0xFFFFFFFF;
    m->sound_fast = -1;
    e->priv = m;
    return true;
}

/* Replays the time away with the game's clock running fast (see
 * ios_smart_compat.c), like the m!x. */
static double fm_catchup(Eng *e, double secs, double budget, bool *called) {
    if (secs < 1 || e->stop) return 0;
    double deadline = now_secs() + budget;
    ios_smart_catch_up((int64_t)secs);
    while (ios_smart_catching_up()) {
        ios_smart_run_frames(60, 0);
        int news = ios_smart_take_news();
        if (news == 2) *called = true;
        else if (news) e->catchup_again = 1;
        if (catch_up_look(e, ios_smart_stage(), secs - (double)ios_smart_owed_seconds(), *called)) break;
        if (now_secs() >= deadline || e->stop) break;
    }
    /* Looking ahead, on a copy that's thrown away: how far it really got. */
    if (e->ahead) return secs - (double)ios_smart_owed_seconds();
    /* What's left stays owed inside the session and is replayed live, in
     * fast motion under "Catching up" (TamaController.followLiveCatchUp). */
    return (double)(int64_t)secs;
}

static void fm_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    (void)clock_set;
    Smart *m = SMARTP(e);
    if (mask != m->last_mask) { ios_smart_set_buttons(mask & 7); m->last_mask = mask; }
    pthread_mutex_lock(&e->req_lock);
    int points = e->req_points; e->req_points = -1;
    bool hearts = e->req_hearts; e->req_hearts = false;
    int nlen = e->req_name_len; uint8_t name[32];
    memcpy(name, e->req_name, sizeof name); e->req_name_len = 0;
    pthread_mutex_unlock(&e->req_lock);
    if (points >= 0) (void)ios_smart_set_points(points);
    if (hearts) (void)ios_smart_fill_hearts();
    if (nlen == 8) (void)ios_smart_set_owner_name(name);
    uint8_t *card; uint32_t clen;
    if (take_figure(e, &card, &clen)) {
        if (card) (void)ios_smart_card_insert(card, clen); else ios_smart_card_eject();
        free(card);
    }
    /* Connected to another one (host.c link_before/after): the two step one
     * frame per frame together, so no fast-forward and no Speed. */
    bool linked = e->link_on;
    if (linked != m->link_core) { m->link_core = linked; ios_smart_link_enable(linked); }
    if (linked) {
        fast = false;
        pthread_mutex_lock(&e->link_lock);
        /* Every frame, also with nothing: it tells the core where the frame starts. */
        ios_smart_link_give(e->link_in, (uint32_t)e->link_in_len);
        e->link_in_len = 0;
        pthread_mutex_unlock(&e->link_lock);
    }
    /* Up to 10x its clock only; at 30x and 60x the whole toy, without sound. */
    int speed = linked ? 1 : whole_device_speed(e);
    ios_smart_set_speed((uint32_t)speed);
    e->muted = speed > 10;
    /* At most ~12 ms of the 16.7 ms frame, so a slower phone runs the toy
     * a little slower instead of falling behind. */
    /* More than one frame while a skipped fade is hidden (Skip fades). */
    e->live_secs += ios_smart_run_frames(1, 12) / 60.0;
    if (fast) {
        double extra = ios_smart_run_frames(1, 4) / 60.0;
        e->live_secs += extra;
        e->ff_extra_secs += extra;
    }
    if (linked) {
        uint8_t out[LP_MAXEV];
        uint32_t n = ios_smart_link_take(out, sizeof out);
        pthread_mutex_lock(&e->link_lock);
        if (n && e->link_out_len + (int)n <= (int)sizeof e->link_out) {
            memcpy(e->link_out + e->link_out_len, out, n);
            e->link_out_len += (int)n;
        }
        pthread_mutex_unlock(&e->link_lock);
    }
    if (ios_smart_take_call()) *called = true;
    int k = fast ? 2 : 1;
    if (m->sound_fast != k) { ios_smart_sound_speed((uint32_t)k); m->sound_fast = k; }
    bool want = audio_wanted(e->audio);
    if (want != m->capturing) { ios_smart_sound_capture(want); m->capturing = want; }
}

static int fm_render(Eng *e, uint8_t *out, bool *changed) {
    Smart *m = SMARTP(e);
    uint32_t seq = ios_smart_get_frame_rgba(NULL);
    *changed = seq != m->last_seq;
    if (*changed) {
        m->last_seq = seq;
        ios_smart_get_frame_rgba(out);
    }
    return SMART_N;
}

static bool fm_save(Eng *e) {
    char st[600], gm[600];
    path_of(e, st, sizeof st, "saves", ".smartstate");
    path_of(e, gm, sizeof gm, "saves", ".smartsav");
    bool ok = false;
    uint32_t need = ios_smart_save_state(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = b ? ios_smart_save_state(b, need) : 0;
        ok = w && write_file_atomic(st, b, w);
        free(b);
    }
    need = ios_smart_save_game(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = b ? ios_smart_save_game(b, need) : 0;
        ok = w && write_file_atomic(gm, b, w) && ok;
        free(b);
    }
    return ok;
}

static void fm_release(Eng *e) {
    ios_smart_sound_live(false, 0);
    ios_smart_stop();
    free(e->priv);
    e->priv = NULL;
}

static uint32_t fm_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    (void)e;
    if (restarted) ios_smart_sound_skip_to(1920);
    return ios_smart_sound_pull(out, n, 1920);
}
static void fm_sound_live(Eng *e, bool on, int rate) { (void)e; ios_smart_sound_live(on, (uint32_t)rate); }
static bool fm_busy(Eng *e) { (void)e; return ios_smart_sound_busy(); }
static bool fm_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) {
    (void)e;
    struct tm t = { .tm_year = y - 1900, .tm_mon = mo - 1, .tm_mday = d, .tm_hour = h, .tm_min = mi, .tm_sec = s };
    ios_smart_set_clock((int64_t)timegm(&t));
    return true;
}

const FamOps fam_smart_ops = {
    .boot = fm_boot, .catchup = fm_catchup, .frame = fm_frame, .render = fm_render,
    .save = fm_save, .release = fm_release, .pcm = fm_pcm, .sound_live = fm_sound_live,
    .sound_busy = fm_busy, .set_clock = fm_set_clock,
};
