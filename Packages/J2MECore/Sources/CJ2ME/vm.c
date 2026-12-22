/* Class loading, heap, strings and the bytecode interpreter. */
#include "vm.h"
#include "zipread.h"
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

VM *vm;

extern const uint8_t j2me_boot_zip[];
extern const uint32_t j2me_boot_zip_len;

void vm_log(const char *fmt, ...) {
    va_list ap; va_start(ap, fmt);
    vsnprintf(vm->error, sizeof vm->error, fmt, ap);
    va_end(ap);
#ifdef J2ME_DEBUG
    fprintf(stderr, "[j2me] %s\n", vm->error);
#endif
}

/* ======================================================================
 * Class files
 * ====================================================================== */

typedef struct { const uint8_t *p, *end; bool bad; } Rd;
static uint8_t r1(Rd *r) { if (r->p + 1 > r->end) { r->bad = true; return 0; } return *r->p++; }
static uint16_t r2(Rd *r) { if (r->p + 2 > r->end) { r->bad = true; return 0; } uint16_t v = r->p[0] << 8 | r->p[1]; r->p += 2; return v; }
static uint32_t r4(Rd *r) { if (r->p + 4 > r->end) { r->bad = true; return 0; } uint32_t v = (uint32_t)r->p[0] << 24 | r->p[1] << 16 | r->p[2] << 8 | r->p[3]; r->p += 4; return v; }

static const char *cp_utf8(Class *c, int i) { return (i > 0 && i < c->ncp && c->cp[i].tag == CP_UTF8) ? c->cp[i].v.s : ""; }
static const char *cp_class_name(Class *c, int i) { return (i > 0 && i < c->ncp) ? cp_utf8(c, c->cp[i].a) : ""; }

/* Modified UTF-8 -> plain C string (same bytes; enough for names). */
static char *dup_n(const uint8_t *s, int n) { char *r = malloc(n + 1); memcpy(r, s, n); r[n] = 0; return r; }

static int desc_arg_slots(const char *d, char *ret) {
    int n = 0; const char *p = d + 1;
    while (*p && *p != ')') {
        if (*p == 'J' || *p == 'D') { n += 2; p++; }
        else if (*p == 'L') { n++; while (*p && *p != ';') p++; p++; }
        else if (*p == '[') { while (*p == '[') p++; if (*p == 'L') { while (*p && *p != ';') p++; } p++; n++; }
        else { n++; p++; }
    }
    if (ret) *ret = p[0] == ')' ? p[1] : 'V';
    return n;
}

static Class *parse_class(const uint8_t *data, uint32_t len) {
    Rd r = {data, data + len, false};
    if (r4(&r) != 0xCAFEBABE) return NULL;
    r2(&r); r2(&r);
    Class *c = calloc(1, sizeof *c);
    c->ncp = r2(&r);
    c->cp = calloc(c->ncp, sizeof(CpEntry));
    for (int i = 1; i < c->ncp && !r.bad; i++) {
        CpEntry *e = &c->cp[i];
        e->tag = r1(&r);
        switch (e->tag) {
        case CP_UTF8: { int n = r2(&r); e->v.s = dup_n(r.p, n); r.p += n; break; }
        case CP_INT: case CP_FLOAT: e->v.i = (jint)r4(&r); break;
        case CP_LONG: case CP_DOUBLE: { uint64_t hi = r4(&r), lo = r4(&r); e->v.l = (jlong)(hi << 32 | lo); i++; break; }
        case CP_CLASS: case CP_STRING: e->a = r2(&r); break;
        case CP_FIELD: case CP_METHOD: case CP_IMETHOD: case CP_NAT: e->a = r2(&r); e->b = r2(&r); break;
        default: r.bad = true;
        }
    }
    c->flags = r2(&r);
    c->name = strdup(cp_class_name(c, r2(&r)));
    int sup = r2(&r);
    const char *super_name = sup ? cp_class_name(c, sup) : NULL;
    c->nifaces = r2(&r);
    c->ifaces = calloc(c->nifaces + 1, sizeof(Class *));
    uint16_t *iface_idx = calloc(c->nifaces + 1, 2);
    for (int i = 0; i < c->nifaces; i++) iface_idx[i] = r2(&r);
    c->nfields = r2(&r);
    c->fields = calloc(c->nfields + 1, sizeof(Field));
    uint16_t *const_val = calloc(c->nfields + 1, 2);
    for (int i = 0; i < c->nfields && !r.bad; i++) {
        Field *f = &c->fields[i];
        f->cls = c; f->flags = r2(&r); f->name = cp_utf8(c, r2(&r)); f->desc = cp_utf8(c, r2(&r));
        f->wide = f->desc[0] == 'J' || f->desc[0] == 'D';
        f->ref = f->desc[0] == 'L' || f->desc[0] == '[';
        int na = r2(&r);
        for (int a = 0; a < na; a++) {
            const char *an = cp_utf8(c, r2(&r)); uint32_t al = r4(&r);
            if (!strcmp(an, "ConstantValue") && al == 2) { const_val[i] = r2(&r); } else r.p += al;
        }
    }
    c->nmethods = r2(&r);
    c->methods = calloc(c->nmethods + 1, sizeof(Method));
    for (int i = 0; i < c->nmethods && !r.bad; i++) {
        Method *m = &c->methods[i];
        m->cls = c; m->flags = r2(&r); m->name = cp_utf8(c, r2(&r)); m->desc = cp_utf8(c, r2(&r));
        m->vindex = -1;
        m->arg_slots = desc_arg_slots(m->desc, &m->ret) + ((m->flags & ACC_STATIC) ? 0 : 1);
        int na = r2(&r);
        for (int a = 0; a < na; a++) {
            const char *an = cp_utf8(c, r2(&r)); uint32_t al = r4(&r);
            const uint8_t *next = r.p + al;
            if (!strcmp(an, "Code")) {
                m->max_stack = r2(&r); m->max_locals = r2(&r);
                m->code_len = r4(&r);
                m->code = malloc(m->code_len + 1); memcpy(m->code, r.p, m->code_len); r.p += m->code_len;
                m->nexc = r2(&r);
                m->exc = calloc(m->nexc + 1, sizeof(ExcEntry));
                for (int k = 0; k < m->nexc; k++) { m->exc[k].start = r2(&r); m->exc[k].end = r2(&r); m->exc[k].handler = r2(&r); m->exc[k].type = r2(&r); }
            }
            r.p = next;
        }
        if (m->max_locals < m->arg_slots) m->max_locals = m->arg_slots;
    }
    if (r.bad) { free(iface_idx); free(const_val); return NULL; }

    /* link: super, interfaces */
    if (super_name) {
        c->super = vm_class(super_name);
        if (!c->super) { vm_log("missing superclass %s of %s", super_name, c->name); return NULL; }
    }
    for (int i = 0; i < c->nifaces; i++) {
        c->ifaces[i] = vm_class(cp_class_name(c, iface_idx[i]));
        if (!c->ifaces[i]) { vm_log("missing interface for %s", c->name); return NULL; }
    }
    free(iface_idx);
    /* fields: instance slots after the super's, statics own */
    int slot = c->super ? c->super->nslots : 0, st = 0;
    for (int i = 0; i < c->nfields; i++) {
        Field *f = &c->fields[i];
        if (f->flags & ACC_STATIC) { f->slot = st; st += f->wide ? 2 : 1; }
        else { f->slot = slot; slot += f->wide ? 2 : 1; }
    }
    c->nslots = slot;
    c->refmap = calloc(slot + 1, 1);
    if (c->super) memcpy(c->refmap, c->super->refmap, c->super->nslots);
    c->nstatics = st;
    c->statics = calloc(st + 1, sizeof(jint));
    c->static_refmap = calloc(st + 1, 1);
    for (int i = 0; i < c->nfields; i++) {
        Field *f = &c->fields[i];
        if (f->flags & ACC_STATIC) {
            c->static_refmap[f->slot] = f->ref;
            int cv = const_val[i];
            if (cv) {
                CpEntry *e = &c->cp[cv];
                if (e->tag == CP_INT || e->tag == CP_FLOAT) c->statics[f->slot] = e->v.i;
                else if (e->tag == CP_LONG || e->tag == CP_DOUBLE) memcpy(&c->statics[f->slot], &e->v.l, 8);
                else if (e->tag == CP_STRING) c->statics[f->slot] = (jint)vm_intern(cp_utf8(c, e->a));
            }
        } else c->refmap[f->slot] = f->ref;
    }
    free(const_val);
    /* vtable */
    int cap = (c->super ? c->super->nvtable : 0) + c->nmethods + 1;
    c->vtable = calloc(cap, sizeof(Method *));
    if (c->super) { memcpy(c->vtable, c->super->vtable, c->super->nvtable * sizeof(Method *)); c->nvtable = c->super->nvtable; }
    for (int i = 0; i < c->nmethods; i++) {
        Method *m = &c->methods[i];
        if ((m->flags & ACC_STATIC) || m->name[0] == '<' || (m->flags & 0x0002 /* private */)) continue;
        int k;
        for (k = 0; k < c->nvtable; k++)
            if (!strcmp(c->vtable[k]->name, m->name) && !strcmp(c->vtable[k]->desc, m->desc)) break;
        m->vindex = k;
        c->vtable[k] = m;
        if (k == c->nvtable) c->nvtable++;
    }
    /* natives */
    for (int i = 0; i < c->nmethods; i++) {
        Method *m = &c->methods[i];
        if (m->flags & ACC_NATIVE) m->native = natives_find(c->name, m->name, m->desc);
    }
    return c;
}

static Class *find_loaded(const char *name) {
    for (Class *c = vm->classes; c; c = c->next) if (!strcmp(c->name, name)) return c;
    return NULL;
}

Class *vm_class(const char *name) {
    Class *c = find_loaded(name);
    if (c) return c;
    if (name[0] == '[') return vm_array_class(name);
    char path[512];
    snprintf(path, sizeof path, "%s.class", name);
    uint32_t len = 0;
    uint8_t *data = NULL;
    bool system = !strncmp(name, "java/", 5) || !strncmp(name, "javax/", 6);
    if (system) data = zip_read(j2me_boot_zip, j2me_boot_zip_len, path, &len);
    if (!data && !system) data = zip_read(vm->jar, vm->jar_len, path, &len);
    if (!data) { vm_log("class not found: %s", name); return NULL; }
    c = parse_class(data, len);
    free(data);
    if (!c) return NULL;
    c->next = vm->classes;
    vm->classes = c;
    return c;
}

Class *vm_array_class(const char *name) {
    Class *c = find_loaded(name);
    if (c) return c;
    c = calloc(1, sizeof *c);
    c->name = strdup(name);
    c->is_array = true;
    c->elem = name[1];
    c->super = vm_class("java/lang/Object");
    c->vtable = c->super->vtable; c->nvtable = c->super->nvtable;
    c->init = 2;
    if (name[1] == 'L') { char tmp[512]; size_t n = strlen(name) - 3; memcpy(tmp, name + 2, n); tmp[n] = 0; c->component = vm_class(tmp); }
    else if (name[1] == '[') c->component = vm_array_class(name + 1);
    c->next = vm->classes;
    vm->classes = c;
    return c;
}

Method *vm_find_method(Class *c, const char *name, const char *desc) {
    for (Class *k = c; k; k = k->super)
        for (int i = 0; i < k->nmethods; i++)
            if (!strcmp(k->methods[i].name, name) && !strcmp(k->methods[i].desc, desc)) return &k->methods[i];
    /* interfaces (abstract declarations) */
    for (Class *k = c; k; k = k->super)
        for (int j = 0; j < k->nifaces; j++) { Method *m = vm_find_method(k->ifaces[j], name, desc); if (m) return m; }
    return NULL;
}

Field *vm_find_field(Class *c, const char *name) {
    for (Class *k = c; k; k = k->super) {
        for (int i = 0; i < k->nfields; i++) if (!strcmp(k->fields[i].name, name)) return &k->fields[i];
        for (int j = 0; j < k->nifaces; j++) { Field *f = vm_find_field(k->ifaces[j], name); if (f) return f; }
    }
    return NULL;
}

static bool is_subclass(Class *s, Class *t) {
    if (s == t) return true;
    if (t->is_array) {
        if (!s->is_array) return false;
        if (s->elem != t->elem) return false;
        if (s->elem == 'L' || s->elem == '[') return s->component && t->component && is_subclass(s->component, t->component);
        return true;
    }
    if (s->is_array) return !strcmp(t->name, "java/lang/Object");
    for (Class *k = s; k; k = k->super) {
        if (k == t) return true;
        for (int i = 0; i < k->nifaces; i++) if (is_subclass(k->ifaces[i], t)) return true;
    }
    return false;
}

/* ======================================================================
 * Heap
 * ====================================================================== */

Obj *vm_obj(Ref r) { return (r && r < vm->nobjs) ? vm->objs[r] : NULL; }

static Ref alloc_obj(Class *c, size_t data_bytes) {
    Obj *o = calloc(1, sizeof(Obj) + data_bytes + 8);
    o->cls = c;
    Ref r;
    if (vm->nfree) r = vm->free_list[--vm->nfree];
    else {
        if (vm->nobjs == vm->cap_objs) {
            vm->cap_objs = vm->cap_objs ? vm->cap_objs * 2 : 4096;
            vm->objs = realloc(vm->objs, vm->cap_objs * sizeof(Obj *));
            vm->free_list = realloc(vm->free_list, vm->cap_objs * sizeof(uint32_t));
        }
        r = vm->nobjs++;
        if (r == 0) { vm->objs[0] = NULL; r = vm->nobjs++; }
    }
    vm->objs[r] = o;
    vm->allocs_since_gc++;
    return r;
}

Ref vm_new(Class *c) { return alloc_obj(c, (size_t)c->nslots * sizeof(jint)); }

static int esize_of(char e) {
    switch (e) { case 'B': case 'Z': return 1; case 'C': case 'S': return 2; case 'J': case 'D': return 8; default: return 4; }
}

Ref vm_new_array(char elem, const char *cls_name, uint32_t n) {
    char name[512];
    if (cls_name) snprintf(name, sizeof name, "%s", cls_name); else snprintf(name, sizeof name, "[%c", elem);
    Class *c = vm_array_class(name);
    int es = esize_of(elem);
    Ref r = alloc_obj(c, (size_t)n * es);
    Obj *o = vm->objs[r];
    o->len = n; o->esize = (uint8_t)es;
    return r;
}

void *vm_array_data(Ref r) { Obj *o = vm_obj(r); return o ? (void *)o->data : NULL; }
uint32_t vm_array_len(Ref r) { Obj *o = vm_obj(r); return o ? o->len : 0; }

/* ---- garbage collection (mark & sweep; thread stacks scanned conservatively) */

static Ref *mark_stack; static size_t mark_n, mark_cap;
static void mark(Ref r) {
    if (!r || r >= vm->nobjs || !vm->objs[r] || vm->objs[r]->mark) return;
    vm->objs[r]->mark = 1;
    if (mark_n == mark_cap) { mark_cap = mark_cap ? mark_cap * 2 : 1024; mark_stack = realloc(mark_stack, mark_cap * sizeof(Ref)); }
    mark_stack[mark_n++] = r;
}

static void mark_class(Class *c) {
    if (c->class_obj) mark(c->class_obj);
    for (int i = 0; i < c->nstatics; i++) if (c->static_refmap[i]) mark((Ref)c->statics[i]);
    for (int i = 1; i < c->ncp; i++) if (c->cp[i].tag == CP_STRING && c->cp[i].resolved) mark(c->cp[i].v.str);
}

static void mark_thread(Thread *t) {
    if (!t) return;
    mark(t->obj); mark(t->exception);
    if (!t->nframes) return;
    Frame *top = &t->frames[t->nframes - 1];
    for (jint *p = t->stack; p < top->sp; p++) mark((Ref)*p);
}

void vm_gc(void) {
    for (Class *c = vm->classes; c; c = c->next) mark_class(c);
    for (int i = 0; i < vm->nstrings; i++) mark(vm->strings[i].r);
    for (int i = 0; i < MAX_THREADS; i++) mark_thread(vm->threads[i]);
    mark_thread(vm->sys);
    mark(vm->midlet); mark(vm->display_current); mark(vm->graphics);
    gfx_mark_roots(mark);
    while (mark_n) {
        Obj *o = vm->objs[mark_stack[--mark_n]];
        Class *c = o->cls;
        if (c->is_array) {
            if (c->elem == 'L' || c->elem == '[') for (uint32_t i = 0; i < o->len; i++) mark((Ref)o->data[i]);
        } else {
            for (int i = 0; i < c->nslots; i++) if (c->refmap[i]) mark((Ref)o->data[i]);
        }
    }
    vm->nfree = 0;
    for (uint32_t r = 1; r < vm->nobjs; r++) {
        Obj *o = vm->objs[r];
        if (!o) { vm->free_list[vm->nfree++] = r; continue; }
        if (o->mark) { o->mark = 0; continue; }
        if (o->free_native) o->free_native(o->native);
        free(o);
        vm->objs[r] = NULL;
        vm->free_list[vm->nfree++] = r;
    }
    vm->allocs_since_gc = 0;
}

/* ======================================================================
 * Strings and fields
 * ====================================================================== */

static Field *string_value_field;

Ref vm_string(const uint16_t *chars, int n) {
    Class *sc = vm_class("java/lang/String");
    if (!string_value_field) string_value_field = vm_find_field(sc, "value");
    Ref arr = vm_new_array('C', NULL, n);
    memcpy(vm_array_data(arr), chars, n * 2);
    Ref s = vm_new(sc);
    vm_obj(s)->data[string_value_field->slot] = (jint)arr;
    return s;
}

/* (Modified) UTF-8 to a Java string. */
Ref vm_string_utf8(const char *s) {
    size_t n = strlen(s);
    uint16_t *buf = malloc((n + 1) * 2);
    int k = 0;
    const uint8_t *p = (const uint8_t *)s;
    while (*p) {
        uint8_t x = *p++;
        if (x < 0x80) buf[k++] = x;
        else if ((x & 0xE0) == 0xC0 && *p) { buf[k++] = (uint16_t)((x & 0x1F) << 6 | (*p++ & 0x3F)); }
        else if ((x & 0xF0) == 0xE0 && p[0] && p[1]) { buf[k++] = (uint16_t)((x & 0x0F) << 12 | (p[0] & 0x3F) << 6 | (p[1] & 0x3F)); p += 2; }
        else buf[k++] = '?';
    }
    Ref r = vm_string(buf, k);
    free(buf);
    return r;
}

Ref vm_intern(const char *utf8) {
    for (int i = 0; i < vm->nstrings; i++) if (!strcmp(vm->strings[i].s, utf8)) return vm->strings[i].r;
    if (vm->nstrings == vm->cap_strings) {
        vm->cap_strings = vm->cap_strings ? vm->cap_strings * 2 : 256;
        vm->strings = realloc(vm->strings, vm->cap_strings * sizeof(*vm->strings));
    }
    Ref r = vm_string_utf8(utf8);
    vm->strings[vm->nstrings].s = strdup(utf8);
    vm->strings[vm->nstrings].r = r;
    vm->nstrings++;
    return r;
}

int vm_string_chars(Ref s, uint16_t *out, int max) {
    Obj *o = vm_obj(s);
    if (!o) return 0;
    if (!string_value_field) string_value_field = vm_find_field(vm_class("java/lang/String"), "value");
    Obj *a = vm_obj((Ref)o->data[string_value_field->slot]);
    if (!a) return 0;
    int n = (int)a->len;
    if (out) memcpy(out, a->data, (n < max ? n : max) * 2);
    return n;
}

jint vm_field_int(Ref o, const char *name) {
    Obj *ob = vm_obj(o); if (!ob) return 0;
    Field *f = vm_find_field(ob->cls, name);
    return f ? ob->data[f->slot] : 0;
}
void vm_set_field_int(Ref o, const char *name, jint v) {
    Obj *ob = vm_obj(o); if (!ob) return;
    Field *f = vm_find_field(ob->cls, name);
    if (f) ob->data[f->slot] = v;
}
Ref vm_field_ref(Ref o, const char *name) { return (Ref)vm_field_int(o, name); }

Ref vm_class_object(Class *c) {
    if (!c->class_obj) {
        Ref r = vm_new(vm_class("java/lang/Class"));
        vm_obj(r)->native = c;
        c->class_obj = r;
    }
    return c->class_obj;
}

/* ======================================================================
 * Threads and the interpreter
 * ====================================================================== */

Thread *vm_thread_new(Ref obj) {
    Thread *t = calloc(1, sizeof *t);
    t->stack_slots = 64 * 1024;
    t->stack = calloc(t->stack_slots, sizeof(jint));
    t->max_frames = 512;
    t->frames = calloc(t->max_frames, sizeof(Frame));
    t->obj = obj;
    t->state = TH_RUNNABLE;
    return t;
}

void vm_throw(Thread *t, const char *cls, const char *msg) {
    Class *c = vm_class(cls);
    if (!c) c = vm_class("java/lang/RuntimeException");
    vm_init_class(t, c);
    Ref e = vm_new(c);
    if (msg) {
        Field *f = vm_find_field(c, "message");
        if (f) vm_obj(e)->data[f->slot] = (jint)vm_string_utf8(msg);
    }
    t->exception = e;
}

static bool push_frame(Thread *t, Method *m, jint *args_at) {
    if (t->nframes == t->max_frames) { vm_throw(t, "java/lang/StackOverflowError", NULL); return false; }
    jint *locals = args_at;
    if (locals + m->max_locals + m->max_stack + 8 >= t->stack + t->stack_slots) { vm_throw(t, "java/lang/StackOverflowError", NULL); return false; }
    for (int i = m->arg_slots; i < m->max_locals; i++) locals[i] = 0;
#ifdef J2ME_DEBUG
    static int trace = -1;
    if (trace < 0) trace = getenv("J2ME_TRACE") != NULL;
    if (trace) fprintf(stderr, "%*s> %s.%s%s [t%d]\n", t->nframes, "", m->cls->name, m->name, m->desc, t->id);
#endif
    Frame *f = &t->frames[t->nframes++];
    f->m = m; f->pc = 0; f->locals = locals; f->sp = locals + m->max_locals;
    return true;
}

static int run(Thread *t, int stop_depth, int budget);

void vm_init_class(Thread *t, Class *c) {
    if (c->init) return;
    c->init = 1;
    if (c->super) vm_init_class(t, c->super);
    Method *m = NULL;
    for (int i = 0; i < c->nmethods; i++) if (!strcmp(c->methods[i].name, "<clinit>")) m = &c->methods[i];
    if (m) {
        jint dummy[2];
        if (!vm_invoke(t, m, NULL, dummy)) vm_log("exception in <clinit> of %s", c->name);
    }
    c->init = 2;
}

/* Calls m to completion on t (paint, key events, static init, startApp).
 * No thread switch happens inside. */
bool vm_invoke(Thread *t, Method *m, jint *args, jint *ret) {
    if (m->native) {
        m->native(t, args, ret);
        if (t->exception) return false;
        return true;
    }
    if (!m->code) { vm_throw(t, "java/lang/AbstractMethodError", m->name); return false; }
    jint *base = t->nframes ? t->frames[t->nframes - 1].sp : t->stack;
    for (int i = 0; i < m->arg_slots; i++) base[i] = args[i];
    int depth = t->nframes;
    if (!push_frame(t, m, base)) return false;
    /* the caller's operand stack must not be trampled: bump its sp past the args */
    if (depth) t->frames[depth - 1].sp = base;
    int r = run(t, depth, -1);
    if (r < 0) return false;
    if (m->ret == 'J' || m->ret == 'D') { ret[0] = base[0]; ret[1] = base[1]; }
    else if (m->ret != 'V') ret[0] = base[0];
    return true;
}

static Class *resolve_class(Class *c, int idx) {
    CpEntry *e = &c->cp[idx];
    if (!e->resolved) { e->v.cls = vm_class(cp_utf8(c, e->a)); e->resolved = e->v.cls != NULL; }
    return e->v.cls;
}

static Field *resolve_field(Class *c, int idx) {
    CpEntry *e = &c->cp[idx];
    if (!e->resolved) {
        Class *k = resolve_class(c, e->a);
        CpEntry *nat = &c->cp[e->b];
        e->v.f = k ? vm_find_field(k, cp_utf8(c, nat->a)) : NULL;
        if (!e->v.f) vm_log("no field %s in %s", cp_utf8(c, nat->a), k ? k->name : "?");
        e->resolved = e->v.f != NULL;
    }
    return e->v.f;
}

static Method *resolve_method(Class *c, int idx) {
    CpEntry *e = &c->cp[idx];
    if (!e->resolved) {
        Class *k = resolve_class(c, e->a);
        CpEntry *nat = &c->cp[e->b];
        e->v.m = k ? vm_find_method(k, cp_utf8(c, nat->a), cp_utf8(c, nat->b)) : NULL;
        if (!e->v.m) vm_log("no method %s%s in %s", cp_utf8(c, nat->a), cp_utf8(c, nat->b), k ? k->name : "?");
        e->resolved = e->v.m != NULL;
    }
    return e->v.m;
}

static Method *virtual_target(Obj *o, Method *m) {
    Class *c = o->cls;
    if (m->vindex >= 0 && !(m->cls->flags & ACC_INTERFACE) && m->vindex < c->nvtable
        && c->vtable[m->vindex] && !strcmp(c->vtable[m->vindex]->name, m->name)
        && !strcmp(c->vtable[m->vindex]->desc, m->desc)) return c->vtable[m->vindex];
    for (int i = c->nvtable - 1; i >= 0; i--)
        if (!strcmp(c->vtable[i]->name, m->name) && !strcmp(c->vtable[i]->desc, m->desc)) return c->vtable[i];
    return m;
}

#define U1(o) (code[pc + (o)])
#define S1(o) ((int8_t)code[pc + (o)])
#define U2(o) ((uint16_t)(code[pc + (o)] << 8 | code[pc + (o) + 1]))
#define S2(o) ((int16_t)U2(o))
#define S4(o) ((int32_t)((uint32_t)code[pc + (o)] << 24 | code[pc + (o) + 1] << 16 | code[pc + (o) + 2] << 8 | code[pc + (o) + 3]))

#define PUSH(v) (*sp++ = (jint)(v))
#define POP() (*--sp)
#define PUSHL(v) do { jlong _v = (v); memcpy(sp, &_v, 8); sp += 2; } while (0)
#define POPL(x) do { sp -= 2; memcpy(&(x), sp, 8); } while (0)

#define THROW(cls) do { f->sp = sp; f->pc = pc; vm_throw(t, cls, NULL); goto handle_exception; } while (0)
#define NULLCHK(r) do { if (!(r) || !vm_obj(r)) THROW("java/lang/NullPointerException"); } while (0)

static int monitors[MAX_THREADS + 1];
uint64_t vm_steps;

/* Runs t until its frame count drops to stop_depth (returns 1), it blocks
 * or its slice ends (returns 0), or an exception escapes past stop_depth
 * (returns -1, t->exception set). budget < 0: no slicing (sync calls). */
static int run(Thread *t, int stop_depth, int budget) {
    Frame *f;
    Method *m;
    uint8_t *code;
    uint32_t pc;
    jint *sp, *lv;
    Class *cls;

reload:
    if (t->nframes <= stop_depth) return 1;
    f = &t->frames[t->nframes - 1];
    m = f->m; code = m->code; pc = f->pc; sp = f->sp; lv = f->locals; cls = m->cls;

    for (;;) {
        vm_steps++;
        if (budget >= 0 && --budget < 0) {
            int held = t->id >= 0 && t->id <= MAX_THREADS ? monitors[t->id] : 0;
            if (!held) { f->pc = pc; f->sp = sp; return 0; }
        }
        uint8_t op = code[pc];
        switch (op) {
        case 0x00: pc++; break;                                      /* nop */
        case 0x01: PUSH(0); pc++; break;                             /* aconst_null */
        case 0x02: case 0x03: case 0x04: case 0x05: case 0x06: case 0x07: case 0x08:
            PUSH(op - 0x03); pc++; break;                            /* iconst_m1..5 */
        case 0x09: case 0x0a: PUSHL((jlong)(op - 0x09)); pc++; break;/* lconst */
        case 0x0b: case 0x0c: case 0x0d: { float v = (float)(op - 0x0b); jint b; memcpy(&b, &v, 4); PUSH(b); pc++; break; }
        case 0x0e: case 0x0f: { double v = (double)(op - 0x0e); PUSHL(*(jlong *)&v); pc++; break; }
        case 0x10: PUSH(S1(1)); pc += 2; break;                      /* bipush */
        case 0x11: PUSH(S2(1)); pc += 3; break;                      /* sipush */
        case 0x12: case 0x13: {                                      /* ldc, ldc_w */
            int idx = op == 0x12 ? U1(1) : U2(1);
            CpEntry *e = &cls->cp[idx];
            if (e->tag == CP_STRING) { if (!e->resolved) { e->v.str = vm_intern(cp_utf8(cls, e->a)); e->resolved = true; } PUSH(e->v.str); }
            else if (e->tag == CP_CLASS) { Class *k = resolve_class(cls, idx); PUSH(k ? vm_class_object(k) : 0); }
            else PUSH(e->v.i);
            pc += op == 0x12 ? 2 : 3; break;
        }
        case 0x14: PUSHL(cls->cp[U2(1)].v.l); pc += 3; break;       /* ldc2_w */
        case 0x15: case 0x17: case 0x19: PUSH(lv[U1(1)]); pc += 2; break; /* iload fload aload */
        case 0x16: case 0x18: { jlong v; memcpy(&v, &lv[U1(1)], 8); PUSHL(v); pc += 2; break; }
        case 0x1a: case 0x1b: case 0x1c: case 0x1d: PUSH(lv[op - 0x1a]); pc++; break;
        case 0x1e: case 0x1f: case 0x20: case 0x21: { jlong v; memcpy(&v, &lv[op - 0x1e], 8); PUSHL(v); pc++; break; }
        case 0x22: case 0x23: case 0x24: case 0x25: PUSH(lv[op - 0x22]); pc++; break;
        case 0x26: case 0x27: case 0x28: case 0x29: { jlong v; memcpy(&v, &lv[op - 0x26], 8); PUSHL(v); pc++; break; }
        case 0x2a: case 0x2b: case 0x2c: case 0x2d: PUSH(lv[op - 0x2a]); pc++; break;
        case 0x2e: case 0x30: case 0x32: case 0x33: case 0x34: case 0x35: case 0x2f: case 0x31: { /* xaload */
            jint i = POP(); Ref a = (Ref)POP();
            NULLCHK(a);
            Obj *o = vm_obj(a);
            if (i < 0 || (uint32_t)i >= o->len) THROW("java/lang/ArrayIndexOutOfBoundsException");
            switch (op) {
            case 0x2e: case 0x30: case 0x32: PUSH(o->data[i]); break;
            case 0x33: PUSH(((int8_t *)o->data)[i]); break;
            case 0x34: PUSH(((uint16_t *)o->data)[i]); break;
            case 0x35: PUSH(((int16_t *)o->data)[i]); break;
            default: { jlong v; memcpy(&v, &o->data[2 * i], 8); PUSHL(v); break; } /* 4-byte aligned on 32-bit */
            }
            pc++; break;
        }
        case 0x36: case 0x38: case 0x3a: lv[U1(1)] = POP(); pc += 2; break;
        case 0x37: case 0x39: sp -= 2; memcpy(&lv[U1(1)], sp, 8); pc += 2; break;
        case 0x3b: case 0x3c: case 0x3d: case 0x3e: lv[op - 0x3b] = POP(); pc++; break;
        case 0x3f: case 0x40: case 0x41: case 0x42: sp -= 2; memcpy(&lv[op - 0x3f], sp, 8); pc++; break;
        case 0x43: case 0x44: case 0x45: case 0x46: lv[op - 0x43] = POP(); pc++; break;
        case 0x47: case 0x48: case 0x49: case 0x4a: sp -= 2; memcpy(&lv[op - 0x47], sp, 8); pc++; break;
        case 0x4b: case 0x4c: case 0x4d: case 0x4e: lv[op - 0x4b] = POP(); pc++; break;
        case 0x4f: case 0x51: case 0x53: case 0x54: case 0x55: case 0x56: case 0x50: case 0x52: { /* xastore */
            jlong lval = 0; jint v = 0;
            if (op == 0x50 || op == 0x52) POPL(lval); else v = POP();
            jint i = POP(); Ref a = (Ref)POP();
            NULLCHK(a);
            Obj *o = vm_obj(a);
            if (i < 0 || (uint32_t)i >= o->len) THROW("java/lang/ArrayIndexOutOfBoundsException");
            switch (op) {
            case 0x4f: case 0x51: case 0x53: o->data[i] = v; break;
            case 0x54: ((int8_t *)o->data)[i] = (int8_t)v; break;
            case 0x55: case 0x56: ((uint16_t *)o->data)[i] = (uint16_t)v; break;
            default: memcpy(&o->data[2 * i], &lval, 8); break;
            }
            pc++; break;
        }
        case 0x57: sp--; pc++; break;                                /* pop */
        case 0x58: sp -= 2; pc++; break;                             /* pop2 */
        case 0x59: sp[0] = sp[-1]; sp++; pc++; break;                /* dup */
        case 0x5a: { jint a = sp[-1], b = sp[-2]; sp[-2] = a; sp[-1] = b; sp[0] = a; sp++; pc++; break; } /* dup_x1 */
        case 0x5b: { jint a = sp[-1], b = sp[-2], c = sp[-3]; sp[-3] = a; sp[-2] = c; sp[-1] = b; sp[0] = a; sp++; pc++; break; }
        case 0x5c: sp[0] = sp[-2]; sp[1] = sp[-1]; sp += 2; pc++; break; /* dup2 */
        case 0x5d: { jint a = sp[-1], b = sp[-2], c = sp[-3]; sp[-3] = b; sp[-2] = a; sp[-1] = c; sp[0] = b; sp[1] = a; sp += 2; pc++; break; }
        case 0x5e: { jint a = sp[-1], b = sp[-2], c = sp[-3], d = sp[-4]; sp[-4] = b; sp[-3] = a; sp[-2] = d; sp[-1] = c; sp[0] = b; sp[1] = a; sp += 2; pc++; break; }
        case 0x5f: { jint a = sp[-1]; sp[-1] = sp[-2]; sp[-2] = a; pc++; break; } /* swap */
        case 0x60: { jint b = POP(), a = POP(); PUSH((jint)((uint32_t)a + (uint32_t)b)); pc++; break; }
        case 0x64: { jint b = POP(), a = POP(); PUSH((jint)((uint32_t)a - (uint32_t)b)); pc++; break; }
        case 0x68: { jint b = POP(), a = POP(); PUSH((jint)((uint32_t)a * (uint32_t)b)); pc++; break; }
        case 0x6c: case 0x70: {
            jint b = POP(), a = POP();
            if (!b) THROW("java/lang/ArithmeticException");
            if (a == INT32_MIN && b == -1) PUSH(op == 0x6c ? a : 0);
            else PUSH(op == 0x6c ? a / b : a % b);
            pc++; break;
        }
        case 0x61: case 0x65: case 0x69: case 0x6d: case 0x71: case 0x7f: case 0x81: case 0x83: {
            jlong b, a; POPL(b); POPL(a); jlong r = 0;
            switch (op) {
            case 0x61: r = (jlong)((uint64_t)a + (uint64_t)b); break;
            case 0x65: r = (jlong)((uint64_t)a - (uint64_t)b); break;
            case 0x69: r = (jlong)((uint64_t)a * (uint64_t)b); break;
            case 0x6d: if (!b) THROW("java/lang/ArithmeticException"); r = (a == INT64_MIN && b == -1) ? a : a / b; break;
            case 0x71: if (!b) THROW("java/lang/ArithmeticException"); r = (a == INT64_MIN && b == -1) ? 0 : a % b; break;
            case 0x7f: r = a & b; break;
            case 0x81: r = a | b; break;
            case 0x83: r = a ^ b; break;
            }
            PUSHL(r); pc++; break;
        }
        case 0x74: sp[-1] = (jint)(0u - (uint32_t)sp[-1]); pc++; break;   /* ineg */
        case 0x75: { jlong a; POPL(a); PUSHL((jlong)(0ull - (uint64_t)a)); pc++; break; }
        case 0x78: { jint b = POP(), a = POP(); PUSH((jint)((uint32_t)a << (b & 31))); pc++; break; }
        case 0x7a: { jint b = POP(), a = POP(); PUSH(a >> (b & 31)); pc++; break; }
        case 0x7c: { jint b = POP(), a = POP(); PUSH((jint)((uint32_t)a >> (b & 31))); pc++; break; }
        case 0x79: { jint b = POP(); jlong a; POPL(a); PUSHL((jlong)((uint64_t)a << (b & 63))); pc++; break; }
        case 0x7b: { jint b = POP(); jlong a; POPL(a); PUSHL(a >> (b & 63)); pc++; break; }
        case 0x7d: { jint b = POP(); jlong a; POPL(a); PUSHL((jlong)((uint64_t)a >> (b & 63))); pc++; break; }
        case 0x7e: { jint b = POP(), a = POP(); PUSH(a & b); pc++; break; }
        case 0x80: { jint b = POP(), a = POP(); PUSH(a | b); pc++; break; }
        case 0x82: { jint b = POP(), a = POP(); PUSH(a ^ b); pc++; break; }
        case 0x84: lv[U1(1)] = (jint)((uint32_t)lv[U1(1)] + (uint32_t)S1(2)); pc += 3; break; /* iinc */
        case 0x85: { jint a = POP(); PUSHL((jlong)a); pc++; break; } /* i2l */
        case 0x88: { jlong a; POPL(a); PUSH((jint)a); pc++; break; } /* l2i */
        case 0x91: sp[-1] = (int8_t)sp[-1]; pc++; break;
        case 0x92: sp[-1] = (uint16_t)sp[-1]; pc++; break;
        case 0x93: sp[-1] = (int16_t)sp[-1]; pc++; break;
        case 0x94: { jlong b, a; POPL(b); POPL(a); PUSH(a < b ? -1 : a > b ? 1 : 0); pc++; break; } /* lcmp */
        case 0x99: case 0x9a: case 0x9b: case 0x9c: case 0x9d: case 0x9e: {
            jint a = POP(); bool j = false;
            switch (op) { case 0x99: j = a == 0; break; case 0x9a: j = a != 0; break; case 0x9b: j = a < 0; break;
                          case 0x9c: j = a >= 0; break; case 0x9d: j = a > 0; break; case 0x9e: j = a <= 0; break; }
            pc = j ? pc + S2(1) : pc + 3; break;
        }
        case 0x9f: case 0xa0: case 0xa1: case 0xa2: case 0xa3: case 0xa4: case 0xa5: case 0xa6: {
            jint b = POP(), a = POP(); bool j = false;
            switch (op) { case 0x9f: case 0xa5: j = a == b; break; case 0xa0: case 0xa6: j = a != b; break;
                          case 0xa1: j = a < b; break; case 0xa2: j = a >= b; break; case 0xa3: j = a > b; break; case 0xa4: j = a <= b; break; }
            pc = j ? pc + S2(1) : pc + 3; break;
        }
        case 0xa7: pc += S2(1); break;                               /* goto */
        case 0xa8: PUSH(pc + 3); pc += S2(1); break;                 /* jsr */
        case 0xa9: pc = (uint32_t)lv[U1(1)]; break;                  /* ret */
        case 0xaa: {                                                 /* tableswitch */
            uint32_t base = pc, p = (pc + 4) & ~3u;
            jint def = (jint)((uint32_t)code[p] << 24 | code[p+1] << 16 | code[p+2] << 8 | code[p+3]);
            jint lo = (jint)((uint32_t)code[p+4] << 24 | code[p+5] << 16 | code[p+6] << 8 | code[p+7]);
            jint hi = (jint)((uint32_t)code[p+8] << 24 | code[p+9] << 16 | code[p+10] << 8 | code[p+11]);
            jint k = POP();
            if (k < lo || k > hi) pc = base + def;
            else { uint32_t q = p + 12 + (uint32_t)(k - lo) * 4; pc = base + (jint)((uint32_t)code[q] << 24 | code[q+1] << 16 | code[q+2] << 8 | code[q+3]); }
            break;
        }
        case 0xab: {                                                 /* lookupswitch */
            uint32_t base = pc, p = (pc + 4) & ~3u;
            jint def = (jint)((uint32_t)code[p] << 24 | code[p+1] << 16 | code[p+2] << 8 | code[p+3]);
            jint n = (jint)((uint32_t)code[p+4] << 24 | code[p+5] << 16 | code[p+6] << 8 | code[p+7]);
            jint k = POP(); uint32_t target = base + def;
            for (jint i = 0; i < n; i++) {
                uint32_t q = p + 8 + i * 8;
                jint key = (jint)((uint32_t)code[q] << 24 | code[q+1] << 16 | code[q+2] << 8 | code[q+3]);
                if (key == k) { target = base + (jint)((uint32_t)code[q+4] << 24 | code[q+5] << 16 | code[q+6] << 8 | code[q+7]); break; }
            }
            pc = target; break;
        }
        case 0xac: case 0xae: case 0xb0: case 0xad: case 0xaf: case 0xb1: { /* returns */
            jint v0 = 0, v1 = 0; int n = 0;
            if (op == 0xad || op == 0xaf) { sp -= 2; v0 = sp[0]; v1 = sp[1]; n = 2; }
            else if (op != 0xb1) { v0 = sp[-1]; n = 1; }
            if (m->flags & 0x0020 /* synchronized */) { if (monitors[t->id] > 0) monitors[t->id]--; }
            jint *dst = lv;
            t->nframes--;
            if (n >= 1) dst[0] = v0;
            if (n == 2) dst[1] = v1;
            if (t->nframes > stop_depth) t->frames[t->nframes - 1].sp = dst + n;
            else if (t->nframes > 0) t->frames[t->nframes - 1].sp = dst;   /* sync call: result left at dst */
            goto reload;
        }
        case 0xb2: case 0xb3: {                                      /* getstatic putstatic */
            Field *fl = resolve_field(cls, U2(1));
            if (!fl) THROW("java/lang/NoSuchFieldError");
            if (fl->cls->init == 0) { f->pc = pc; f->sp = sp; vm_init_class(t, fl->cls); if (t->exception) goto handle_exception; }
            jint *s = &fl->cls->statics[fl->slot];
            if (op == 0xb2) { PUSH(s[0]); if (fl->wide) PUSH(s[1]); }
            else { if (fl->wide) { s[1] = POP(); s[0] = POP(); } else s[0] = POP(); }
            pc += 3; break;
        }
        case 0xb4: {                                                 /* getfield */
            Field *fl = resolve_field(cls, U2(1));
            if (!fl) THROW("java/lang/NoSuchFieldError");
            Ref r = (Ref)POP(); NULLCHK(r);
            jint *d = &vm_obj(r)->data[fl->slot];
            PUSH(d[0]); if (fl->wide) PUSH(d[1]);
            pc += 3; break;
        }
        case 0xb5: {                                                 /* putfield */
            Field *fl = resolve_field(cls, U2(1));
            if (!fl) THROW("java/lang/NoSuchFieldError");
            jint v1 = 0, v0 = POP();
            if (fl->wide) { v1 = v0; v0 = POP(); }
            Ref r = (Ref)POP(); NULLCHK(r);
            jint *d = &vm_obj(r)->data[fl->slot];
            d[0] = v0; if (fl->wide) d[1] = v1;
            pc += 3; break;
        }
        case 0xb6: case 0xb7: case 0xb8: case 0xb9: {                /* invoke* */
            Method *tm = resolve_method(cls, U2(1));
            if (!tm) THROW("java/lang/NoSuchMethodError");
            int len = op == 0xb9 ? 5 : 3;
            jint *args = sp - tm->arg_slots;
            if (op == 0xb8) {
                if (tm->cls->init == 0) { f->pc = pc; f->sp = sp; vm_init_class(t, tm->cls); if (t->exception) goto handle_exception; }
            } else {
                Ref self = (Ref)args[0];
                NULLCHK(self);
                if (op != 0xb7) tm = virtual_target(vm_obj(self), tm);
            }
            if (tm->native) {
                jint ret[2] = {0, 0};
                f->pc = pc; f->sp = sp;   /* nested Java calls go above the args */
                tm->native(t, args, ret);
                if (t->exception) { goto handle_exception; }
                sp = args;
                if (tm->ret == 'J' || tm->ret == 'D') { PUSH(ret[0]); PUSH(ret[1]); }
                else if (tm->ret != 'V') PUSH(ret[0]);
                pc += len;
                if (t->state != TH_RUNNABLE || t->yield) { t->yield = false; f->pc = pc; f->sp = sp; return 0; }
                break;
            }
            if (!tm->code) THROW("java/lang/AbstractMethodError");
            if (tm->flags & 0x0020) monitors[t->id]++;
            f->pc = pc + len; f->sp = args;
            if (!push_frame(t, tm, args)) goto handle_exception;
            goto reload;
        }
        case 0xbb: {                                                 /* new */
            Class *k = resolve_class(cls, U2(1));
            if (!k) THROW("java/lang/NoClassDefFoundError");
            if (k->init == 0) { f->pc = pc; f->sp = sp; vm_init_class(t, k); if (t->exception) goto handle_exception; }
            PUSH(vm_new(k)); pc += 3; break;
        }
        case 0xbc: {                                                 /* newarray */
            jint n = POP();
            if (n < 0) THROW("java/lang/NegativeArraySizeException");
            static const char types[] = "????ZCFDBSIJ";
            PUSH(vm_new_array(types[U1(1)], NULL, (uint32_t)n)); pc += 2; break;
        }
        case 0xbd: {                                                 /* anewarray */
            jint n = POP();
            if (n < 0) THROW("java/lang/NegativeArraySizeException");
            const char *en = cp_utf8(cls, cls->cp[U2(1)].a);
            char name[512];
            if (en[0] == '[') snprintf(name, sizeof name, "[%s", en); else snprintf(name, sizeof name, "[L%s;", en);
            PUSH(vm_new_array(name[1], name, (uint32_t)n)); pc += 3; break;
        }
        case 0xbe: { Ref a = (Ref)POP(); NULLCHK(a); PUSH(vm_obj(a)->len); pc++; break; } /* arraylength */
        case 0xbf: {                                                 /* athrow */
            Ref e = (Ref)POP(); NULLCHK(e);
            f->pc = pc; f->sp = sp; t->exception = e;
            goto handle_exception;
        }
        case 0xc0: case 0xc1: {                                      /* checkcast instanceof */
            Ref r = (Ref)sp[-1];
            Class *k = resolve_class(cls, U2(1));
            bool ok = r && vm_obj(r) && k && is_subclass(vm_obj(r)->cls, k);
            if (op == 0xc1) sp[-1] = ok ? 1 : 0;
            else if (r && !ok) THROW("java/lang/ClassCastException");
            pc += 3; break;
        }
        case 0xc2: sp--; monitors[t->id]++; pc++; break;             /* monitorenter */
        case 0xc3: sp--; if (monitors[t->id] > 0) monitors[t->id]--; pc++; break;
        case 0xc4: {                                                 /* wide */
            uint8_t w = U1(1); uint16_t i = U2(2);
            switch (w) {
            case 0x15: case 0x17: case 0x19: PUSH(lv[i]); break;
            case 0x16: case 0x18: { jlong v; memcpy(&v, &lv[i], 8); PUSHL(v); break; }
            case 0x36: case 0x38: case 0x3a: lv[i] = POP(); break;
            case 0x37: case 0x39: sp -= 2; memcpy(&lv[i], sp, 8); break;
            case 0xa9: pc = (uint32_t)lv[i]; goto next_no_advance;
            case 0x84: lv[i] = (jint)((uint32_t)lv[i] + (uint32_t)S2(4)); pc += 6; goto next_no_advance;
            }
            pc += 4;
        next_no_advance:
            break;
        }
        case 0xc5: {                                                 /* multianewarray */
            const char *an = cp_utf8(cls, cls->cp[U2(1)].a);
            int dims = U1(3);
            jint counts[8];
            for (int i = dims - 1; i >= 0; i--) counts[i] = POP();
            /* build from the innermost out (2 dims covers real use) */
            if (dims == 1) PUSH(vm_new_array(an[1], an, (uint32_t)counts[0]));
            else {
                Ref outer = vm_new_array(an[1], an, (uint32_t)counts[0]);
                for (jint i = 0; i < counts[0]; i++) {
                    Ref inner = vm_new_array(an[2], an + 1, (uint32_t)counts[1]);
                    if (dims > 2) {
                        for (jint j = 0; j < counts[1]; j++)
                            ((jint *)vm_array_data(inner))[j] = (jint)vm_new_array(an[3], an + 2, (uint32_t)counts[2]);
                    }
                    ((jint *)vm_array_data(outer))[i] = (jint)inner;
                }
                PUSH(outer);
            }
            pc += 4; break;
        }
        case 0xc6: { Ref r = (Ref)POP(); pc = !r ? pc + S2(1) : pc + 3; break; }  /* ifnull */
        case 0xc7: { Ref r = (Ref)POP(); pc = r ? pc + S2(1) : pc + 3; break; }   /* ifnonnull */
        case 0xc8: pc += S4(1); break;                               /* goto_w */
        case 0xc9: PUSH(pc + 5); pc += S4(1); break;                 /* jsr_w */
        default:
            vm_log("unsupported opcode 0x%02x in %s.%s", op, cls->name, m->name);
            THROW("java/lang/VirtualMachineError");
        }
        continue;

    handle_exception: {
            Ref ex = t->exception;
            Class *ec = vm_obj(ex) ? vm_obj(ex)->cls : NULL;
#ifdef J2ME_DEBUG
            if (getenv("J2ME_TRACE")) fprintf(stderr, "!! %s at %s.%s pc=%u (%s)\n", ec ? ec->name : "?", t->frames[t->nframes-1].m->cls->name,
                t->frames[t->nframes-1].m->name, t->frames[t->nframes-1].pc, vm->error);
#endif
            while (t->nframes > stop_depth) {
                Frame *fr = &t->frames[t->nframes - 1];
                Method *mm = fr->m;
                uint32_t at = fr->pc;
                int handler = -1;
                for (int i = 0; i < mm->nexc; i++) {
                    ExcEntry *x = &mm->exc[i];
                    if (at >= x->start && at < x->end) {
                        if (!x->type) { handler = x->handler; break; }
                        Class *ck = resolve_class(mm->cls, x->type);
                        if (ck && ec && is_subclass(ec, ck)) { handler = x->handler; break; }
                    }
                }
                if (handler >= 0) {
                    fr->pc = handler;
                    fr->sp = fr->locals + mm->max_locals;
                    *fr->sp++ = (jint)ex;
                    t->exception = 0;
                    goto reload;
                }
                if (mm->flags & 0x0020) { if (monitors[t->id] > 0) monitors[t->id]--; }
                t->nframes--;
            }
            return -1;
        }
    }
}

/* Runs one thread for a slice. Returns -1 if it ended with an uncaught exception. */
int vm_run_slice(Thread *t, int budget) {
    int r = run(t, 0, budget);
    if (r == 1) t->state = TH_DONE;
    if (r < 0) {
        Obj *e = vm_obj(t->exception);
        vm_log("uncaught %s in thread %d", e ? e->cls->name : "?", t->id);
        t->state = TH_DONE;
        t->exception = 0;
    }
    return r;
}

/* Starts thread t at method m with args. */
bool vm_thread_start(Thread *t, Method *m, jint *args, int nargs) {
    for (int i = 0; i < nargs; i++) t->stack[i] = args[i];
    return push_frame(t, m, t->stack);
}
