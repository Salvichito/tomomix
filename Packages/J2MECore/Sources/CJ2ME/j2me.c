/* Public API: start-up, the green-thread scheduler, painting, keys. */
#include "j2me.h"
#include "vm.h"
#include "zipread.h"
#include <stdlib.h>
#include <string.h>

int vm_run_slice(Thread *t, int budget);
bool vm_thread_start(Thread *t, Method *m, jint *args, int nargs);
uint32_t rms_save(uint8_t *out, uint32_t cap);
bool rms_load(const uint8_t *d, uint32_t len);
void rms_reset(void);
extern bool rms_dirty;
uint32_t j2me_midi_render(int16_t *out, uint32_t n);
bool j2me_midi_busy(void);
void j2me_midi_config(int rate, int speed);
void j2me_midi_reset(void);

static struct { int code; bool down; } keys[64];
static int nkeys;
extern uint64_t vm_steps;

static Ref new_thread_object(void) {
    Class *tc = vm_class("java/lang/Thread");
    return vm_new(tc);
}

int j2me_spawn(Ref obj) {
    for (int i = 0; i < MAX_THREADS; i++) {
        if (vm->threads[i] && vm->threads[i]->state != TH_DONE) continue;
        if (vm->threads[i]) { free(vm->threads[i]->stack); free(vm->threads[i]->frames); free(vm->threads[i]); }
        Thread *t = vm_thread_new(obj);
        t->id = i;
        Method *run = vm_find_method(vm_obj(obj)->cls, "run", "()V");
        jint args[1] = {(jint)obj};
        if (!run || !vm_thread_start(t, run, args, 1)) { free(t); return -1; }
        vm->threads[i] = t;
        vm_set_field_int(obj, "handle", i + 1);
        return i;
    }
    vm_log("too many threads");
    return -1;
}

bool j2me_thread_alive(Ref obj) {
    int h = vm_field_int(obj, "handle") - 1;
    if (h < 0 || h >= MAX_THREADS || !vm->threads[h] || vm->threads[h]->obj != obj) return false;
    return vm->threads[h]->state != TH_DONE;
}

static Method *virt(Ref obj, const char *name, const char *desc) {
    Obj *o = vm_obj(obj);
    return o ? vm_find_method(o->cls, name, desc) : NULL;
}

void j2me_paint_now(Thread *t) {
    Ref canvas = vm->display_current;
    vm->repaint_pending = false;
    if (!canvas) return;
    Method *paint = virt(canvas, "paint", "(Ljavax/microedition/lcdui/Graphics;)V");
    if (!paint || !paint->code) return;
    Class *gc = vm_class("javax/microedition/lcdui/Graphics");
    if (!vm->graphics) {
        vm_init_class(t, gc);
        vm->graphics = vm_new(gc);
    }
    /* A fresh state for every paint, as on a phone. */
    Method *init = vm_find_method(gc, "<init>", "()V");
    jint a[2] = {(jint)vm->graphics}, r[2];
    vm_invoke(t, init, a, r);
    jint args[2] = {(jint)canvas, (jint)vm->graphics};
    if (!vm_invoke(t, paint, args, r)) { Obj *e = vm_obj(t->exception); vm_log("exception in paint: %s", e ? e->cls->name : "?"); t->exception = 0; }
}

static void call_void(Ref obj, const char *name, const char *desc, jint arg, bool has_arg) {
    Method *m = virt(obj, name, desc);
    if (!m) return;
    jint args[2] = {(jint)obj, arg}, r[2];
    (void)has_arg;
    if (!vm_invoke(vm->sys, m, args, r)) {
        Obj *e = vm_obj(vm->sys->exception);
        vm_log("exception in %s: %s", name, e ? e->cls->name : "?");
        vm->sys->exception = 0;
    }
}

bool j2me_start(const uint8_t *jar, uint32_t len, int width, int height, const uint8_t *save, uint32_t save_len, int64_t now_ms) {
    j2me_stop();
    vm = calloc(1, sizeof(VM));
    vm->jar = malloc(len); memcpy(vm->jar, jar, len); vm->jar_len = len;
    vm->width = width; vm->height = height;
    vm->screen = calloc((size_t)width * height, sizeof(uint32_t));
    vm->now_ms = now_ms;
    uint32_t ml = 0;
    uint8_t *mf = zip_read(vm->jar, vm->jar_len, "META-INF/MANIFEST.MF", &ml);
    if (!mf) { vm_log("not a MIDlet: no manifest"); return false; }
    vm->manifest = calloc(ml + 1, 1); memcpy(vm->manifest, mf, ml); free(mf);
    rms_reset();
    if (save && save_len) rms_load(save, save_len);
    j2me_midi_reset();

    /* MIDlet-1: Name, Icon, Class */
    char *p = strstr(vm->manifest, "MIDlet-1:");
    if (!p) { vm_log("no MIDlet-1 in manifest"); return false; }
    char *e = p; while (*e && *e != '\n' && *e != '\r') e++;
    char line[256]; int l = (int)(e - p) < 255 ? (int)(e - p) : 255; memcpy(line, p, l); line[l] = 0;
    char *c2 = strrchr(line, ',');
    if (!c2) { vm_log("bad MIDlet-1"); return false; }
    c2++; while (*c2 == ' ') c2++;
    char cls[256]; int k = 0;
    for (; *c2 && *c2 != ' ' && k < 255; c2++) cls[k++] = *c2 == '.' ? '/' : *c2;
    cls[k] = 0;

    vm->sys = vm_thread_new(0);
    vm->sys->id = MAX_THREADS;
    vm->sys->obj = new_thread_object();
    Class *mc = vm_class(cls);
    if (!mc) return false;
    vm_init_class(vm->sys, mc);
    vm->midlet = vm_new(mc);
    Method *ctor = vm_find_method(mc, "<init>", "()V");
    jint a[1] = {(jint)vm->midlet}, r[2];
    if (!ctor || !vm_invoke(vm->sys, ctor, a, r)) { vm_log("MIDlet constructor failed (%s)", vm->error); return false; }
    call_void(vm->midlet, "startApp", "()V", 0, false);
    return true;
}

void j2me_stop(void) {
    if (!vm) return;
    /* The OS reclaims the rest on process exit; free the big pieces. */
    for (uint32_t i = 1; i < vm->nobjs; i++) {
        Obj *o = vm->objs[i];
        if (o) { if (o->free_native) o->free_native(o->native); free(o); }
    }
    free(vm->objs); free(vm->free_list); free(vm->screen); free(vm->jar); free(vm->manifest);
    for (int i = 0; i < MAX_THREADS; i++) if (vm->threads[i]) { free(vm->threads[i]->stack); free(vm->threads[i]->frames); free(vm->threads[i]); }
    if (vm->sys) { free(vm->sys->stack); free(vm->sys->frames); free(vm->sys); }
    free(vm);
    vm = NULL;
    j2me_midi_reset();
}

bool j2me_running(void) { return vm != NULL; }

void j2me_run(int64_t now_ms) {
    if (!vm) return;
    if (now_ms > vm->now_ms) vm->now_ms = now_ms;
    for (int i = 0; i < nkeys; i++) {
        if (vm->display_current)
            call_void(vm->display_current, keys[i].down ? "keyPressed" : "keyReleased", "(I)V", keys[i].code, true);
    }
    nkeys = 0;
    uint64_t start = vm_steps;
    const int slice = 20000;
    bool yielded[MAX_THREADS] = {0};
    for (int round = 0; round < 400 && vm_steps - start < 4000000; round++) {
        bool ran = false;
        for (int i = 0; i < MAX_THREADS; i++) {
            Thread *t = vm->threads[i];
            if (!t || t->state == TH_DONE || yielded[i]) continue;
            if (t->state == TH_SLEEPING) {
                if (vm->now_ms < t->wake_ms) continue;
                t->state = TH_RUNNABLE;
            }
            vm->cur = t;
            uint64_t before = vm_steps;
            vm_run_slice(t, slice);
            /* A thread that gave up its turn (yield) waits for the next frame. */
            if (vm_steps - before < (uint64_t)slice && t->state == TH_RUNNABLE) yielded[i] = true;
            ran = true;
        }
        if (!ran) break;
    }
    if (vm->repaint_pending) j2me_paint_now(vm->sys);
    if (vm->allocs_since_gc > 20000) vm_gc();
}

int64_t j2me_now(void) { return vm ? vm->now_ms : 0; }

void j2me_key(int code, bool down) {
    if (nkeys < 64) { keys[nkeys].code = code; keys[nkeys].down = down; nkeys++; }
}

uint32_t j2me_frame(uint32_t *out) {
    if (!vm) return 0;
    if (out) memcpy(out, vm->screen, sizeof(uint32_t) * vm->width * vm->height);
    return vm->frame_seq;
}
int j2me_width(void) { return vm ? vm->width : 0; }
int j2me_height(void) { return vm ? vm->height : 0; }

uint32_t j2me_save(uint8_t *out, uint32_t cap) { return rms_save(out, cap); }
bool j2me_save_dirty(bool clear) { bool d = rms_dirty; if (clear) rms_dirty = false; return d; }

void j2me_sound_config(int sample_rate, int speed) { j2me_midi_config(sample_rate, speed); }
uint32_t j2me_sound_pull(int16_t *out, uint32_t n) { return j2me_midi_render(out, n); }
bool j2me_sound_busy(void) { return j2me_midi_busy(); }

int j2me_take_vibrate(void) { if (!vm) return 0; int v = vm->vibrate_ms; vm->vibrate_ms = 0; return v; }
bool j2me_exited(void) { return vm && vm->destroyed; }
void j2me_pause(void) { if (vm) call_void(vm->midlet, "pauseApp", "()V", 0, false); }
/* destroyApp(true): the game's "closing now" hook, where games write their
 * save. Call it before j2me_save() when stopping. */
void j2me_destroy(void) { if (vm && !vm->destroyed) call_void(vm->midlet, "destroyApp", "(Z)V", 1, true); }
void j2me_resume(void) { if (vm) call_void(vm->midlet, "startApp", "()V", 0, false); }
const char *j2me_error(void) { return vm ? vm->error : "not started"; }
uint64_t j2me_instructions(void) { return vm_steps; }

int j2me_manifest_value(const uint8_t *jar, uint32_t len, const char *key, char *out, int cap) {
    uint32_t ml = 0;
    uint8_t *mf = zip_read(jar, len, "META-INF/MANIFEST.MF", &ml);
    if (!mf) return -1;
    size_t kl = strlen(key);
    int found = -1;
    for (uint32_t i = 0; i + kl + 1 < ml; i++) {
        if ((i == 0 || mf[i - 1] == '\n') && !memcmp(mf + i, key, kl) && mf[i + kl] == ':') {
            uint32_t p = i + (uint32_t)kl + 1;
            while (p < ml && mf[p] == ' ') p++;
            int n = 0;
            while (p < ml && mf[p] != '\r' && mf[p] != '\n' && n < cap - 1) out[n++] = (char)mf[p++];
            out[n] = 0;
            found = n;
            break;
        }
    }
    free(mf);
    return found;
}
