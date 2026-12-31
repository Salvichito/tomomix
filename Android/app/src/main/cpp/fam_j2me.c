/* Old-phone Java games (Tamagotchi Monster): the J2ME core.
 * Global-state core: one per process (fam_gate). The game keeps its own
 * time from the real clock, so there is nothing to catch up.
 *
 * Two builds of the game: 240x320 and a Nokia one at 128x128 (the core's
 * j2me_tm_layout tells them apart). Boot plays the start-up screens unseen
 * (j2me_tm_skip_intro), and save first closes the game (destroyApp), the
 * only time it writes its pet. Same as the iOS app (J2MEEngine.swift).
 *
 * Fast-forward runs the game's clock at 2x. How far that put it ahead of
 * real time is kept with the save (saves/<id>.j2clock: the game's clock
 * at close, epoch ms as text); the next boot starts the clock there
 * instead of going back, so the time away is shortened by it, like the
 * other families' catch-up. */
#include "host.h"
#include "j2me.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define JW 240
#define JH 320
/* Frame: w*h RGBA pixels, then at JW*JH*4 the "device showing" byte and
 * a layout byte (0 = 240x320, 1 = 128x128). */
#define J_N (JW * JH * 4 + 2)

/* How far back the game's clock starts: the unseen intro takes ~16 s of
 * game time, run in a fraction of a second so it catches up to now. */
#define INTRO_HEAD_START_MS 40000

typedef struct {
    uint32_t last_seq;
    int w, h, lcd[4];
    bool reached;   /* got to the pet this run: only then is its save good */
    bool closed;    /* destroyApp sent */
    int64_t ahead_ms;   /* the game's clock minus real time (fast-forward) */
    int64_t offset_ms;  /* the game's lasting lead from Settings → Speed */
    int64_t last_tick;  /* real ms at the previous frame */
    int64_t last_run_ns;/* how long the last j2me_run took */
    int sound_k;
    uint32_t px[JW * JH];
} J2;
#define JP(e) ((J2 *)(e)->priv)

static int64_t wall_ms(void) {
    struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

/* The game's clock at its last close (or 0), and its lasting lead from
 * Settings → Speed: the file holds "<floor>" or "<floor> <offset>", same
 * as iOS (J2MEPlayViewModel.readClock). */
static int64_t read_clock_floor(Eng *e, int64_t *offset) {
    *offset = 0;
    char p[600];
    path_of(e, p, sizeof p, "saves", ".j2clock");
    uint32_t n = 0;
    uint8_t *b = read_file(p, &n);
    if (!b) return 0;
    char txt[64] = {0};
    memcpy(txt, b, n < sizeof txt - 1 ? n : sizeof txt - 1);
    free(b);
    char *end = NULL;
    int64_t floor_ms = strtoll(txt, &end, 10);
    if (end && *end) { int64_t o = strtoll(end, NULL, 10); *offset = o > 0 ? o : 0; }
    return floor_ms;
}

static bool fj_boot(Eng *e) {
    char rom[600], sv[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, sv, sizeof sv, "saves", ".j2me");
    uint32_t n = 0, sn = 0;
    uint8_t *jar = read_file(rom, &n);
    if (!jar) return false;
    uint8_t *save = read_file(sv, &sn);
    int lay[6] = {JW, JH, 60, 91, 123, 124};
    bool monster = j2me_tm_layout(jar, n, lay);
    int64_t offset = 0, floor_ms = read_clock_floor(e, &offset);
    int64_t look = (int64_t)(e->boot_ahead_secs * 1000);
    int64_t now = wall_ms() + offset + look;
    int64_t ahead = floor_ms > now ? floor_ms - now : 0;
    int64_t start = now + ahead - (monster ? INTRO_HEAD_START_MS : 0);
    bool ok = j2me_start(jar, n, lay[0], lay[1], save, sn, start);
    free(jar); free(save);
    if (!ok) { j2me_stop(); return false; }
    J2 *j = calloc(1, sizeof *j);
    j->last_seq = 0xFFFFFFFF;
    j->w = lay[0]; j->h = lay[1];
    j->ahead_ms = ahead;
    j->offset_ms = offset;
    j->sound_k = 1;
    memcpy(j->lcd, lay + 2, sizeof j->lcd);
    /* The small build is English only, with no language menu. */
    int lang = lay[0] == JW ? e->game_lang : -1;
    j->reached = monster ? j2me_tm_skip_intro(wall_ms() + offset + look + ahead, lang) : true;
    j->last_tick = wall_ms();
    e->priv = j;
    input_set_timing(&e->input, 80, 40);
    return true;
}

/* Nothing to play through: the game works out the time away itself when
 * it boots (at "now"). Tamagotchi Monster's attention icon then says
 * whether the pet is calling (CatchUpWorker); nothing is saved. */
static int boot_after(Eng *e, double secs);
static double fj_catchup(Eng *e, double secs, double budget, bool *called) {
    if (j2me_tm_attention()) *called = true;
    /* Left longer ago than that (CatchUpWorker): it grew up if the pet as it
     * was then is another monster than now. That boots the game again, at
     * that moment, so nothing may be read or saved after. */
    if (secs > 60) {
        int now = j2me_tm_character();
        if (now > 0 && boot_after(e, -secs)) {
            int before = j2me_tm_character();
            if (before > 0 && before != now) e->catchup_grew = 1;
        }
    }
    return 0;
}

/* The device's three buttons are the phone's keys 1, 2 and 3 (the game's
 * own Help: change selection, confirm, cancel). Input bits 3 and 4 are the
 * phone's left and right soft keys (tapped on screen). */
static uint8_t last_mask;

/* 0: the game couldn't get to the pet. */
static int boot_after(Eng *e, double secs) {
    if (e->priv) fam_j2me_ops.release(e);
    e->priv = NULL;
    e->boot_ahead_secs = secs;
    bool ok = fj_boot(e) && JP(e)->reached;
    e->boot_ahead_secs = 0;
    return ok;
}

/* -1: the game couldn't get to the pet. */
static int calling_after(Eng *e, double secs) { return boot_after(e, secs) ? j2me_tm_attention() : -1; }
static int character_after(Eng *e, double secs) { return boot_after(e, secs) ? j2me_tm_character() : -1; }

/* When its attention icon next comes on: r = { seconds from now or -1, seconds
 * looked }. A check takes a few hundredths of a second whatever the date, so
 * it's asked every five minutes, then narrowed down; an unanswered call stays
 * lit for longer than that. r[2]: when it becomes another monster within a day,
 * or -1. False if stopped or it couldn't be read. Never
 * save the core afterwards. iOS: J2MEEngine.nextCall. */
bool fj_next_call(Eng *e, double from, double max, double budget, double r[3]) {
    double deadline = now_secs() + budget, looked = from;
    int was = calling_after(e, from);
    if (was < 0) return false;
    r[0] = r[2] = -1;
    /* One look at the far end tells whether it grows up on the way. */
    int first = j2me_tm_character();
    if (first > 0) {
        double before = from, after = from + 24 * 3600;
        int last = character_after(e, after);
        if (last > 0 && last != first) {
            while (after - before > 20) {
                if (e->stop) return false;
                double middle = (before + after) / 2;
                if (character_after(e, middle) == first) before = middle; else after = middle;
            }
            r[2] = after;
        }
    }
    while (looked < max && now_secs() < deadline) {
        if (e->stop) return false;
        double next = looked + 300;
        int on = calling_after(e, next);
        if (on < 0) break;
        if (on && !was) {
            double before = looked;
            while (next - before > 20) {
                double middle = (before + next) / 2;
                if (calling_after(e, middle) == 1) next = middle; else before = middle;
            }
            r[0] = r[1] = next;
            return true;
        }
        was = on;
        looked = next;
    }
    r[1] = looked;
    return true;
}
static void fj_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    static const int codes[5] = {J2ME_KEY_NUM(1), J2ME_KEY_NUM(2), J2ME_KEY_NUM(3), J2ME_KEY_SOFT_L, J2ME_KEY_SOFT_R};
    uint8_t changed = mask ^ last_mask;
    for (int b = 0; b < 5; b++)
        if (changed & (1 << b)) j2me_key(codes[b], (mask >> b) & 1);
    last_mask = mask;
    pthread_mutex_lock(&e->req_lock);
    bool hearts = e->req_hearts; e->req_hearts = false;
    pthread_mutex_unlock(&e->req_lock);
    if (hearts) (void)j2me_tm_fill_hearts();
    J2 *j = JP(e);
    /* Fast-forward: each real millisecond held puts the game's clock one
     * more ahead (2x); capped so a frozen process can't leap it ahead. */
    int64_t now = wall_ms(), dt = now - j->last_tick;
    j->last_tick = now;
    if (dt > 250) dt = 250;
    /* Settings → Speed: the clock (and so the game) runs that much faster,
     * as far as the game keeps up; the lead is kept for good (offset_ms),
     * like Speed on the color devices. Same as iOS J2MEEngine. */
    int speed = whole_device_speed(e);
    if (fast && speed < 2 && dt > 0) j->ahead_ms += dt;
    if (speed > 1 && dt > 0 && j->last_run_ns < 8000000) j->offset_ms += dt * (speed - 1);
    int k = speed > 1 ? speed : fast ? 2 : 1;
    if (k != j->sound_k && e->sample_rate > 0) {
        j2me_sound_config(e->sample_rate, k > 2 ? 2 : k);
        j->sound_k = k;
    }
    e->muted = k > 2;
    int64_t r0 = host_mono_ns();
    j2me_run(now + j->offset_ms + j->ahead_ms);
    j->last_run_ns = host_mono_ns() - r0;
    /* Tamagotchi Monster starts a call by vibrating the phone. */
    if (j2me_take_vibrate() > 0) *called = true;
    e->live_secs += 1.0 / 60;
}

/* Is the virtual device on screen? Its LCD's pink frame, just inside
 * its corners. */
static bool device_view(const J2 *j) {
    int xs[2] = {j->lcd[0] + 2, j->lcd[0] + j->lcd[2] - 3}, ys[2] = {j->lcd[1] + 2, j->lcd[1] + j->lcd[3] - 3};
    int hits = 0;
    for (int i = 0; i < 4; i++) {
        uint32_t c = j->px[ys[i >> 1] * j->w + xs[i & 1]];
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        if (r > 200 && g > 150 && b > 160 && r > g + 15) hits++;
    }
    return hits >= 3;
}

static int fj_render(Eng *e, uint8_t *out, bool *changed) {
    J2 *j = JP(e);
    uint32_t seq = j2me_frame(NULL);
    *changed = seq != j->last_seq;
    if (!*changed) return J_N;
    j->last_seq = seq;
    j2me_frame(j->px);
    for (int i = 0; i < j->w * j->h; i++) {
        uint32_t v = j->px[i];
        out[i * 4] = v >> 16; out[i * 4 + 1] = v >> 8; out[i * 4 + 2] = v; out[i * 4 + 3] = 0xFF;
    }
    bool dev = device_view(j);
    if (dev) j->reached = true;
    out[JW * JH * 4] = dev ? 1 : 0;
    out[JW * JH * 4 + 1] = j->w == JW ? 0 : 1;
    return J_N;
}

static bool fj_save(Eng *e) {
    J2 *j = JP(e);
    /* Before the pet showed, the game's record store is mid-loading:
     * keep the save on disk. Saving closes the game (the host releases
     * it right after). */
    if (!j->reached) return false;
    if (!j->closed) { j2me_destroy(); j->closed = true; }
    char sv[600];
    path_of(e, sv, sizeof sv, "saves", ".j2me");
    uint32_t n = j2me_save(NULL, 0);
    uint8_t *b = malloc(n + 1);
    j2me_save(b, n);
    bool ok = write_file_atomic(sv, b, n);
    free(b);
    if (ok) {
        j2me_save_dirty(true);
        char cp[600], txt[64];
        path_of(e, cp, sizeof cp, "saves", ".j2clock");
        int tn = snprintf(txt, sizeof txt, "%lld %lld", (long long)j2me_now(), (long long)j->offset_ms);
        write_file_atomic(cp, (const uint8_t *)txt, (uint32_t)tn);
    }
    return ok;
}

static void fj_release(Eng *e) {
    j2me_stop();
    last_mask = 0;
    free(e->priv);
    e->priv = NULL;
}

static uint32_t fj_pcm(Eng *e, int16_t *out, uint32_t n, bool restarted) { return j2me_sound_pull(out, n); }
static void fj_sound_live(Eng *e, bool on, int rate) { j2me_sound_config(rate, 1); }
static bool fj_busy(Eng *e) { return j2me_sound_busy(); }

const FamOps fam_j2me_ops = {
    .boot = fj_boot, .catchup = fj_catchup, .frame = fj_frame, .render = fj_render,
    .save = fj_save, .release = fj_release, .pcm = fj_pcm, .sound_live = fj_sound_live,
    .sound_busy = fj_busy,
};
