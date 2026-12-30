/* Mixing Meets (the fan site, in the app's browser): the site's Web Bluetooth requests for the running Meets/On.
 * Android side of iOS T18EmulatorEngine.serviceWebBLE. The page's writes go to the emulated module (ios_t18_ble_*)
 * on the engine thread between frames (fam_t18.c calls web_ble_frame); its notifications go back. One page, so one
 * of these; of two toys connected on this phone, only the one on screen gets here (Eng.quiet). */
#include <jni.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>
#include "host.h"
#include "ios_t18.h"

#define FN(name) Java_com_fluorescente_tomomix_core_NativeEngine_##name
enum { EV_READY = 1, EV_WRITTEN, EV_FAILED, EV_NOTIFY, EV_LOST, EV_MODULE };
#define MAXREADY 16
#define WQ 64
#define EQ 512

static pthread_mutex_t L = PTHREAD_MUTEX_INITIALIZER;
static int req_connect;                         /* 1 on, -1 off, 0 nothing new */
static int ready_req[MAXREADY], n_ready_req;    /* asked for, not yet seen by the engine */
static int waiting[MAXREADY], n_waiting;        /* waiting for the toy's module (APP > VISIT) */
static struct { int id, n; uint8_t d[60]; } wq[WQ];
static unsigned wh, wt;
static struct { int type, id, n; uint8_t d[60]; } eq[EQ];
static unsigned eh, et;
static bool on, module_up;

/* lock held */
static void ev(int type, int id, const uint8_t *d, int n) {
    if (et - eh >= EQ) return;
    eq[et % EQ].type = type; eq[et % EQ].id = id; eq[et % EQ].n = n;
    if (n > 0) memcpy(eq[et % EQ].d, d, (size_t)n);
    et++;
}
static void fail_all(void) {
    for (int i = 0; i < n_waiting; i++) ev(EV_FAILED, waiting[i], NULL, 0);
    for (int i = 0; i < n_ready_req; i++) ev(EV_FAILED, ready_req[i], NULL, 0);
    for (; wh != wt; wh++) ev(EV_FAILED, wq[wh % WQ].id, NULL, 0);
    n_waiting = n_ready_req = 0;
}

/* engine thread, after each frame */
void web_ble_frame(void) {
    pthread_mutex_lock(&L);
    int c = req_connect; req_connect = 0;
    if (c == -1) {
        if (on) { on = false; ios_t18_ble_connect(false); }
        fail_all();
    } else if (c == 1 && !on) {
        if (ios_t18_mm_active()) fail_all();   /* a MyMeets marriage has the module */
        else { on = true; ios_t18_ble_connect(true); }
    }
    if (on) {
        bool up = ios_t18_ble_ready();
        if (up != module_up) { module_up = up; ev(EV_MODULE, up, NULL, 0); }   /* for the page's log */
        for (int i = 0; i < n_ready_req && n_waiting < MAXREADY; i++) waiting[n_waiting++] = ready_req[i];
        n_ready_req = 0;
        if (n_waiting && ios_t18_ble_ready()) {
            for (int i = 0; i < n_waiting; i++) ev(EV_READY, waiting[i], NULL, 0);
            n_waiting = 0;
        }
        uint8_t b[60];
        uint32_t n;
        while ((n = ios_t18_ble_take(b, sizeof b))) ev(EV_NOTIFY, 0, b, (int)n);
    } else if (wh != wt || n_ready_req) {
        fail_all();
    }
    pthread_mutex_unlock(&L);
}

/* engine thread: the page talks to the toy now (the frame then runs in halves, see web_ble_write_one) */
bool web_ble_on(void) { return on; }

/* engine thread, before each half frame: at most one of the page's writes (~8 ms apart), in order, as a phone paces
 * them (MyMeets: 20 bytes every 15 ms). Several at once can be too quick for the toy. One it can't take yet stays
 * first in line. */
void web_ble_write_one(void) {
    pthread_mutex_lock(&L);
    if (on && wh != wt && ios_t18_ble_write(wq[wh % WQ].d, (uint32_t)wq[wh % WQ].n)) { ev(EV_WRITTEN, wq[wh % WQ].id, NULL, 0); wh++; }
    pthread_mutex_unlock(&L);
}

JNIEXPORT void JNICALL FN(nWebReady)(JNIEnv *env, jclass cls, jint id) {
    pthread_mutex_lock(&L);
    req_connect = 1;
    if (n_ready_req < MAXREADY) ready_req[n_ready_req++] = id;
    pthread_mutex_unlock(&L);
}
JNIEXPORT jboolean JNICALL FN(nWebWrite)(JNIEnv *env, jclass cls, jint id, jbyteArray data) {
    jsize n = (*env)->GetArrayLength(env, data);
    if (n < 1 || n > 60) return JNI_FALSE;
    pthread_mutex_lock(&L);
    bool ok = wt - wh < WQ;
    if (ok) {
        wq[wt % WQ].id = id; wq[wt % WQ].n = n;
        (*env)->GetByteArrayRegion(env, data, 0, n, (jbyte *)wq[wt % WQ].d);
        wt++;
    }
    pthread_mutex_unlock(&L);
    return ok;
}
JNIEXPORT void JNICALL FN(nWebDisconnect)(JNIEnv *env, jclass cls) {
    pthread_mutex_lock(&L); req_connect = -1; pthread_mutex_unlock(&L);
}
/* the engine stopped (its thread is joined): the page has lost the toy */
JNIEXPORT void JNICALL FN(nWebStop)(JNIEnv *env, jobject self, jlong h) {
    if (eng_of(h)->quiet) return;
    pthread_mutex_lock(&L);
    if (on) { on = false; ios_t18_ble_connect(false); ev(EV_LOST, 0, NULL, 0); }
    req_connect = 0;
    fail_all();
    pthread_mutex_unlock(&L);
}
/* events since last time, packed: type, id (4 bytes, little-endian), length, data. null if none */
JNIEXPORT jbyteArray JNICALL FN(nWebPoll)(JNIEnv *env, jclass cls) {
    static uint8_t out[EQ * 66];
    int len = 0;
    pthread_mutex_lock(&L);
    for (; eh != et; eh++) {
        const int k = eh % EQ;
        out[len++] = (uint8_t)eq[k].type;
        for (int i = 0; i < 4; i++) out[len++] = (uint8_t)((uint32_t)eq[k].id >> (8 * i));
        out[len++] = (uint8_t)eq[k].n;
        memcpy(out + len, eq[k].d, (size_t)eq[k].n);
        len += eq[k].n;
    }
    pthread_mutex_unlock(&L);
    if (!len) return NULL;
    jbyteArray a = (*env)->NewByteArray(env, len);
    (*env)->SetByteArrayRegion(env, a, 0, len, (const jbyte *)out);
    return a;
}
