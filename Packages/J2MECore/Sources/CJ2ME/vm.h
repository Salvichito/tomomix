/* J2ME core: a small Java (CLDC 1.0 / MIDP 2.0) virtual machine in C.
 * Internal header shared by the VM's own files. The public API is j2me.h. */
#ifndef J2ME_VM_H
#define J2ME_VM_H

#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

typedef int32_t jint;
typedef int64_t jlong;
typedef uint32_t Ref;            /* object handle; 0 = null */

typedef struct Class Class;
typedef struct Method Method;
typedef struct Field Field;
typedef struct Thread Thread;
typedef struct VM VM;

/* ---- classes --------------------------------------------------------- */

enum { CP_UTF8 = 1, CP_INT = 3, CP_FLOAT = 4, CP_LONG = 5, CP_DOUBLE = 6, CP_CLASS = 7, CP_STRING = 8,
       CP_FIELD = 9, CP_METHOD = 10, CP_IMETHOD = 11, CP_NAT = 12 };

typedef struct {
    uint8_t tag;
    bool resolved;
    uint16_t a, b;               /* indices (class/name_and_type/...) */
    union { jint i; jlong l; const char *s; Class *cls; Field *f; Method *m; Ref str; } v;
} CpEntry;

typedef struct { uint16_t start, end, handler, type; } ExcEntry;

typedef void (*NativeFn)(Thread *t, jint *args, jint *ret);

struct Method {
    Class *cls;
    const char *name, *desc;
    uint16_t flags;
    uint16_t max_stack, max_locals;
    uint8_t *code;
    uint32_t code_len;
    ExcEntry *exc;
    int nexc;
    int arg_slots;               /* including `this` for instance methods */
    char ret;                    /* return type char: V I J L Z B C S [ */
    int vindex;                  /* vtable slot, -1 if none */
    NativeFn native;
};

struct Field {
    Class *cls;
    const char *name, *desc;
    uint16_t flags;
    int slot;                    /* instance: index in object data; static: in cls->statics */
    bool wide, ref;
};

struct Class {
    const char *name;
    Class *super;
    Class **ifaces;
    int nifaces;
    uint16_t flags;
    CpEntry *cp;
    int ncp;
    Field *fields;
    int nfields;
    Method *methods;
    int nmethods;
    Method **vtable;
    int nvtable;
    int nslots;                  /* instance data slots, super included */
    uint8_t *refmap;             /* per instance slot: 1 = reference */
    jint *statics;
    uint8_t *static_refmap;
    int nstatics;
    int init;                    /* 0 not, 1 running, 2 done */
    bool is_array;
    char elem;                   /* array element type char */
    Class *component;
    Ref class_obj;
    Class *next;                 /* registry chain */
};

#define ACC_STATIC 0x0008
#define ACC_NATIVE 0x0100
#define ACC_INTERFACE 0x0200
#define ACC_ABSTRACT 0x0400

/* ---- heap -------------------------------------------------------------- */

typedef struct {
    Class *cls;
    uint32_t len;                /* arrays: element count */
    uint8_t esize;               /* arrays: bytes per element (0 = object) */
    uint8_t mark;
    void *native;                /* native peer (image pixels...) */
    void (*free_native)(void *);
    jint data[];                 /* fields, or array elements (raw bytes) */
} Obj;

/* ---- threads ----------------------------------------------------------- */

typedef struct {
    Method *m;
    uint32_t pc;
    jint *locals;
    jint *sp;                    /* next free operand slot */
} Frame;

enum { TH_RUNNABLE, TH_SLEEPING, TH_DONE };

struct Thread {
    int id;
    Ref obj;                     /* java.lang.Thread */
    int state;
    int64_t wake_ms;
    jint *stack;
    size_t stack_slots;
    Frame *frames;
    int nframes, max_frames;
    Ref exception;               /* pending, while unwinding out of native/sync calls */
    bool yield;                  /* end this slice */
};

/* ---- the VM ------------------------------------------------------------ */

#define MAX_THREADS 16

struct VM {
    /* jar */
    uint8_t *jar; uint32_t jar_len;
    char *manifest;
    /* classes */
    Class *classes;
    /* heap */
    Obj **objs;
    uint32_t nobjs, cap_objs;
    uint32_t *free_list; uint32_t nfree;
    uint32_t allocs_since_gc;
    /* interned strings: (utf8 -> Ref) */
    struct { const char *s; Ref r; } *strings;
    int nstrings, cap_strings;
    /* threads */
    Thread *threads[MAX_THREADS];
    Thread *sys;                 /* runs paint/key callbacks and <clinit> */
    Thread *cur;
    /* time */
    int64_t now_ms;
    /* app */
    Ref midlet, display_current;
    bool repaint_pending, destroyed;
    int width, height;
    uint32_t *screen;            /* ARGB, width*height */
    uint32_t frame_seq;
    Ref graphics;                /* the screen Graphics object */
    char error[256];
    int vibrate_ms;
};

extern VM *vm;

/* vm.c */
Class *vm_class(const char *name);           /* load + link, NULL if missing */
Class *vm_array_class(const char *name);
void vm_init_class(Thread *t, Class *c);
Method *vm_find_method(Class *c, const char *name, const char *desc);
Field *vm_find_field(Class *c, const char *name);
Ref vm_new(Class *c);
Ref vm_new_array(char elem, const char *cls_name, uint32_t n);
Obj *vm_obj(Ref r);
void *vm_array_data(Ref r);
uint32_t vm_array_len(Ref r);
Ref vm_string(const uint16_t *chars, int n);
Ref vm_string_utf8(const char *s);
Ref vm_intern(const char *utf8);
int vm_string_chars(Ref s, uint16_t *out, int max);  /* returns length */
void vm_throw(Thread *t, const char *cls, const char *msg);
bool vm_invoke(Thread *t, Method *m, jint *args, jint *ret);  /* sync call; false if it threw */
Thread *vm_thread_new(Ref thread_obj);
Ref vm_class_object(Class *c);
jint vm_field_int(Ref o, const char *name);
void vm_set_field_int(Ref o, const char *name, jint v);
Ref vm_field_ref(Ref o, const char *name);
void vm_gc(void);
void vm_log(const char *fmt, ...);

/* natives.c / gfx.c / midi.c */
NativeFn natives_find(const char *cls, const char *name, const char *desc);
void gfx_mark_roots(void (*mark)(Ref));
const uint8_t *jar_entry(const char *name, uint32_t *len);  /* malloc'd copy, caller frees */

#endif
