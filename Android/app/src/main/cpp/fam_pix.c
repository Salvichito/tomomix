/* Tamagotchi Pix: maragotchi's Tamacube core
 * (Packages/PixEmuCore). Port of the iOS PixEmulatorEngine.
 * Global-state core: a second one only on its other copy (Eng.copy, fam_gate). */
#include "host.h"
#include "ios_pix.h"
#include "audio.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define PIX_N (IOS_PIX_LCD_SIDE * IOS_PIX_LCD_SIDE * 4)

typedef struct {
    uint8_t last_mask;
    uint32_t last_seq;
    int sound_fast;
    bool capturing;
    bool link_core;   /* the core is connected to another one (ios_pix_link_enable) */
} Pix;
#define PIXP(e) ((Pix *)(e)->priv)

static bool fm_boot(Eng *e) {
    char rom[600], st[600], gm[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, st, sizeof st, "saves", ".pixstate");
    path_of(e, gm, sizeof gm, "saves", ".pixsav");
    uint32_t n = 0;
    uint8_t *data = read_file(rom, &n);
    if (!data) return false;
    bool ok = ios_pix_start(data, n);
    free(data);
    if (!ok) return false;
    bool resumed = false;
    uint8_t *state = read_file(st, &n);
    bool had_state = state != NULL;
    if (state) { resumed = ios_pix_load_state(state, n); free(state); }
    if (!resumed) {
        uint8_t *game = read_file(gm, &n);
        if ((game && !ios_pix_load_game(game, n)) || (had_state && !game)) {
            free(game);
            ios_pix_stop();
            return false;
        }
        free(game);
    }
    Pix *m = calloc(1, sizeof *m);
    if (!m) { ios_pix_stop(); return false; }
    m->last_seq = 0xFFFFFFFF;
    m->sound_fast = -1;
    e->priv = m;
    return true;
}

/* Run waking intervals at 75 Hz, jumping to the next alarm while asleep. */
static double fm_catchup(Eng *e, double secs, double budget, bool *called) {
    if (secs < 1 || e->stop) return 0;
    double deadline = now_secs() + budget;
    uint32_t owed = (uint32_t)((secs > 604800 ? 604800 : secs) * 75), done = 0;
    while (done < owed && !e->stop && now_secs() < deadline) {
        uint32_t n = ios_pix_advance(owed - done > 750 ? 750 : owed - done);
        if (!n) break;
        done += n;
        int news = ios_pix_take_news();
        if (news == 2) *called = true;
        else if (news) e->catchup_again = 1;
        if (catch_up_look(e, ios_pix_stage(), done / 75.0, *called)) break;
    }
    return done / 75.0;
}

static void fm_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    (void)clock_set;
    Pix *m = PIXP(e);
    if (mask != m->last_mask) { ios_pix_set_buttons(mask & 7); m->last_mask = mask; }
    pthread_mutex_lock(&e->req_lock);
    int points = e->req_points; e->req_points = -1;
    bool hearts = e->req_hearts; e->req_hearts = false;
    int nlen = e->req_name_len; uint8_t name[32];
    memcpy(name, e->req_name, sizeof name); e->req_name_len = 0;
    pthread_mutex_unlock(&e->req_lock);
    if (points >= 0) ios_pix_set_points(points);
    if (hearts) ios_pix_fill_hearts();
    if (nlen == 8) {
        uint16_t codes[9] = {0};
        for (int i = 0; i < 8; i++) codes[i] = name[i];
        ios_pix_set_owner_name(codes);
    }
    /* Connected to another one (host.c link_before/after): the two step one
     * frame per frame together, so no fast-forward and no Speed. */
    bool linked = e->link_on;
    if (linked != m->link_core) { m->link_core = linked; ios_pix_link_enable(linked); }
    if (linked) {
        fast = false;
        pthread_mutex_lock(&e->link_lock);
        /* Every frame, also with nothing: it tells the core where the frame starts. */
        ios_pix_link_give(e->link_in, (uint32_t)e->link_in_len);
        e->link_in_len = 0;
        pthread_mutex_unlock(&e->link_lock);
    }
    ios_pix_set_speed(!linked && e->rtc_mult > 0 ? (uint32_t)e->rtc_mult : 1); /* its clock only */
    /* The host presents 60 frames/sec. The bridge steps the toy at 75 Hz. */
    if (ios_pix_run_frames(1, 12)) e->live_secs += 1.0 / 60;
    if (fast && ios_pix_run_frames(1, 4)) {
        e->live_secs += 1.0 / 60;
        e->ff_extra_secs += 1.0 / 60;
    }
    if (linked) {
        uint8_t out[LP_MAXEV];
        uint32_t n = ios_pix_link_take(out, sizeof out);
        pthread_mutex_lock(&e->link_lock);
        if (n && e->link_out_len + (int)n <= (int)sizeof e->link_out) {
            memcpy(e->link_out + e->link_out_len, out, n);
            e->link_out_len += (int)n;
        }
        pthread_mutex_unlock(&e->link_lock);
    }
    if (ios_pix_take_call()) *called = true;
    int k = fast ? 2 : 1;
    if (m->sound_fast != k) { ios_pix_sound_speed((uint32_t)k); m->sound_fast = k; }
    bool want = audio_wanted(e->audio);
    if (want != m->capturing) { ios_pix_sound_capture(want); m->capturing = want; }
}

static int fm_render(Eng *e, uint8_t *out, bool *changed) {
    Pix *m = PIXP(e);
    uint32_t seq = ios_pix_get_frame_rgba(NULL);
    *changed = seq != m->last_seq;
    if (*changed) {
        m->last_seq = seq;
        ios_pix_get_frame_rgba(out);
    }
    return PIX_N;
}

static bool fm_save(Eng *e) {
    char st[600], gm[600];
    path_of(e, st, sizeof st, "saves", ".pixstate");
    path_of(e, gm, sizeof gm, "saves", ".pixsav");
    bool ok = false;
    uint32_t need = ios_pix_save_state(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = b ? ios_pix_save_state(b, need) : 0;
        ok = w && write_file_atomic(st, b, w);
        free(b);
    }
    need = ios_pix_save_game(NULL, 0);
    if (need) {
        uint8_t *b = malloc(need);
        uint32_t w = b ? ios_pix_save_game(b, need) : 0;
        ok = w && write_file_atomic(gm, b, w) && ok;
        free(b);
    }
    return ok;
}

static void fm_release(Eng *e) {
    ios_pix_sound_live(false, 0);
    ios_pix_stop();
    free(e->priv);
    e->priv = NULL;
}

static uint32_t fm_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) {
    (void)e;
    if (restarted) ios_pix_sound_skip_to(1920);
    return ios_pix_sound_pull(out, n, 1920);
}
static void fm_sound_live(Eng *e, bool on, int rate) { (void)e; ios_pix_sound_live(on, (uint32_t)rate); }
static bool fm_busy(Eng *e) { (void)e; return ios_pix_sound_busy(); }
static bool fm_set_clock(Eng *e, int y, int mo, int d, int h, int mi, int s) {
    (void)e;
    struct tm t = { .tm_year = y - 1900, .tm_mon = mo - 1, .tm_mday = d, .tm_hour = h, .tm_min = mi, .tm_sec = s };
    ios_pix_set_clock((int64_t)timegm(&t));
    return true;
}

const FamOps fam_pix_ops = {
    .boot = fm_boot, .catchup = fm_catchup, .frame = fm_frame, .render = fm_render,
    .save = fm_save, .release = fm_release, .pcm = fm_pcm, .sound_live = fm_sound_live,
    .sound_busy = fm_busy, .set_clock = fm_set_clock,
};
