/* Native methods of the boot library: java.lang, java.util, MIDlet, Display,
 * Canvas, RecordStore. Graphics/Image/Font natives are in gfx.c, the MIDI
 * player's in midi.c. */
#include "vm.h"
#include "zipread.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

/* j2me.c */
int j2me_spawn(Ref thread_obj);
bool j2me_thread_alive(Ref thread_obj);
void j2me_paint_now(Thread *t);

static jlong get_long(jint *a) { jlong v; memcpy(&v, a, 8); return v; }
static void ret_long(jint *ret, jlong v) { memcpy(ret, &v, 8); }

/* ---- java.lang ---------------------------------------------------------- */

static void Object_getClass(Thread *t, jint *a, jint *r) { r[0] = (jint)vm_class_object(vm_obj((Ref)a[0])->cls); }
static void Object_hashCode(Thread *t, jint *a, jint *r) { r[0] = a[0] * 2654435761u; }
static void System_identityHashCode(Thread *t, jint *a, jint *r) { r[0] = a[0] * 2654435761u; }

static void Class_getName(Thread *t, jint *a, jint *r) {
    Class *c = vm_obj((Ref)a[0])->native;
    char buf[512]; snprintf(buf, sizeof buf, "%s", c ? c->name : "?");
    for (char *p = buf; *p; p++) if (*p == '/') *p = '.';
    r[0] = (jint)vm_string_utf8(buf);
}

static void Class_resourceBytes(Thread *t, jint *a, jint *r) {
    uint16_t name[256]; int n = vm_string_chars((Ref)a[0], name, 255);
    char path[256]; int k = 0;
    for (int i = 0; i < n && k < 255; i++) { if (i == 0 && name[0] == '/') continue; path[k++] = (char)name[i]; }
    path[k] = 0;
    uint32_t len = 0;
    uint8_t *d = zip_read(vm->jar, vm->jar_len, path, &len);
    if (!d) { r[0] = 0; return; }
    Ref arr = vm_new_array('B', NULL, len);
    memcpy(vm_array_data(arr), d, len);
    free(d);
    r[0] = (jint)arr;
}

static void String_intern(Thread *t, jint *a, jint *r) {
    uint16_t buf[1024]; int n = vm_string_chars((Ref)a[0], buf, 1024);
    char utf[3072]; int k = 0;
    for (int i = 0; i < n && i < 1024 && k < 3068; i++) {
        uint16_t c = buf[i];
        if (c && c < 0x80) utf[k++] = (char)c;
        else if (c < 0x800) { utf[k++] = (char)(0xC0 | c >> 6); utf[k++] = (char)(0x80 | (c & 0x3F)); }
        else { utf[k++] = (char)(0xE0 | c >> 12); utf[k++] = (char)(0x80 | ((c >> 6) & 0x3F)); utf[k++] = (char)(0x80 | (c & 0x3F)); }
    }
    utf[k] = 0;
    r[0] = (jint)vm_intern(utf);
}

static void System_currentTimeMillis(Thread *t, jint *a, jint *r) { ret_long(r, vm->now_ms); }

static void System_arraycopy(Thread *t, jint *a, jint *r) {
    Obj *s = vm_obj((Ref)a[0]), *d = vm_obj((Ref)a[2]);
    jint sp = a[1], dp = a[3], n = a[4];
    if (!s || !d) { vm_throw(t, "java/lang/NullPointerException", NULL); return; }
    if (!s->cls->is_array || !d->cls->is_array || s->esize != d->esize) { vm_throw(t, "java/lang/ArrayStoreException", NULL); return; }
    if (n < 0 || sp < 0 || dp < 0 || (uint32_t)(sp + n) > s->len || (uint32_t)(dp + n) > d->len) {
        vm_throw(t, "java/lang/ArrayIndexOutOfBoundsException", NULL); return;
    }
    memmove((uint8_t *)d->data + (size_t)dp * d->esize, (uint8_t *)s->data + (size_t)sp * s->esize, (size_t)n * s->esize);
}

static void Thread_start(Thread *t, jint *a, jint *r) { j2me_spawn((Ref)a[0]); }
static void Thread_isAlive(Thread *t, jint *a, jint *r) { r[0] = j2me_thread_alive((Ref)a[0]); }
static void Thread_currentThread(Thread *t, jint *a, jint *r) { r[0] = (jint)t->obj; }
static void Thread_sleep(Thread *t, jint *a, jint *r) {
    jlong ms = get_long(a);
    if (t == vm->sys) return;                 /* callbacks never block */
    t->state = TH_SLEEPING;
    t->wake_ms = vm->now_ms + (ms > 0 ? ms : 0);
}
static void Thread_yield(Thread *t, jint *a, jint *r) { t->yield = true; }
static void Throwable_trace(Thread *t, jint *a, jint *r) {
    uint16_t b[200]; int n = vm_string_chars((Ref)a[0], b, 200);
    char s[201]; for (int i = 0; i < n && i < 200; i++) s[i] = (char)b[i]; s[n < 200 ? n : 200] = 0;
    vm_log("printStackTrace: %s", s);
}

/* ---- java.util.Calendar --------------------------------------------------- */

static void Calendar_fields(Thread *t, jint *a, jint *r) {
    jlong ms = get_long(a);
    Ref out = (Ref)a[2];
    jint *f = vm_array_data(out);
    if (!f || vm_array_len(out) < 15) return;
    time_t s = (time_t)(ms / 1000);
    struct tm lt; localtime_r(&s, &lt);
    f[1] = lt.tm_year + 1900; f[2] = lt.tm_mon; f[5] = lt.tm_mday; f[7] = lt.tm_wday + 1;
    f[9] = lt.tm_hour >= 12; f[10] = lt.tm_hour % 12; f[11] = lt.tm_hour; f[12] = lt.tm_min;
    f[13] = lt.tm_sec; f[14] = (jint)(ms % 1000);
}

/* ---- MIDlet / Display / Canvas ------------------------------------------ */

static void MIDlet_getAppProperty(Thread *t, jint *a, jint *r) {
    r[0] = 0;
    if (!vm->manifest) return;
    uint16_t k16[128]; int n = vm_string_chars((Ref)a[1], k16, 127);
    char key[130]; for (int i = 0; i < n; i++) key[i] = (char)k16[i]; key[n] = ':'; key[n + 1] = 0;
    char *p = vm->manifest;
    while (p && *p) {
        if (!strncmp(p, key, n + 1)) {
            p += n + 1; while (*p == ' ') p++;
            char *e = p; while (*e && *e != '\r' && *e != '\n') e++;
            char val[512]; int l = (int)(e - p) < 511 ? (int)(e - p) : 511;
            memcpy(val, p, l); val[l] = 0;
            r[0] = (jint)vm_string_utf8(val);
            return;
        }
        p = strchr(p, '\n'); if (p) p++;
    }
}
static void MIDlet_notifyDestroyed(Thread *t, jint *a, jint *r) { vm->destroyed = true; }
static void Display_setCurrentNative(Thread *t, jint *a, jint *r) { vm->display_current = (Ref)a[0]; vm->repaint_pending = true; }
static void Display_vibrate(Thread *t, jint *a, jint *r) { vm->vibrate_ms = a[1]; r[0] = 1; }
static void Display_width(Thread *t, jint *a, jint *r) { r[0] = vm->width; }
static void Display_height(Thread *t, jint *a, jint *r) { r[0] = vm->height; }
static void Canvas_repaint(Thread *t, jint *a, jint *r) { if ((Ref)a[0] == vm->display_current) vm->repaint_pending = true; }
static void Canvas_serviceRepaints(Thread *t, jint *a, jint *r) {
    if (vm->repaint_pending && (Ref)a[0] == vm->display_current) j2me_paint_now(t);
}

/* ---- RecordStore (kept in memory; the app saves it with j2me_rms_save) --- */

typedef struct { int id; uint8_t *data; uint32_t len; } Rec;
typedef struct { char name[64]; Rec *recs; int n, cap, next_id; } Store;
static Store stores[16];
static int nstores;
bool rms_dirty;

static void str_to_c(Ref s, char *out, int max) {
    uint16_t b[64]; int n = vm_string_chars(s, b, 63);
    if (n > max - 1) n = max - 1;
    for (int i = 0; i < n; i++) out[i] = (char)b[i];
    out[n] = 0;
}

static void RS_open(Thread *t, jint *a, jint *r) {
    char name[64]; str_to_c((Ref)a[0], name, 64);
    for (int i = 0; i < nstores; i++) if (!strcmp(stores[i].name, name)) { r[0] = i; return; }
    if (!a[1] || nstores == 16) { r[0] = -1; return; }
    Store *s = &stores[nstores];
    memset(s, 0, sizeof *s);
    snprintf(s->name, sizeof s->name, "%s", name);
    s->next_id = 1;
    r[0] = nstores++;
    rms_dirty = true;
}
static Store *store_of(Ref rs) { int h = vm_field_int(rs, "handle"); return (h >= 0 && h < nstores) ? &stores[h] : NULL; }
static Rec *rec_of(Store *s, int id) { for (int i = 0; s && i < s->n; i++) if (s->recs[i].id == id) return &s->recs[i]; return NULL; }

static void RS_addRecord(Thread *t, jint *a, jint *r) {
    Store *s = store_of((Ref)a[0]);
    if (!s) { vm_throw(t, "javax/microedition/rms/RecordStoreNotOpenException", NULL); return; }
    if (s->n == s->cap) { s->cap = s->cap ? s->cap * 2 : 8; s->recs = realloc(s->recs, s->cap * sizeof(Rec)); }
    Rec *rc = &s->recs[s->n++];
    rc->id = s->next_id++;
    rc->len = (uint32_t)a[3];
    rc->data = malloc(rc->len + 1);
    if (a[1] && rc->len) memcpy(rc->data, (uint8_t *)vm_array_data((Ref)a[1]) + a[2], rc->len);
    r[0] = rc->id;
    rms_dirty = true;
}
static void RS_setRecord(Thread *t, jint *a, jint *r) {
    Rec *rc = rec_of(store_of((Ref)a[0]), a[1]);
    if (!rc) { vm_throw(t, "javax/microedition/rms/InvalidRecordIDException", NULL); return; }
    free(rc->data);
    rc->len = (uint32_t)a[4];
    rc->data = malloc(rc->len + 1);
    if (a[2] && rc->len) memcpy(rc->data, (uint8_t *)vm_array_data((Ref)a[2]) + a[3], rc->len);
    rms_dirty = true;
}
static void RS_getRecord(Thread *t, jint *a, jint *r) {
    Rec *rc = rec_of(store_of((Ref)a[0]), a[1]);
    if (!rc) { vm_throw(t, "javax/microedition/rms/InvalidRecordIDException", NULL); return; }
    Ref arr = vm_new_array('B', NULL, rc->len);
    memcpy(vm_array_data(arr), rc->data, rc->len);
    r[0] = (jint)arr;
}
static void RS_getNumRecords(Thread *t, jint *a, jint *r) { Store *s = store_of((Ref)a[0]); r[0] = s ? s->n : 0; }
static void RS_getNextRecordID(Thread *t, jint *a, jint *r) { Store *s = store_of((Ref)a[0]); r[0] = s ? s->next_id : 1; }
static void RS_deleteRecord(Thread *t, jint *a, jint *r) {
    Store *s = store_of((Ref)a[0]);
    for (int i = 0; s && i < s->n; i++) if (s->recs[i].id == a[1]) {
        free(s->recs[i].data); s->recs[i] = s->recs[--s->n]; rms_dirty = true; return;
    }
    vm_throw(t, "javax/microedition/rms/InvalidRecordIDException", NULL);
}
static void RS_deleteRecordStore(Thread *t, jint *a, jint *r) {
    char name[64]; str_to_c((Ref)a[0], name, 64);
    for (int i = 0; i < nstores; i++) if (!strcmp(stores[i].name, name)) {
        for (int k = 0; k < stores[i].n; k++) free(stores[i].recs[k].data);
        free(stores[i].recs); stores[i].recs = NULL; stores[i].n = 0; stores[i].next_id = 1;
        rms_dirty = true; return;
    }
    vm_throw(t, "javax/microedition/rms/RecordStoreNotFoundException", NULL);
}
static void RS_list(Thread *t, jint *a, jint *r) {
    if (!nstores) { r[0] = 0; return; }
    Ref arr = vm_new_array('L', "[Ljava/lang/String;", nstores);
    for (int i = 0; i < nstores; i++) ((jint *)vm_array_data(arr))[i] = (jint)vm_string_utf8(stores[i].name);
    r[0] = (jint)arr;
}

/* Serialised form: "RMS1", nstores, then per store: name(64), next_id, n,
 * then per record: id, len, bytes. */
uint32_t rms_save(uint8_t *out, uint32_t cap) {
    uint32_t need = 8;
    for (int i = 0; i < nstores; i++) { need += 72; for (int k = 0; k < stores[i].n; k++) need += 8 + stores[i].recs[k].len; }
    if (!out || cap < need) return need;
    uint8_t *p = out;
    memcpy(p, "RMS1", 4); p += 4;
    memcpy(p, &nstores, 4); p += 4;
    for (int i = 0; i < nstores; i++) {
        memcpy(p, stores[i].name, 64); p += 64;
        memcpy(p, &stores[i].next_id, 4); p += 4;
        memcpy(p, &stores[i].n, 4); p += 4;
        for (int k = 0; k < stores[i].n; k++) {
            memcpy(p, &stores[i].recs[k].id, 4); p += 4;
            memcpy(p, &stores[i].recs[k].len, 4); p += 4;
            memcpy(p, stores[i].recs[k].data, stores[i].recs[k].len); p += stores[i].recs[k].len;
        }
    }
    return need;
}

bool rms_load(const uint8_t *d, uint32_t len) {
    if (len < 8 || memcmp(d, "RMS1", 4)) return false;
    const uint8_t *p = d + 4, *end = d + len;
    int n; memcpy(&n, p, 4); p += 4;
    if (n < 0 || n > 16) return false;
    nstores = 0;
    for (int i = 0; i < n; i++) {
        if (p + 72 > end) return false;
        Store *s = &stores[nstores++];
        memset(s, 0, sizeof *s);
        memcpy(s->name, p, 64); s->name[63] = 0; p += 64;
        memcpy(&s->next_id, p, 4); p += 4;
        int nr; memcpy(&nr, p, 4); p += 4;
        for (int k = 0; k < nr; k++) {
            if (p + 8 > end) return false;
            Rec rc; memcpy(&rc.id, p, 4); memcpy(&rc.len, p + 4, 4); p += 8;
            if (p + rc.len > end) return false;
            rc.data = malloc(rc.len + 1); memcpy(rc.data, p, rc.len); p += rc.len;
            if (s->n == s->cap) { s->cap = s->cap ? s->cap * 2 : 8; s->recs = realloc(s->recs, s->cap * sizeof(Rec)); }
            s->recs[s->n++] = rc;
        }
    }
    rms_dirty = false;
    return true;
}

void rms_reset(void) {
    for (int i = 0; i < nstores; i++) { for (int k = 0; k < stores[i].n; k++) free(stores[i].recs[k].data); free(stores[i].recs); }
    nstores = 0;
    rms_dirty = false;
}

/* ---- registry ----------------------------------------------------------- */

typedef struct { const char *cls, *name, *desc; NativeFn fn; } Native;

#define N(c, n, d, f) {c, n, d, f}
extern const Native gfx_natives[], midi_natives[];

static const Native natives[] = {
    N("java/lang/Object", "getClass", "()Ljava/lang/Class;", Object_getClass),
    N("java/lang/Object", "hashCode", "()I", Object_hashCode),
    N("java/lang/Class", "getName", "()Ljava/lang/String;", Class_getName),
    N("java/lang/Class", "resourceBytes", "(Ljava/lang/String;)[B", Class_resourceBytes),
    N("java/lang/String", "intern", "()Ljava/lang/String;", String_intern),
    N("java/lang/System", "currentTimeMillis", "()J", System_currentTimeMillis),
    N("java/lang/System", "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V", System_arraycopy),
    N("java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I", System_identityHashCode),
    N("java/lang/Thread", "start", "()V", Thread_start),
    N("java/lang/Thread", "isAlive", "()Z", Thread_isAlive),
    N("java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", Thread_currentThread),
    N("java/lang/Thread", "sleep", "(J)V", Thread_sleep),
    N("java/lang/Thread", "yield", "()V", Thread_yield),
    N("java/lang/Throwable", "trace", "(Ljava/lang/String;)V", Throwable_trace),
    N("java/util/Calendar", "fields", "(J[I)V", Calendar_fields),
    N("javax/microedition/midlet/MIDlet", "getAppProperty", "(Ljava/lang/String;)Ljava/lang/String;", MIDlet_getAppProperty),
    N("javax/microedition/midlet/MIDlet", "notifyDestroyed", "()V", MIDlet_notifyDestroyed),
    N("javax/microedition/lcdui/Display", "setCurrentNative", "(Ljavax/microedition/lcdui/Displayable;)V", Display_setCurrentNative),
    N("javax/microedition/lcdui/Display", "vibrate", "(I)Z", Display_vibrate),
    N("javax/microedition/lcdui/Display", "width", "()I", Display_width),
    N("javax/microedition/lcdui/Display", "height", "()I", Display_height),
    N("javax/microedition/lcdui/Canvas", "repaint", "()V", Canvas_repaint),
    N("javax/microedition/lcdui/Canvas", "serviceRepaints", "()V", Canvas_serviceRepaints),
    N("javax/microedition/rms/RecordStore", "open", "(Ljava/lang/String;Z)I", RS_open),
    N("javax/microedition/rms/RecordStore", "addRecord", "([BII)I", RS_addRecord),
    N("javax/microedition/rms/RecordStore", "setRecord", "(I[BII)V", RS_setRecord),
    N("javax/microedition/rms/RecordStore", "getRecord", "(I)[B", RS_getRecord),
    N("javax/microedition/rms/RecordStore", "getNumRecords", "()I", RS_getNumRecords),
    N("javax/microedition/rms/RecordStore", "getNextRecordID", "()I", RS_getNextRecordID),
    N("javax/microedition/rms/RecordStore", "deleteRecord", "(I)V", RS_deleteRecord),
    N("javax/microedition/rms/RecordStore", "deleteRecordStore", "(Ljava/lang/String;)V", RS_deleteRecordStore),
    N("javax/microedition/rms/RecordStore", "listRecordStores", "()[Ljava/lang/String;", RS_list),
    {0},
};

static NativeFn lookup(const Native *t, const char *cls, const char *name, const char *desc) {
    for (; t->cls; t++)
        if (!strcmp(t->cls, cls) && !strcmp(t->name, name) && !strcmp(t->desc, desc)) return t->fn;
    return NULL;
}

NativeFn natives_find(const char *cls, const char *name, const char *desc) {
    NativeFn f = lookup(natives, cls, name, desc);
    if (!f) f = lookup(gfx_natives, cls, name, desc);
    if (!f) f = lookup(midi_natives, cls, name, desc);
    if (!f) vm_log("no native for %s.%s%s", cls, name, desc);
    return f;
}
