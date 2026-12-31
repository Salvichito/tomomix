/* Engine lifecycle, the live 60 Hz loop and the JNI bridge. */
#include "host.h"
#include "link_quick.h"
#include "audio.h"
#include "ios_hal.h"
#include "ios_mix.h"
#include "ios_smart.h"
#include "ios_pix.h"
#include "ios_t18.h"
#include "ios_t7.h"
#include "ios_v3.h"
#include "j2me.h"
#include "emu.h"
#include <jni.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "TomoHost", __VA_ARGS__)

static JavaVM *g_vm;

/* ---- helpers ------------------------------------------------------------ */

const FamOps *fam_ops(int f) {
    switch (f) {
    case FAM_CTAMA: return &fam_ctama_ops;
    case FAM_V1: return &fam_v1_ops;
    case FAM_T7: return &fam_t7_ops;
    case FAM_T18: return &fam_t18_ops;
    case FAM_J2ME: return &fam_j2me_ops;
    case FAM_MIX: return &fam_mix_ops;
    case FAM_SMART: return &fam_smart_ops;
    case FAM_PIX: return &fam_pix_ops;
    default: return &fam_v3_ops;
    }
}

void path_of(const Eng *e, char *out, int n, const char *dir, const char *ext) {
    snprintf(out, n, "%s/%s/%s%s", e->root, dir, e->id, ext);
}

uint8_t *read_file(const char *path, uint32_t *len) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (n <= 0) { fclose(f); return NULL; }
    uint8_t *b = malloc((size_t)n);
    if (!b) { fclose(f); return NULL; }
    if (fread(b, 1, (size_t)n, f) != (size_t)n) { free(b); fclose(f); return NULL; }
    fclose(f);
    *len = (uint32_t)n;
    return b;
}

static bool write_now(const char *path, const uint8_t *data, uint32_t len) {
    char tmp[700];
    snprintf(tmp, sizeof tmp, "%s.tmp", path);
    int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (fd < 0) return false;
    uint32_t done = 0;
    while (done < len) {
        ssize_t w = write(fd, data + done, len - done);
        if (w <= 0) { close(fd); unlink(tmp); return false; }
        done += (uint32_t)w;
    }
    fsync(fd);
    close(fd);
    return rename(tmp, path) == 0;
}

/* ---- the once-a-minute save ---------------------------------------------- */

/* While a pet is open its save is refreshed every minute (iOS AutoSave.swift),
 * so a crash or the system closing the app costs a minute at most. The live
 * thread copies what to write between two frames; writing it (and, on the
 * color models, checksumming megabytes) happens on a thread of its own. */
#define AUTOSAVE_SECS 60.0

typedef struct {
    bool (*write)(void *arg);
    void (*drop)(void *arg);
    void *arg;
} SaveStep;

typedef struct SaveJob {
    pthread_t thread;
    atomic_bool done;
    bool ok;
    int n;
    SaveStep step[4];
} SaveJob;

/* Set on the live thread while a family's save() is being collected. */
static _Thread_local SaveJob *t_collecting;

bool save_deferring(void) { return t_collecting != NULL; }

void save_defer(bool (*write)(void *arg), void (*drop)(void *arg), void *arg) {
    SaveJob *j = t_collecting;
    if (j->n < (int)(sizeof j->step / sizeof *j->step)) j->step[j->n++] = (SaveStep){write, drop, arg};
    else { j->ok = false; drop(arg); }
}

typedef struct { char path[600]; uint32_t len; uint8_t data[]; } FileCopy;

static bool write_copy(void *arg) { FileCopy *f = arg; return write_now(f->path, f->data, f->len); }

bool write_file_atomic(const char *path, const uint8_t *data, uint32_t len) {
    if (!save_deferring()) return write_now(path, data, len);
    FileCopy *f = malloc(sizeof *f + len);
    if (!f) return false;
    snprintf(f->path, sizeof f->path, "%s", path);
    f->len = len;
    memcpy(f->data, data, len);
    save_defer(write_copy, free, f);
    return true;
}

static void *save_thread(void *arg) {
    SaveJob *j = arg;
    for (int i = 0; i < j->n; i++) {
        if (!j->step[i].write(j->step[i].arg)) j->ok = false;
        j->step[i].drop(j->step[i].arg);
    }
    atomic_store(&j->done, true);
    return NULL;
}

/* Waits for the save being written, if any; whether it all reached the disk. */
static bool autosave_finish(Eng *e) {
    SaveJob *j = e->save_job;
    if (!j) return false;
    pthread_join(j->thread, NULL);
    bool ok = j->ok;
    free(j);
    e->save_job = NULL;
    return ok;
}

/* Live thread, between frames. True once a save has reached the disk. Not
 * while linked, nor for the phone games, whose save closes the game. */
static bool autosave(Eng *e) {
    if (e->save_job) return atomic_load(&e->save_job->done) && autosave_finish(e);
    double now = now_secs();
    if (now < e->save_due || e->link_on || e->family == FAM_J2ME) return false;
    e->save_due = now + AUTOSAVE_SECS;
    SaveJob *j = calloc(1, sizeof *j);
    if (!j) return false;
    j->ok = true;
    t_collecting = j;
    bool ok = fam_ops(e->family)->save(e);
    t_collecting = NULL;
    e->saved_live = e->live_secs;
    e->saved_ff = e->ff_extra_secs;
    if (ok && j->n && pthread_create(&j->thread, NULL, save_thread, j) == 0) { e->save_job = j; return false; }
    for (int i = 0; i < j->n; i++) j->step[i].drop(j->step[i].arg);
    free(j);
    return false;
}

bool file_exists(const char *path) { struct stat st; return stat(path, &st) == 0; }

double now_secs(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec + ts.tv_nsec / 1e9;
}

void local_time_now(const Eng *e, int t[6]) {
    time_t now = time(NULL) + (e ? e->clock_shift : 0);
    struct tm lt; localtime_r(&now, &lt);
    t[0] = lt.tm_year + 1900; t[1] = lt.tm_mon + 1; t[2] = lt.tm_mday;
    t[3] = lt.tm_hour; t[4] = lt.tm_min; t[5] = lt.tm_sec;
}

#define GATES PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER, \
    PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER, \
    PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER
static pthread_mutex_t g_gates[2][9] = { { GATES }, { GATES } };
/* The colour core keeps its state in its own struct: no gate needed. */
void fam_gate_lock(const Eng *e) { if (e->family != FAM_CTAMA) pthread_mutex_lock(&g_gates[e->copy][e->family]); }
void fam_gate_unlock(const Eng *e) { if (e->family != FAM_CTAMA) pthread_mutex_unlock(&g_gates[e->copy][e->family]); }

void use_core(const Eng *e) {
    switch (e->family) {
    case FAM_V1: ios_hal_use_copy(e->copy); break;
    case FAM_T7: ios_t7_use_copy(e->copy); break;
    case FAM_T18: ios_t18_use_copy(e->copy); break;
    case FAM_V3: ios_v3_use_copy(e->copy); break;
    case FAM_MIX: ios_mix_use_copy(e->copy); break;
    case FAM_SMART: ios_smart_use_copy(e->copy); break;
    case FAM_PIX: ios_pix_use_copy(e->copy); break;
    }
}

/* ---- the live loop -------------------------------------------------------- */

static void notify(Eng *e, JNIEnv *env, jmethodID mid, int events) {
    if (env && mid && e->jvm_obj) (*env)->CallVoidMethod(env, (jobject)e->jvm_obj, mid, events);
}

/* p: the port it is from. Kotlin drops it if the connection has moved on to another. */
static void send_link(Eng *e, JNIEnv *env, jmethodID mid, const LinkPort *p, const LpMsg *m) {
    if (!m->n || !mid) return;
    jbyteArray a = (*env)->NewByteArray(env, m->n);
    (*env)->SetByteArrayRegion(env, a, 0, m->n, (const jbyte *)m->b);
    (*env)->CallVoidMethod(env, (jobject)e->jvm_obj, mid, (jlong)(intptr_t)p, a);
    (*env)->DeleteLocalRef(env, a);
}

/* Before a frame: the other Tama's next frame of events, waiting for it if
 * needed (at most LINK_MAX_WAIT, then carry on alone). False if asked to stop. */
/* 5 s, as iOS LinkPort.maxWaitNanos: half a second gave up on every
 * internet hiccup, and the P's (minutes of exchange over the relay) then
 * always failed. Holding still costs nothing; the Tama's time stops too. */
#define LINK_MAX_WAIT 5.0

static bool link_before(Eng *e, JNIEnv *env, jmethodID send) {
    pthread_mutex_lock(&e->link_lock);
    LinkPort *p = e->link_on ? e->port : NULL;
    lp_retain(p); /* a connection may end or be replaced mid-frame */
    pthread_mutex_unlock(&e->link_lock);
    e->frame_port = p;
    if (!p) return true;
    uint8_t ev[LP_MAXEV];
    int n = 0;
    LpMsg confirm;
    double started = now_secs();
    for (;;) {
        int run = lp_next_step(p, ev, &n, &confirm);
        send_link(e, env, send, p, &confirm);
        if (run) break;
        if (e->stop) { e->frame_port = NULL; lp_release(p); return false; }
        if (now_secs() - started > LINK_MAX_WAIT) {
            LpMsg done; lp_give_up(p, &done); send_link(e, env, send, p, &done);
            n = 0;
            break;
        }
        struct timespec ts = {0, lp_rushing(p) ? 100000 : 2000000};
        nanosleep(&ts, NULL);
    }
    if (n > 0) {
        pthread_mutex_lock(&e->link_lock);
        if (e->link_in_len + n <= (int)sizeof e->link_in) { memcpy(e->link_in + e->link_in_len, ev, (size_t)n); e->link_in_len += n; }
        pthread_mutex_unlock(&e->link_lock);
    }
    return true;
}

static void link_after(Eng *e, JNIEnv *env, jmethodID send) {
    LinkPort *p = e->frame_port;
    if (!p) return;
    e->frame_port = NULL;
    uint8_t ev[LP_MAXEV];
    int n;
    pthread_mutex_lock(&e->link_lock);
    n = e->link_out_len > LP_MAXEV ? LP_MAXEV : e->link_out_len;
    memcpy(ev, e->link_out, (size_t)n);
    memmove(e->link_out, e->link_out + n, (size_t)(e->link_out_len - n));
    e->link_out_len -= n;
    pthread_mutex_unlock(&e->link_lock);
    LpMsg m;
    lp_finish_frame(p, ev, n, &m);
    send_link(e, env, send, p, &m);
    lp_release(p);
}

typedef struct { Eng *e; JNIEnv *env; jmethodID mid; const LinkPort *p; } SendTo;
static void send_quick(void *to, const uint8_t *msg, int n) {
    SendTo *t = to;
    jbyteArray a = (*t->env)->NewByteArray(t->env, n);
    (*t->env)->SetByteArrayRegion(t->env, a, 0, n, (const jbyte *)msg);
    (*t->env)->CallVoidMethod(t->env, (jobject)t->e->jvm_obj, t->mid, (jlong)(intptr_t)t->p, a);
    (*t->env)->DeleteLocalRef(t->env, a);
}

/* A screen frame's worth of a quick connection (link_quick.h), if this one
 * is. False: it isn't. */
static bool quick_frame(Eng *e, uint8_t mask, bool *called, bool *clock_set, JNIEnv *env, jmethodID send) {
    pthread_mutex_lock(&e->link_lock);
    LinkPort *p = e->link_on && e->port->swap ? e->port : NULL;
    lp_retain(p);
    pthread_mutex_unlock(&e->link_lock);
    if (!p) { quick_end(e); return false; }
    SendTo to = {e, env, send, p};
    double started = now_secs();
    while (!quick_tick(e, p, mask, called, clock_set, send_quick, &to) && !e->stop) {
        if (now_secs() - started > LINK_MAX_WAIT) { quick_give_up(p, send_quick, &to); started = now_secs(); }
        struct timespec ts = {0, 1000000};
        nanosleep(&ts, NULL);
    }
    lp_release(p);
    return true;
}

/* Live thread, between frames (iOS PetStatsReader). */
static void look_at_stats(Eng *e) {
    if (e->stats_asked <= 0 || --e->stats_wait > 0) return;
    e->stats_asked--;
    e->stats_wait = 30;
    int now = -1;
    switch (e->family) {
    case FAM_CTAMA: now = fam_ops(e->family)->pet_stats(e); break;
    case FAM_V1: now = ios_hal_pet_stats(); break;
    case FAM_T7: now = ios_t7_pet_stats(); break;
    case FAM_T18: now = ios_t18_pet_stats(); break;
    case FAM_V3: now = ios_v3_pet_stats(); break;
    case FAM_MIX: now = ios_mix_pet_stats(); break;
    case FAM_SMART: now = ios_smart_pet_stats(); break;
    case FAM_PIX: now = ios_pix_pet_stats(); break;
    case FAM_J2ME: now = j2me_tm_pet_stats(); break;
    }
    if (now >= 0 && now == e->stats_seen) e->stats = now;
    e->stats_seen = now;
}

static void *run_loop(void *arg) {
    Eng *e = arg;
    use_core(e);
    JNIEnv *env = NULL;
    JavaVMAttachArgs aa = {JNI_VERSION_1_6, "TamaEngine", NULL};
    (*g_vm)->AttachCurrentThread(g_vm, &env, &aa);
    jclass cls = (*env)->GetObjectClass(env, (jobject)e->jvm_obj);
    jmethodID mid = (*env)->GetMethodID(env, cls, "onNative", "(I)V");
    jmethodID send = (*env)->GetMethodID(env, cls, "onLinkSend", "(J[B)V");
    (*env)->DeleteLocalRef(env, cls);
    /* Like the iOS engines' .userInitiated: ahead of background work, but
     * the loop paces itself with its own sleep, not priority. */
    setpriority(PRIO_PROCESS, 0, -2);

    const FamOps *ops = fam_ops(e->family);
    static uint8_t scratch_dummy;
    (void)scratch_dummy;
    uint8_t *scratch = malloc(FRAME_MAX);
    const long frame_ns = 1000000000L / 60;
    struct timespec next;
    clock_gettime(CLOCK_MONOTONIC, &next);
    double shown = 0;

    while (!e->stop) {
        uint8_t mask = input_mask(&e->input);
        bool called = false, clock_set = false;
        /* Two toys on this phone, talking: no pause between frames, no sound,
         * and a picture as often as the screen shows one (LinkPort.rush). */
        bool rushing = false;
        if (!quick_frame(e, mask, &called, &clock_set, env, send)) {
            if (!link_before(e, env, send)) break;
            rushing = e->frame_port && lp_rushing(e->frame_port);
            e->hush = rushing;
            ops->frame(e, mask, e->ff != 0, &called, &clock_set);
            link_after(e, env, send);
        }
        audio_tick(e->audio, mask != 0);
        if (!e->unsure) look_at_stats(e);

        bool changed = false;
        bool skip = e->unsure || (rushing && now_secs() - shown < 0.015);
        int len = skip ? 0 : ops->render(e, scratch, &changed);
        if (!skip) shown = now_secs();
        int events = 0;
        if (changed) {
            pthread_mutex_lock(&e->frame_lock);
            memcpy(e->frame, scratch, (size_t)len);
            e->frame_len = len;
            e->frame_seq++;
            pthread_mutex_unlock(&e->frame_lock);
            events |= EV_FRAME;
        }
        if (called) events |= EV_CALL;
        if (clock_set) events |= EV_CLOCK;
        if (autosave(e)) events |= EV_SAVED;
        events |= e->tap_event;
        e->tap_event = 0;
        if (events) notify(e, env, mid, events);

        /* One sleep per frame, to an absolute deadline. */
        next.tv_nsec += frame_ns;
        while (next.tv_nsec >= 1000000000L) { next.tv_nsec -= 1000000000L; next.tv_sec++; }
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        /* 64-bit: a long is 32 bits on 32-bit phones, and overflows after 2 s. */
        int64_t behind = (int64_t)(now.tv_sec - next.tv_sec) * 1000000000 + (now.tv_nsec - next.tv_nsec);
        if (behind > 250000000L) { next = now; } /* fell far behind (process frozen): resync */
        else if (rushing) {
            /* Lived ahead of the clock: not to be caught up on later. */
            if (behind < 0) e->ff_extra_secs += (double)-behind / 1e9;
            next = now;
        }
        else if (behind < 0) {
            while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &next, NULL) == EINTR) {}
        }
    }
    free(scratch);
    quick_end(e);
    (*g_vm)->DetachCurrentThread(g_vm);
    return NULL;
}

/* ---- JNI ------------------------------------------------------------------ */

#define H(h) eng_of(h)
#define FN(name) Java_com_fluorescente_tomomix_core_NativeEngine_##name

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) { g_vm = vm; return JNI_VERSION_1_6; }

JNIEXPORT jlong JNICALL FN(nCreate)(JNIEnv *env, jobject self, jint family, jstring id, jstring root) {
    Eng *e = calloc(1, sizeof *e);
    e->family = family;
    const char *s = (*env)->GetStringUTFChars(env, id, NULL);
    snprintf(e->id, sizeof e->id, "%s", s);
    /* A second copy of a model is "<model>~2" (see Catalog.kt). */
    snprintf(e->model, sizeof e->model, "%s", s);
    char *tilde = strrchr(e->model, '~');
    if (tilde) *tilde = 0;
    (*env)->ReleaseStringUTFChars(env, id, s);
    s = (*env)->GetStringUTFChars(env, root, NULL);
    snprintf(e->root, sizeof e->root, "%s", s);
    (*env)->ReleaseStringUTFChars(env, root, s);
    input_init(&e->input);
    pthread_mutex_init(&e->req_lock, NULL);
    pthread_mutex_init(&e->frame_lock, NULL);
    pthread_mutex_init(&e->link_lock, NULL);
    e->req_nav_light = -1;
    e->req_points = -1;
    e->stats = e->stats_seen = -1;
    e->rtc_mult = 1;
    e->stay_awake = true;
    e->sound_pcm = family == FAM_CTAMA || family == FAM_V1 || family == FAM_T7 || family == FAM_T18 || family == FAM_V3 || family == FAM_J2ME || family == FAM_MIX || family == FAM_SMART || family == FAM_PIX;
    e->jvm_obj = (*env)->NewGlobalRef(env, self);
    return (jlong)(intptr_t)e;
}

/* Not booted: which copy of its core it will run on (Eng.copy). */
JNIEXPORT void JNICALL FN(nUseCopy)(JNIEnv *env, jobject self, jlong h, jint copy) {
    Eng *e = (Eng *)(intptr_t)h;
    if (!e->priv) e->copy = copy == 1;
}

/* Connected on this phone to the toy on screen: that one is heard. */
JNIEXPORT void JNICALL FN(nSetQuiet)(JNIEnv *env, jobject self, jlong h, jboolean on) {
    ((Eng *)(intptr_t)h)->quiet = on;
}

JNIEXPORT jboolean JNICALL FN(nBoot)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (e->priv) return JNI_TRUE;
    fam_gate_lock(e);
    bool ok = fam_ops(e->family)->boot(e);
    if (!ok) { fam_gate_unlock(e); return JNI_FALSE; }
    const FamOps *ops = fam_ops(e->family);
    if (ops->apply_settings) ops->apply_settings(e);
    return JNI_TRUE;
}

/* Every catch-up loop, a few times a second or so. `stage`: the pet's age
 * group now (ios_*_stage), 0 if it's an egg or can't be read. `at`: seconds
 * played. True: looking ahead has found what it was after. iOS: CatchUpWatch. */
bool catch_up_look(Eng *e, int stage, double at, bool called) {
    if (stage > 0) {
        if (stage == e->stage_seen) { /* two looks agree */
            if (e->stage > 0 && stage > e->stage) {
                e->catchup_grew = 1;
                if (e->grew_at == NOT_YET) e->grew_at = at;
            }
            e->stage = stage;
        }
        e->stage_seen = stage;
    }
    if (!e->ahead) return false;
    if (called && e->call_at == NOT_YET) e->call_at = at;
    return e->call_at != NOT_YET && (e->grew_at != NOT_YET || at >= e->ahead_enough);
}

JNIEXPORT jdouble JNICALL FN(nCatchUp)(JNIEnv *env, jobject self, jlong h, jdouble secs, jdouble budget) {
    Eng *e = H(h);
    if (!e->priv || e->running || secs <= 0) return 0;
    bool called = false;
    double adv = fam_ops(e->family)->catchup(e, secs, budget, &called);
    /* A phone game may have booted again and failed: see nNextCall. */
    if (!e->priv) fam_gate_unlock(e);
    if (called) e->catchup_called = 1;
    return adv;
}

/* From another thread: the catch-up loops check stop and end soon
 * (ForegroundCatchUp). nStart clears it. */
JNIEXPORT void JNICALL FN(nAbortCatchUp)(JNIEnv *env, jobject self, jlong h) {
    H(h)->stop = true;
}

JNIEXPORT jboolean JNICALL FN(nTakeCatchUpCall)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    bool c = e->catchup_called;
    e->catchup_called = 0;
    return c;
}

/* During catch-up it went on calling for what the player already knew. */
JNIEXPORT jboolean JNICALL FN(nTakeCatchUpGrew)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    bool c = e->catchup_grew;
    e->catchup_grew = 0;
    return c ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL FN(nTakeCatchUpAgain)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    bool c = e->catchup_again;
    e->catchup_again = 0;
    return c;
}

JNIEXPORT jboolean JNICALL FN(nStart)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (!e->priv) return JNI_FALSE;
    if (e->running) return JNI_TRUE;
    const FamOps *ops = fam_ops(e->family);
    e->audio = audio_open(e);
    e->sample_rate = audio_sample_rate(e->audio);
    if (e->sound_pcm && ops->sound_live) ops->sound_live(e, true, e->sample_rate);
    e->stop = false;
    e->live_secs = 0;
    e->ff_extra_secs = 0;
    e->save_due = now_secs() + AUTOSAVE_SECS;
    e->muted = false;
    e->running = true;
    if (pthread_create(&e->thread, NULL, run_loop, e) != 0) {
        e->running = false;
        audio_close(e->audio);
        e->audio = NULL;
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL FN(nStop)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (!e->running) return;
    e->stop = true;
    pthread_join(e->thread, NULL);
    autosave_finish(e);   /* before the final save writes the same files */
    e->running = false;
    e->ff = 0;
    audio_close(e->audio);
    e->audio = NULL;
}

JNIEXPORT jboolean JNICALL FN(nSave)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (!e->priv || e->running) return JNI_FALSE;
    return fam_ops(e->family)->save(e);
}

JNIEXPORT void JNICALL FN(nReleaseCore)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (e->running) FN(nStop)(env, self, h);
    if (!e->priv) return;
    fam_ops(e->family)->release(e);
    e->priv = NULL;
    fam_gate_unlock(e);
}

JNIEXPORT void JNICALL FN(nDestroy)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    FN(nReleaseCore)(env, self, h);
    if (e->jvm_obj) (*env)->DeleteGlobalRef(env, (jobject)e->jvm_obj);
    free(e->req_fig);
    lp_release(e->port);
    free(e);
}

JNIEXPORT jboolean JNICALL FN(nT18Attention)(JNIEnv *env, jobject self, jlong h) {
    H(h);
    extern bool ios_t18_attention(void);
    return ios_t18_attention();
}

/* Meets/On: whether anything but time changed what it does next (since boot). */
JNIEXPORT jboolean JNICALL FN(nT18Touched)(JNIEnv *env, jobject self, jlong h) {
    H(h);
    extern bool ios_t18_touched(void);
    return ios_t18_touched();
}

/* Booted and never saved afterwards: plays ahead to its next call after `from`
 * seconds (NextCallAlerts). { seconds until it or -1, seconds looked }, or null
 * if nAbortCatchUp stopped it. A phone game counts from now, the others from
 * their save. */
static bool next_call_stop(void *e) { return ((Eng *)e)->stop; }
JNIEXPORT jdoubleArray JNICALL FN(nNextCall)(JNIEnv *env, jobject self, jlong h, jdouble from, jdouble max, jdouble enough, jdouble budget) {
    extern double ios_t18_next_call(double, double, double, double, bool (*)(void *), void *, double *, double *);
    Eng *e = H(h);
    if (!e->priv || e->running) return NULL;
    double r[3] = { -1, 0, -1 };
    if (e->family == FAM_T18) {
        r[0] = ios_t18_next_call(from, max, from + enough, budget, next_call_stop, e, &r[1], &r[2]);
    } else if (e->family == FAM_J2ME) {
        bool ok = fj_next_call(e, from, max, budget, r);
        /* It boots the game again and again: if the last one failed there's no
         * core left for nReleaseCore to give back, so give it back here. */
        if (!e->priv) fam_gate_unlock(e);
        if (!ok) return NULL;
    } else {
        const FamOps *ops = fam_ops(e->family);
        double end = now_secs() + budget, at = 0;
        bool called = false;
        /* Up to when the app was left; a call within seconds of it is news. */
        if (from > 30) {
            at = ops->catchup(e, from, budget, &called);
            if (e->stop || at < from - 30) return NULL;
            called = false;
        }
        double left = end - now_secs(), before = at;
        e->ahead = true;
        e->call_at = e->grew_at = NOT_YET;
        e->ahead_enough = enough;
        if (left > 0) at += ops->catchup(e, max - at, left, &called);
        e->ahead = false;
        /* Below 0: the Smart still had time to replay from before the save,
         * and called in that. It's calling now. */
        if (e->call_at != NOT_YET) r[0] = before + e->call_at > 0 ? before + e->call_at : 0;
        if (e->grew_at != NOT_YET) r[2] = before + e->grew_at > 0 ? before + e->grew_at : 0;
        r[1] = at;
    }
    if (e->stop) return NULL;
    jdoubleArray a = (*env)->NewDoubleArray(env, 3);
    if (a) (*env)->SetDoubleArrayRegion(env, a, 0, 3, r);
    return a;
}

/* A saved m!x's still picture; the core must not be saved after this. */
JNIEXPORT jboolean JNICALL FN(nMixDrawForPeek)(JNIEnv *env, jobject self, jlong h) {
    H(h);
    extern bool ios_mix_draw_for_peek(void);
    return ios_mix_draw_for_peek();
}

JNIEXPORT void JNICALL FN(nPixGesture)(JNIEnv *env, jobject self, jlong h, jint code) {
    H(h);
    ios_pix_gesture(code);
}

JNIEXPORT jint JNICALL FN(nPixTouch)(JNIEnv *env, jobject self, jlong h, jfloat x) {
    H(h);
    return ios_pix_touch(x);
}

JNIEXPORT void JNICALL FN(nPixTouchAll)(JNIEnv *env, jobject self, jlong h) {
    H(h);
    ios_pix_touch_all();
}

JNIEXPORT void JNICALL FN(nPixShutter)(JNIEnv *env, jobject self, jlong h, jboolean down) {
    H(h);
    ios_pix_shutter(down);
}

JNIEXPORT void JNICALL FN(nSmartSkipFades)(JNIEnv *env, jclass cls, jboolean on) {
    for (int copy = 1; copy >= 0; copy--) { ios_smart_use_copy(copy); ios_smart_skip_fades(on); }
}

/* Smart motion sensor and microphone (SmartSensors.kt): any thread. */
JNIEXPORT void JNICALL FN(nSmartMotion)(JNIEnv *env, jobject self, jlong h, jfloat x, jfloat y, jfloat z) {
    H(h);
    ios_smart_motion(x, y, z);
}

JNIEXPORT void JNICALL FN(nSmartShake)(JNIEnv *env, jobject self, jlong h, jboolean on) {
    H(h);
    ios_smart_shake(on);
}

JNIEXPORT void JNICALL FN(nSmartMicLevel)(JNIEnv *env, jobject self, jlong h, jfloat level) {
    H(h);
    ios_smart_mic_level(level);
}

JNIEXPORT jlong JNICALL FN(nSmartOwedSeconds)(JNIEnv *env, jobject self, jlong h) {
    H(h);
    return (jlong)ios_smart_owed_seconds();
}

JNIEXPORT jboolean JNICALL FN(nPixCameraActive)(JNIEnv *env, jobject self, jlong h) {
    H(h);
    return ios_pix_camera_active();
}

JNIEXPORT void JNICALL FN(nPixCamera)(JNIEnv *env, jobject self, jlong toy, jbyteArray frame,
                                      jint w, jint h, jint rotation, jboolean mirror) {
    H(toy);
    if (!frame) { ios_pix_camera_reset(); return; }
    if (w < 4 || w > 8192 || h < 4 || h > 8192 ||
        (*env)->GetArrayLength(env,frame) < w*h*3/2) return;
    jbyte *p = (*env)->GetByteArrayElements(env,frame,NULL);
    if (!p) return;
    ios_pix_camera_nv21((uint8_t *)p,w,h,rotation,mirror);
    (*env)->ReleaseByteArrayElements(env,frame,p,JNI_ABORT);
}

JNIEXPORT void JNICALL FN(nSmartTouch)(JNIEnv *env, jobject self, jlong h, jint quarter) {
    Eng *e = H(h);
    if (e->family == FAM_SMART && e->priv) ios_smart_touch(quarter);
    extern void fc_touch(Eng *, int);
    if (e->family == FAM_CTAMA) fc_touch(e, quarter);
}

JNIEXPORT void JNICALL FN(nButton)(JNIEnv *env, jobject self, jlong h, jint b, jboolean down) {
    Eng *e = H(h);
    if (down) input_press(&e->input, b); else input_release(&e->input, b);
}

/* Takes the UI's pending figure (or TamaSma Card) request, if any (caller owns the bytes). */
bool take_figure(Eng *e, uint8_t **data, uint32_t *len) {
    pthread_mutex_lock(&e->req_lock);
    bool set = e->req_fig_set;
    *data = e->req_fig; *len = e->req_fig_len;
    e->req_fig_set = false; e->req_fig = NULL; e->req_fig_len = 0;
    pthread_mutex_unlock(&e->req_lock);
    return set;
}

/* Gotchi Figure or TamaSma Card: plug in (bytes) or unplug (null). See Eng.req_fig. */
JNIEXPORT void JNICALL FN(nSetFigure)(JNIEnv *env, jobject self, jlong h, jbyteArray bytes) {
    Eng *e = H(h);
    uint8_t *copy = NULL;
    uint32_t n = 0;
    if (bytes) {
        n = (uint32_t)(*env)->GetArrayLength(env, bytes);
        copy = malloc(n ? n : 1);
        (*env)->GetByteArrayRegion(env, bytes, 0, (jsize)n, (jbyte *)copy);
    }
    pthread_mutex_lock(&e->req_lock);
    free(e->req_fig);
    e->req_fig = copy; e->req_fig_len = n; e->req_fig_set = true;
    pthread_mutex_unlock(&e->req_lock);
}

JNIEXPORT void JNICALL FN(nSetFastForward)(JNIEnv *env, jobject self, jlong h, jboolean on) {
    H(h)->ff = on ? 1 : 0;
}

/* Copies the newest frame; returns its sequence number (0 = none yet). */
JNIEXPORT jint JNICALL FN(nCopyFrame)(JNIEnv *env, jobject self, jlong h, jbyteArray out) {
    Eng *e = H(h);
    pthread_mutex_lock(&e->frame_lock);
    jint seq = (jint)e->frame_seq;
    int n = e->frame_len;
    jsize cap = (*env)->GetArrayLength(env, out);
    if (n > cap) n = cap;
    if (n > 0) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)e->frame);
    pthread_mutex_unlock(&e->frame_lock);
    return seq;
}

/* Renders the current state synchronously (engine not running): for the
 * paused screen, the widget and backups. Returns the frame length. */
JNIEXPORT jint JNICALL FN(nRenderNow)(JNIEnv *env, jobject self, jlong h, jbyteArray out) {
    Eng *e = H(h);
    if (!e->priv || e->running) return 0;
    uint8_t *buf = calloc(1, FRAME_MAX);   /* an all-black screen isn't written */
    bool changed;
    if (e->family == FAM_T18) {
        /* draw_for_peek: wake the toy long enough to draw a picture */
        extern bool ios_t18_draw_for_peek(void);
        ios_t18_draw_for_peek();
    }
    int n = fam_ops(e->family)->render(e, buf, &changed);
    jsize cap = (*env)->GetArrayLength(env, out);
    if (n > cap) n = cap;
    (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)buf);
    free(buf);
    return n;
}

JNIEXPORT jboolean JNICALL FN(nSetClock)(JNIEnv *env, jobject self, jlong h, jint y, jint mo, jint d, jint hh, jint mi, jint s) {
    Eng *e = H(h);
    if (!e->priv || e->running) return JNI_FALSE;
    const FamOps *ops = fam_ops(e->family);
    return ops->set_clock ? ops->set_clock(e, y, mo, d, hh, mi, s) : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL FN(nSetPoints)(JNIEnv *env, jobject self, jlong h, jint v) {
    Eng *e = H(h);
    const FamOps *ops = fam_ops(e->family);
    if (e->family == FAM_CTAMA) {
        if (e->running || !e->priv) return JNI_FALSE;
        return ops->set_points(e, v);
    }
    pthread_mutex_lock(&e->req_lock);
    e->req_points = v;
    pthread_mutex_unlock(&e->req_lock);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL FN(nFillHearts)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (e->family == FAM_CTAMA) {
        if (e->running || !e->priv) return JNI_FALSE;
        return fam_ops(e->family)->fill_hearts(e);
    }
    pthread_mutex_lock(&e->req_lock);
    e->req_hearts = true;
    pthread_mutex_unlock(&e->req_lock);
    return JNI_TRUE;
}

/* "Pet Stats" (pet_stats.h): 0 no pet, -1 not known yet. */
JNIEXPORT jint JNICALL FN(nPetStats)(JNIEnv *env, jobject self, jlong h) {
    H(h)->stats_asked = 6; /* three seconds; the page asks every second */
    return H(h)->stats;
}

/* "Random Tap": the 4U touches an NFC spot (random_tap.c), a Friends bumps a
 * pretend friend (t7_tap.c). Not while connected to another toy. */
JNIEXPORT void JNICALL FN(nRandomTap)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    pthread_mutex_lock(&e->req_lock);
    e->req_tap = true;
    pthread_mutex_unlock(&e->req_lock);
}

/* "Fill Every Heart": fills a booted pet that isn't on screen, to be saved
 * after. The seconds it had to run for that (the Meets/On and Pix are woken
 * first), -1 if nothing was filled (an egg, or gone: don't save), or -2 if it
 * still has time away to replay, which would empty them again. */
JNIEXPORT jdouble JNICALL FN(nFillHeartsClosed)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    if (!e->priv || e->running) return -1;
    switch (e->family) {
    case FAM_CTAMA: return fam_ops(e->family)->fill_hearts(e) ? 0 : -1;
    case FAM_V1: return ios_hal_fill_hearts() ? 0 : -1;
    case FAM_T7: ios_t7_fill_hearts(); return 0;
    case FAM_T18: return ios_t18_fill_hearts_closed();
    case FAM_V3: return ios_v3_fill_hearts() ? 0 : -1;
    case FAM_MIX: return ios_mix_owed_seconds() >= 60 ? -2 : ios_mix_fill_hearts() ? 0 : -1;
    case FAM_SMART: return ios_smart_owed_seconds() >= 60 ? -2 : ios_smart_fill_hearts() ? 0 : -1;
    case FAM_PIX: return ios_pix_fill_hearts_closed();
    case FAM_J2ME:
        if (!j2me_tm_fill_hearts()) return -1;
        for (int i = 0; i < 60; i++) j2me_run(j2me_now() + 16); /* its icon follows */
        return 1;
    }
    return -1;
}

JNIEXPORT jboolean JNICALL FN(nSetName)(JNIEnv *env, jobject self, jlong h, jbyteArray bytes, jint kind) {
    Eng *e = H(h);
    jsize n = (*env)->GetArrayLength(env, bytes);
    if (n > 32) n = 32;
    uint8_t b[32];
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)b);
    if (e->family == FAM_CTAMA) {
        if (e->running || !e->priv) return JNI_FALSE;
        return fam_ops(e->family)->set_name(e, b, n, kind);
    }
    pthread_mutex_lock(&e->req_lock);
    memcpy(e->req_name, b, n);
    e->req_name_len = n;
    e->req_name_kind = kind;
    pthread_mutex_unlock(&e->req_lock);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL FN(nOpenIcon)(JNIEnv *env, jobject self, jlong h, jint light, jint count) {
    Eng *e = H(h);
    pthread_mutex_lock(&e->req_lock);
    e->req_nav_light = light;
    e->req_nav_count = count;
    pthread_mutex_unlock(&e->req_lock);
}

JNIEXPORT void JNICALL FN(nSetOptions)(JNIEnv *env, jobject self, jlong h, jint rtc_mult, jboolean stay_awake) {
    Eng *e = H(h);
    e->rtc_mult = rtc_mult;
    e->stay_awake = stay_awake;
    const FamOps *ops = fam_ops(e->family);
    if (e->priv && ops->apply_settings) ops->apply_settings(e);
}

JNIEXPORT void JNICALL FN(nSetClockShift)(JNIEnv *env, jobject self, jlong h, jlong secs) {
    H(h)->clock_shift = (long)secs;
}

/* Phone games: the language a first start picks in the game's own menu. */
JNIEXPORT void JNICALL FN(nSetGameLanguage)(JNIEnv *env, jobject self, jlong h, jint lang) {
    H(h)->game_lang = lang;
}

JNIEXPORT jdoubleArray JNICALL FN(nLiveSecs)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    jdouble v[2] = {e->live_secs, e->ff_extra_secs};
    jdoubleArray a = (*env)->NewDoubleArray(env, 2);
    (*env)->SetDoubleArrayRegion(env, a, 0, 2, v);
    return a;
}

/* The same two, as they stood at the save EV_SAVED told about. */
JNIEXPORT jdoubleArray JNICALL FN(nSavedSecs)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    jdouble v[2] = {e->saved_live, e->saved_ff};
    jdoubleArray a = (*env)->NewDoubleArray(env, 2);
    (*env)->SetDoubleArrayRegion(env, a, 0, 2, v);
    return a;
}

JNIEXPORT void JNICALL FN(nSetVolume)(JNIEnv *env, jclass cls, jfloat v) { audio_set_volume(v); }

JNIEXPORT jint JNICALL FN(nSampleRate)(JNIEnv *env, jobject self, jlong h) { return H(h)->sample_rate; }

JNIEXPORT void JNICALL FN(nSetRecording)(JNIEnv *env, jobject self, jlong h, jboolean on) {
    audio_set_recording(H(h)->audio, on);
}

JNIEXPORT jint JNICALL FN(nTakeAudio)(JNIEnv *env, jobject self, jlong h, jshortArray out) {
    Eng *e = H(h);
    jsize n = (*env)->GetArrayLength(env, out);
    int16_t *buf = malloc(sizeof(int16_t) * (size_t)n);
    uint32_t got = audio_take_recorded(e->audio, buf, (uint32_t)n);
    if (got) (*env)->SetShortArrayRegion(env, out, 0, (jsize)got, buf);
    free(buf);
    return (jint)got;
}

JNIEXPORT jint JNICALL FN(nGetPoints)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    const FamOps *ops = fam_ops(e->family);
    return e->priv && ops->get_points ? ops->get_points(e) : -1;
}

/* Passwords (Connection V3), see ios_v3.h. */
JNIEXPORT jbyteArray JNICALL FN(nV3Eeprom)(JNIEnv *env, jobject self, jlong h) {
    Eng *e = H(h);
    uint8_t ee[IOS_V3_EEPROM_MAX];
    if (e->family != FAM_V3 || !e->priv) return NULL;
    uint32_t n = ios_v3_eeprom_save(ee, sizeof ee);
    if (!n) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, (jsize)n);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, (jsize)n, (const jbyte *)ee);
    return out;
}

JNIEXPORT void JNICALL FN(nTypePassword)(JNIEnv *env, jobject self, jlong h, jstring digits) {
    Eng *e = H(h);
    const char *s = (*env)->GetStringUTFChars(env, digits, NULL);
    if (!s) return;
    pthread_mutex_lock(&e->req_lock);
    snprintf(e->req_password, sizeof e->req_password, "%s", s);
    pthread_mutex_unlock(&e->req_lock);
    (*env)->ReleaseStringUTFChars(env, digits, s);
}

JNIEXPORT jstring JNICALL FN(v3Password)(JNIEnv *env, jclass cls, jbyteArray eeprom, jint item) {
    uint8_t ee[IOS_V3_EEPROM_SIZE];
    char out[11];
    if ((*env)->GetArrayLength(env, eeprom) < (jsize)sizeof ee) return NULL;
    (*env)->GetByteArrayRegion(env, eeprom, 0, (jsize)sizeof ee, (jbyte *)ee);
    return ios_v3_password(ee, item, out) ? (*env)->NewStringUTF(env, out) : NULL;
}

/* Plug this Tama into a connection's port (LinkPort.kt), or unplug it (0). */
JNIEXPORT void JNICALL FN(nLinkAttach)(JNIEnv *env, jobject self, jlong h, jlong port) {
    Eng *e = H(h);
    LinkPort *p = (LinkPort *)(intptr_t)port;
    lp_retain(p);
    pthread_mutex_lock(&e->link_lock);
    LinkPort *old = e->port;
    e->port = p;
    e->link_in_len = 0;
    e->link_out_len = 0;
    e->link_on = p != NULL;
    e->link_plain = p && p->plain;
    if (p && p->swap) ls_attach(p->swap);
    pthread_mutex_unlock(&e->link_lock);
    lp_release(old);
}

/* The port of one connection (LinkPort.kt). window = how many frames one
 * side may run ahead, 0 bursts, -1 turns, -2 quick (link_port.h). */
#define PORT_FN(name) Java_com_fluorescente_tomomix_core_LinkPort_##name

JNIEXPORT jlong JNICALL PORT_FN(nNew)(JNIEnv *env, jclass cls, jint window) {
    return (jlong)(intptr_t)lp_new((int)window);
}

JNIEXPORT void JNICALL PORT_FN(nRelease)(JNIEnv *env, jclass cls, jlong port) {
    LinkPort *p = (LinkPort *)(intptr_t)port;
    lp_close(p); /* an engine waiting on it goes on at once */
    lp_release(p);
}

JNIEXPORT jlong JNICALL PORT_FN(nTransmitted)(JNIEnv *env, jclass cls, jlong port) {
    return (jlong)__atomic_load_n(&((LinkPort *)(intptr_t)port)->transmitted, __ATOMIC_RELAXED);
}

/* What the other side sent. Returns a reply to send back, or null. */
JNIEXPORT jbyteArray JNICALL PORT_FN(nReceive)(JNIEnv *env, jclass cls, jlong port, jbyteArray msg) {
    jsize n = (*env)->GetArrayLength(env, msg);
    uint8_t buf[LS_MAXMSG];
    if (n > (jsize)sizeof buf) n = sizeof buf;
    (*env)->GetByteArrayRegion(env, msg, 0, n, (jbyte *)buf);
    LpMsg reply;
    lp_receive((LinkPort *)(intptr_t)port, buf, n, &reply);
    if (!reply.n) return NULL;
    jbyteArray a = (*env)->NewByteArray(env, reply.n);
    (*env)->SetByteArrayRegion(env, a, 0, reply.n, (const jbyte *)reply.b);
    return a;
}

/* Import helpers: identify a firmware dump. */
JNIEXPORT jboolean JNICALL FN(nSmartValidateSave)(JNIEnv *env, jclass cls, jbyteArray rom, jbyteArray game, jbyteArray state) {
    jbyte *r = (*env)->GetByteArrayElements(env, rom, NULL);
    if (!r) return JNI_FALSE;
    jbyte *g = (*env)->GetByteArrayElements(env, game, NULL);
    jbyte *s = g && state ? (*env)->GetByteArrayElements(env, state, NULL) : NULL;
    ios_smart_use_copy(0);
    bool ok = g && (!state || s) && ios_smart_validate_save(
        (uint8_t *)r, (*env)->GetArrayLength(env, rom),
        (uint8_t *)g, (*env)->GetArrayLength(env, game),
        (uint8_t *)s, state ? (*env)->GetArrayLength(env, state) : 0);
    if (s) (*env)->ReleaseByteArrayElements(env, state, s, JNI_ABORT);
    if (g) (*env)->ReleaseByteArrayElements(env, game, g, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, rom, r, JNI_ABORT);
    return ok;
}

/* TamaSma Card dump: 1 = good, 0 = not one, -1 = damaged. */
JNIEXPORT jint JNICALL FN(nSmartCardCheck)(JNIEnv *env, jclass cls, jbyteArray card) {
    jbyte *c = (*env)->GetByteArrayElements(env, card, NULL);
    if (!c) return 0;
    ios_smart_use_copy(0);
    int r = ios_smart_card_check((uint8_t *)c, (uint32_t)(*env)->GetArrayLength(env, card));
    (*env)->ReleaseByteArrayElements(env, card, c, JNI_ABORT);
    return r;
}

JNIEXPORT jboolean JNICALL FN(nPixValidateSave)(JNIEnv *env, jclass cls, jbyteArray rom, jbyteArray game, jbyteArray state) {
    jbyte *r = (*env)->GetByteArrayElements(env, rom, NULL);
    if (!r) return JNI_FALSE;
    jbyte *g = (*env)->GetByteArrayElements(env, game, NULL);
    jbyte *s = g && state ? (*env)->GetByteArrayElements(env, state, NULL) : NULL;
    ios_pix_use_copy(0);
    bool ok = g && (!state || s) && ios_pix_validate_save(
        (uint8_t *)r, (*env)->GetArrayLength(env, rom),
        (uint8_t *)g, (*env)->GetArrayLength(env, game),
        (uint8_t *)s, state ? (*env)->GetArrayLength(env, state) : 0);
    if (s) (*env)->ReleaseByteArrayElements(env, state, s, JNI_ABORT);
    if (g) (*env)->ReleaseByteArrayElements(env, game, g, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, rom, r, JNI_ABORT);
    return ok;
}

JNIEXPORT jobjectArray JNICALL FN(nCtamaDevices)(JNIEnv *env, jclass cls) {
    int n = 0;
    while (device_at((size_t)n)) n++;
    jobjectArray a = (*env)->NewObjectArray(env, n, (*env)->FindClass(env, "java/lang/String"), NULL);
    for (int i = 0; i < n; i++) {
        const DeviceProfile *p = device_at((size_t)i);
        char buf[256];
        snprintf(buf, sizeof buf, "%s|%s|%u", p->name, p->title, p->rom_size);
        jstring js = (*env)->NewStringUTF(env, buf);
        (*env)->SetObjectArrayElement(env, a, i, js);
        (*env)->DeleteLocalRef(env, js);
    }
    return a;
}

JNIEXPORT jint JNICALL FN(nCtamaRomSize)(JNIEnv *env, jclass cls, jstring id) {
    const char *s = (*env)->GetStringUTFChars(env, id, NULL);
    const DeviceProfile *p = device_find(s);
    (*env)->ReleaseStringUTFChars(env, id, s);
    return p ? (jint)p->rom_size : 0;
}
