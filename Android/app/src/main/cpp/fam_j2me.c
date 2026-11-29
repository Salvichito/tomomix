/* Old-phone Java games (Tamagotchi Monster): the J2ME core.
 * Global-state core: one per process (fam_gate). The game keeps its own
 * time from the real clock, so there is nothing to catch up. */
#include "host.h"
#include "j2me.h"
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define JW 240
#define JH 320
#define J_N (JW * JH * 4 + 1)

typedef struct { uint32_t last_seq; uint32_t px[JW * JH]; bool capturing; } J2;
#define JP(e) ((J2 *)(e)->priv)

static int64_t wall_ms(void) {
    struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static bool fj_boot(Eng *e) {
    char rom[600], sv[600];
    path_of(e, rom, sizeof rom, "roms", ".bin");
    path_of(e, sv, sizeof sv, "saves", ".j2me");
    uint32_t n = 0, sn = 0;
    uint8_t *jar = read_file(rom, &n);
    if (!jar) return false;
    uint8_t *save = read_file(sv, &sn);
    bool ok = j2me_start(jar, n, JW, JH, save, sn, wall_ms());
    free(jar); free(save);
    if (!ok) { j2me_stop(); return false; }
    J2 *j = calloc(1, sizeof *j);
    j->last_seq = 0xFFFFFFFF;
    e->priv = j;
    input_set_timing(&e->input, 80, 40);
    return true;
}

static double fj_catchup(Eng *e, double secs, double budget, bool *called) { return 0; }

/* The device's three buttons are the phone's keys 1, 2 and 3 (the game's
 * own Help: change selection, confirm, cancel). Input bits 3 and 4 are the
 * phone's left and right soft keys (tapped on screen). */
static uint8_t last_mask;
static void fj_frame(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set) {
    static const int codes[5] = {J2ME_KEY_NUM(1), J2ME_KEY_NUM(2), J2ME_KEY_NUM(3), J2ME_KEY_SOFT_L, J2ME_KEY_SOFT_R};
    uint8_t changed = mask ^ last_mask;
    for (int b = 0; b < 5; b++)
        if (changed & (1 << b)) j2me_key(codes[b], (mask >> b) & 1);
    last_mask = mask;
    j2me_run(wall_ms());
    e->live_secs += 1.0 / 60;
}

/* Is the virtual device on screen? Its LCD's pink frame is at fixed spots. */
static bool device_view(const uint32_t *px) {
    static const int pts[][2] = {{62, 93}, {180, 93}, {62, 212}, {180, 212}};
    int hits = 0;
    for (int i = 0; i < 4; i++) {
        uint32_t c = px[pts[i][1] * JW + pts[i][0]];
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
    for (int i = 0; i < JW * JH; i++) {
        uint32_t v = j->px[i];
        out[i * 4] = v >> 16; out[i * 4 + 1] = v >> 8; out[i * 4 + 2] = v; out[i * 4 + 3] = 0xFF;
    }
    out[JW * JH * 4] = device_view(j->px) ? 1 : 0;
    return J_N;
}

static bool fj_save(Eng *e) {
    char sv[600];
    path_of(e, sv, sizeof sv, "saves", ".j2me");
    uint32_t n = j2me_save(NULL, 0);
    uint8_t *b = malloc(n + 1);
    j2me_save(b, n);
    bool ok = write_file_atomic(sv, b, n);
    free(b);
    if (ok) j2me_save_dirty(true);
    return ok;
}

static void fj_release(Eng *e) {
    j2me_pause();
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
