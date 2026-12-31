/* Tomomix Android: one running Tama, whatever core plays it.
 *
 * The whole live loop runs here in C on its own thread: input, stepping,
 * sound, screen. Kotlin only starts/stops it, feeds button presses and
 * draws the frames it is told about. Same split as the iOS engines, minus
 * the per-frame trips through a managed language. */
#ifndef TOMOMIX_HOST_H
#define TOMOMIX_HOST_H

#include <stdbool.h>
#include <stdint.h>
#include <time.h>
#include <pthread.h>
#include "input.h"
#include "call_detect.h"
#include "link_port.h"

enum Family { FAM_CTAMA = 0, FAM_V1 = 1, FAM_T7 = 2, FAM_T18 = 3, FAM_V3 = 4, FAM_J2ME = 5, FAM_MIX = 6, FAM_SMART = 7, FAM_PIX = 8 };

/* What one frame looks like, family by family (the "frame" bytes Kotlin
 * copies out):
 *   CTAMA, T18, MIX, SMART, PIX: RGBA, 128x128x4.
 *   V1:  32x16 dots (0/1), then 8 icons (0/1), then 1 byte of lamps.
 *   T7:  48x31 grey levels (0..3), then 10 icons (0..3).
 *   V3:  32x30 dots (0/1), then 10 icons (0/1), then 1 byte screen-on.  */
#define FRAME_MAX (240 * 320 * 4 + 16)

/* Flags handed to Kotlin with each frame notification. */
#define EV_FRAME   1  /* a new picture is ready */
#define EV_CALL    2  /* the Tama just started calling for attention */
#define EV_CLOCK   4  /* the app set the toy's clock by itself (V3) */
#define EV_SAVED   8  /* the once-a-minute save is on disk (nSavedSecs) */
#define EV_TAP_MISSED    16  /* "Random Tap": the toy didn't notice */
#define EV_TAP_NONE_LEFT 32  /* "Random Tap": a Friends has used up today's bumps */

typedef struct Eng Eng;
bool catch_up_look(Eng *e, int stage, double at, bool called);
#define NOT_YET -1e9 /* catch_up_look: not found so far */

struct Eng {
    int family;
    char id[64];        /* this Tama's own name: its files are under it */
    char model[64];     /* which toy it is: id without a copy's "~N" */
    char root[512];      /* files dir: <root>/roms/<id>.bin, <root>/saves/... */

    /* Which of its core's two copies runs it, 0 or 1 (Tools/two_copies.py):
     * 1 only for the second of two toys connected on this phone (LocalLink.kt).
     * The colour core has no copies, it can run any number. Set before boot. */
    int copy;

    /* Family-private state. */
    void *priv;

    /* Live thread. */
    pthread_t thread;
    bool running;
    volatile bool stop;
    volatile int ff;               /* fast-forward on (2x) */
    InputCtl input;

    /* Pending one-shot requests from the UI, taken by the live thread. */
    pthread_mutex_t req_lock;
    int req_nav_light;             /* -1 none */
    int req_nav_count;
    int req_points;                /* -1 none */
    bool req_hearts;               /* "Fill Hearts" */
    bool req_tap;                  /* "Random Tap" (4U, 4U+, Friends) */
    int tap_event;                 /* its EV_TAP_* to tell, live thread only */
    uint8_t req_name[32];
    int req_name_len;              /* 0 none */
    int req_name_kind;             /* 0 owner, 1 pet (V3) */
    char req_password[11];         /* V3 password to type, "" none */
    /* Meets/On marriage (marry_jni.c): 0 none, -1 cancel, else IOS_T18_MM_FROM_* + 1 */
    int req_mm;
    int req_mm_ids[4], req_mm_pal[4];
    int req_mm_sex, req_mm_english, req_mm_dna, req_mm_seed;
    /* Gotchi Figure (Tama-Go): a plug/unplug waiting for the core. Set
     * before boot, boot plugs it in at once; set while live, the next
     * frame unplugs and plugs the new one in a moment later. */
    bool req_fig_set;
    uint8_t *req_fig;              /* NULL = unplug */
    uint32_t req_fig_len;

    /* Time bookkeeping: emulated seconds advanced while live, and the
     * part of that which was fast-forward extra. */
    double live_secs;
    double ff_extra_secs;

    /* Global Clock: seconds this Tama's time runs ahead of (or behind)
     * the phone's, for the clocks the core sets itself (T18 cold boot,
     * V3 setup). iOS GlobalClock.offset(for:). */
    long clock_shift;

    /* Frame handoff. */
    pthread_mutex_t frame_lock;
    uint8_t frame[FRAME_MAX];
    int frame_len;
    uint32_t frame_seq;
    uint8_t glow[3];               /* average screen colour (ambient theme) */

    /* Sound. */
    int game_lang;                 /* J2ME menu language: 0-4 = en es fr de it */
    int sound_pcm;                 /* 1: core makes PCM; 0: tone synth (none now) */
    void *audio;
    int sample_rate;

    /* Callback into Kotlin. */
    void *jvm_obj;                 /* global ref to the NativeEngine */

    /* Settings pushed from Kotlin. */
    int rtc_mult;
    bool stay_awake;
    bool notify_catchup_calls;
    /* Settings → Speed above 2x on the whole-device families: their beeps
     * would only chirp, so the sound stays off (audio.c). */
    volatile bool muted;
    volatile bool quiet;           /* connected on this phone to the toy on screen, which is the one heard */
    volatile bool hush;            /* frames run back to back, or again (link_quick.c) */
    bool unsure;                   /* and may still be taken back: keep the last picture */
    /* "Pet Stats" (pet_stats.h), looked at twice a second by the live loop: the
     * one shown, and the last look. A change counts once two looks agree. */
    volatile int stats;
    volatile int stats_asked;      /* looks left since the page last asked: none while the line is off */
    int stats_seen, stats_wait;
    int catchup_called;            /* a call was seen during catch-up */
    int catchup_again;             /* only the one it was already calling for */
    double boot_ahead_secs;        /* phone games: boots this long after now (fj_next_call) */
    /* Growing up, while time away is played (catch_up_look). */
    int stage, stage_seen;         /* the pet's age group as last known, and at the last look */
    int catchup_grew;              /* it grew up during catch-up */
    /* Looking ahead (nNextCall): the first call and the first growing up,
     * in seconds of this catch-up (NOT_YET: none so far). */
    bool ahead;
    double call_at, grew_at;
    double ahead_enough;           /* with a call found, how far to go on for the other */

    /* Link (nearby play): bytes the other side sent / this side sent. */
    pthread_mutex_t link_lock;
    uint8_t link_in[4096];
    int link_in_len;
    uint8_t link_out[4096];
    int link_out_len;
    bool link_on;
    bool link_plain;              /* LinkPort.plain */

    /* The save made once a minute while playing (host.c autosave). */
    struct SaveJob *save_job;      /* being written, live thread only */
    double save_due;               /* now_secs() of the next one */
    double saved_live, saved_ff;   /* live_secs and ff_extra_secs it holds */

    LinkPort *port;               /* set while linked to another phone (link_lock; holds a reference) */
    LinkPort *frame_port;         /* the port this frame uses, live thread only */
    uint8_t *copies;              /* of the toy, before each recent frame (link_quick.c) */
};

/* Per-family operations (fam_*.c). All return false/0 on failure. */
typedef struct {
    bool   (*boot)(Eng *e);                       /* load firmware + save files */
    double (*catchup)(Eng *e, double secs, double budget_secs, bool *called);
    void   (*frame)(Eng *e, uint8_t mask, bool fast, bool *called, bool *clock_set);
    int    (*render)(Eng *e, uint8_t *out, bool *changed); /* returns frame byte length */
    bool   (*save)(Eng *e);                       /* writes this family's files */
    void   (*release)(Eng *e);                    /* frees the core */
    void   (*tone)(Eng *e, bool *on, float *hz);  /* synth families */
    uint32_t (*pcm)(Eng *e, int16_t *out, uint32_t n, bool restarted); /* PCM families */
    void   (*sound_live)(Eng *e, bool on, int rate);
    void   (*sound_capture)(Eng *e, bool on);
    void   (*sound_speed)(Eng *e, int k);
    bool   (*sound_busy)(Eng *e);
    bool   (*set_clock)(Eng *e, int y, int mo, int d, int h, int mi, int s);
    bool   (*set_points)(Eng *e, int value);
    bool   (*fill_hearts)(Eng *e);                /* colour core; the others take req_hearts */
    int    (*pet_stats)(Eng *e);                  /* colour core; the others: look_at_stats */
    bool   (*set_name)(Eng *e, const uint8_t *bytes, int len, int kind);
    int    (*get_points)(Eng *e);
    uint16_t (*lights)(Eng *e);                   /* menu lights, for icon nav */
    void   (*apply_settings)(Eng *e);
    void   (*link_give)(Eng *e, const uint8_t *b, int n);
    int    (*link_take)(Eng *e, uint8_t *b, int max);
    /* For a quick connection (link_quick.c): a copy of the running toy, made
     * before `frame`, and going back to it. None from before `settled` will
     * be gone back to; copy_end: none at all. */
    size_t (*copy_size)(Eng *e);
    void   (*copy_save)(Eng *e, uint8_t *to, uint32_t frame, uint32_t settled);
    void   (*copy_load)(Eng *e, const uint8_t *from, uint32_t frame);
    void   (*copy_end)(Eng *e);
} FamOps;

extern const FamOps fam_ctama_ops, fam_v1_ops, fam_t7_ops, fam_t18_ops, fam_v3_ops, fam_j2me_ops, fam_mix_ops, fam_smart_ops, fam_pix_ops;
const FamOps *fam_ops(int family);
/* nNextCall for Tamagotchi Monster, which has no time to play through. */
bool fj_next_call(Eng *e, double from, double max, double budget, double r[3]);

/* Helpers shared by the families. */
void path_of(const Eng *e, char *out, int outsz, const char *dir, const char *ext);
uint8_t *read_file(const char *path, uint32_t *len);
bool write_file_atomic(const char *path, const uint8_t *data, uint32_t len);
bool file_exists(const char *path);
/* While the once-a-minute save collects a family's files, write_file_atomic
 * only copies them, to be written in order on a thread of their own. A family
 * with slower work to put off hands it over whole; `drop` frees `arg`. */
bool save_deferring(void);
void save_defer(bool (*write)(void *arg), void (*drop)(void *arg), void *arg);
double now_secs(void);
void local_time_now(const Eng *e, int out6[6]); /* y mo d h mi s, moved by e->clock_shift */

/* One toy at a time on each copy of a global-state core: the gate
 * serializes boots (live engine, catch-up, peek, widget). */
void fam_gate_lock(const Eng *e);
void fam_gate_unlock(const Eng *e);

/* This thread's calls to the cores are for this toy's copy from now on. */
void use_core(const Eng *e);
/* A Kotlin handle, ready for calls to its core. */
static inline Eng *eng_of(int64_t h) {
    Eng *e = (Eng *)(intptr_t)h;
    use_core(e);
    return e;
}

/* Settings → Speed for the families without a separate clock chip
 * (first-gen, Tama-Go/Friends, V3, Monster): the whole device runs that
 * much faster, 1-60x (rtc_mult carries it; Kotlin keeps it on the ladder). */
static inline int64_t host_mono_ns(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}

static inline int whole_device_speed(const Eng *e) {
    int k = e->rtc_mult;
    return k < 1 ? 1 : k > 60 ? 60 : k;
}

/* The UI's pending figure or card (Eng.req_fig); the caller owns the bytes, NULL = unplug. */
bool take_figure(Eng *e, uint8_t **data, uint32_t *len);

#endif
