/* The MIDI player behind javax.microedition.media: a Standard MIDI File
 * sequencer feeding a small square-wave synth (a phone-speaker sound), mixed
 * to 16-bit mono for the app to pull, like the other cores' PCM. */
#include "vm.h"
#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

enum { EV_OFF, EV_ON, EV_TEMPO, EV_PROG };
typedef struct { uint32_t tick; uint8_t type, ch, note, vel; uint32_t tempo; } Ev;
typedef struct {
    bool used, playing;
    Ev *ev; int n; int division;
    int idx; double tick; uint32_t tempo; int loops;   /* loops < 0: forever */
    uint8_t program[16];
} Tune;

#define MAX_TUNES 48
#define VOICES 16
typedef struct { bool on; int tune, ch, note; double phase, inc; float amp, env; bool releasing, drum; uint32_t noise; } Voice;

static Tune tunes[MAX_TUNES];
static Voice voices[VOICES];
static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static int rate = 44100;
static int speed = 1;

static uint32_t vlq(const uint8_t **p, const uint8_t *end) {
    uint32_t v = 0;
    while (*p < end) { uint8_t b = *(*p)++; v = v << 7 | (b & 0x7F); if (!(b & 0x80)) break; }
    return v;
}

static int ev_cmp(const void *a, const void *b) {
    const Ev *x = a, *y = b;
    if (x->tick != y->tick) return x->tick < y->tick ? -1 : 1;
    return (int)x->type - (int)y->type;   /* offs before ons, tempo first-ish */
}

static bool parse(Tune *t, const uint8_t *d, uint32_t len) {
    if (len < 14 || memcmp(d, "MThd", 4)) return false;
    int ntracks = d[10] << 8 | d[11];
    t->division = d[12] << 8 | d[13];
    if (t->division & 0x8000) t->division = 480;   /* SMPTE timing: approximate */
    if (!t->division) t->division = 480;
    const uint8_t *p = d + 8 + (d[4] << 24 | d[5] << 16 | d[6] << 8 | d[7]), *end = d + len;
    int cap = 256; t->ev = malloc(cap * sizeof(Ev)); t->n = 0;
    for (int tr = 0; tr < ntracks && p + 8 <= end; tr++) {
        if (memcmp(p, "MTrk", 4)) break;
        uint32_t tl = (uint32_t)p[4] << 24 | p[5] << 16 | p[6] << 8 | p[7];
        const uint8_t *q = p + 8, *te = q + tl > end ? end : q + tl;
        uint32_t tick = 0; uint8_t status = 0;
        while (q < te) {
            tick += vlq(&q, te);
            if (q >= te) break;
            uint8_t b = *q;
            if (b & 0x80) { status = b; q++; }
            if (status == 0xFF) {
                if (q >= te) break;
                uint8_t type = *q++; uint32_t l = vlq(&q, te);
                if (type == 0x51 && l == 3 && q + 3 <= te) {
                    if (t->n == cap) { cap *= 2; t->ev = realloc(t->ev, cap * sizeof(Ev)); }
                    t->ev[t->n++] = (Ev){tick, EV_TEMPO, 0, 0, 0, (uint32_t)(q[0] << 16 | q[1] << 8 | q[2])};
                }
                q += l; continue;
            }
            if (status == 0xF0 || status == 0xF7) { uint32_t l = vlq(&q, te); q += l; continue; }
            uint8_t hi = status & 0xF0, ch = status & 0x0F;
            uint8_t a1 = q < te ? *q++ : 0, a2 = 0;
            if (hi != 0xC0 && hi != 0xD0) a2 = q < te ? *q++ : 0;
            if (hi == 0x90 || hi == 0x80 || hi == 0xC0) {
                if (t->n == cap) { cap *= 2; t->ev = realloc(t->ev, cap * sizeof(Ev)); }
                uint8_t type = hi == 0xC0 ? EV_PROG : (hi == 0x90 && a2) ? EV_ON : EV_OFF;
                t->ev[t->n++] = (Ev){tick, type, ch, a1, a2, 0};
            }
        }
        p = te;
    }
    qsort(t->ev, t->n, sizeof(Ev), ev_cmp);
    return true;
}

static void stop_voices(int tune) {
    for (int i = 0; i < VOICES; i++) if (voices[i].on && voices[i].tune == tune) voices[i].releasing = true;
}

static void note_on(int tune, int ch, int note, int vel) {
    int slot = -1;
    for (int i = 0; i < VOICES; i++) if (!voices[i].on) { slot = i; break; }
    if (slot < 0) { float lo = 2; for (int i = 0; i < VOICES; i++) if (voices[i].env < lo) { lo = voices[i].env; slot = i; } }
    Voice *v = &voices[slot];
    memset(v, 0, sizeof *v);
    v->on = true; v->tune = tune; v->ch = ch; v->note = note;
    v->drum = ch == 9;
    v->inc = 440.0 * pow(2.0, (note - 69) / 12.0) / rate;
    v->amp = vel / 127.0f;
    v->noise = 0x12345u + note;
}

static void note_off(int tune, int ch, int note) {
    for (int i = 0; i < VOICES; i++)
        if (voices[i].on && voices[i].tune == tune && voices[i].ch == ch && voices[i].note == note) voices[i].releasing = true;
}

/* Advances one tune by `samples` of time, firing its events. */
static void sequence(int ti, int samples) {
    Tune *t = &tunes[ti];
    double us = (double)samples * 1e6 / rate * speed;
    while (t->playing && us > 0) {
        double ticks_per_us = (double)t->division / t->tempo;
        double target = t->tick + us * ticks_per_us;
        if (t->idx < t->n && t->ev[t->idx].tick <= target) {
            Ev *e = &t->ev[t->idx];
            us -= (e->tick - t->tick) / ticks_per_us;
            if (us < 0) us = 0;
            t->tick = e->tick;
            switch (e->type) {
            case EV_ON: note_on(ti, e->ch, e->note, e->vel); break;
            case EV_OFF: note_off(ti, e->ch, e->note); break;
            case EV_TEMPO: if (e->tempo) t->tempo = e->tempo; break;
            case EV_PROG: t->program[e->ch] = e->note; break;
            }
            t->idx++;
        } else if (t->idx >= t->n) {
            stop_voices(ti);
            if (t->loops < 0 || --t->loops > 0) { t->idx = 0; t->tick = 0; t->tempo = 500000; }
            else { t->playing = false; break; }
        } else { t->tick = target; break; }
    }
}

uint32_t j2me_midi_render(int16_t *out, uint32_t n) {
    pthread_mutex_lock(&lock);
    uint32_t done = 0;
    while (done < n) {
        uint32_t chunk = n - done < 64 ? n - done : 64;
        for (int i = 0; i < MAX_TUNES; i++) if (tunes[i].playing) sequence(i, (int)chunk);
        for (uint32_t s = 0; s < chunk; s++) {
            float mix = 0;
            for (int i = 0; i < VOICES; i++) {
                Voice *v = &voices[i];
                if (!v->on) continue;
                if (v->releasing) { v->env -= 1.0f / (0.06f * rate); if (v->env <= 0) { v->on = false; continue; } }
                else if (v->env < 1) { v->env += 1.0f / (0.004f * rate); if (v->env > 1) v->env = 1; }
                float w;
                if (v->drum) {
                    v->noise = v->noise * 1103515245u + 12345u;
                    w = ((v->noise >> 16) & 1) ? 0.5f : -0.5f;
                    v->env *= 0.9993f;
                    if (v->env < 0.01f && !v->releasing) v->releasing = true;
                } else {
                    w = v->phase < 0.5 ? 1.0f : -1.0f;
                    v->phase += v->inc; if (v->phase >= 1) v->phase -= 1;
                }
                mix += w * v->amp * v->env * 0.16f;
            }
            if (mix > 1) mix = 1; if (mix < -1) mix = -1;
            out[done + s] = (int16_t)(mix * 32000);
        }
        done += chunk;
    }
    pthread_mutex_unlock(&lock);
    return n;
}

bool j2me_midi_busy(void) {
    for (int i = 0; i < VOICES; i++) if (voices[i].on) return true;
    for (int i = 0; i < MAX_TUNES; i++) if (tunes[i].playing) return true;
    return false;
}

void j2me_midi_config(int sample_rate, int fast) { rate = sample_rate > 0 ? sample_rate : 44100; speed = fast > 0 ? fast : 1; }

void j2me_midi_reset(void) {
    pthread_mutex_lock(&lock);
    for (int i = 0; i < MAX_TUNES; i++) { free(tunes[i].ev); memset(&tunes[i], 0, sizeof(Tune)); }
    memset(voices, 0, sizeof voices);
    pthread_mutex_unlock(&lock);
}

static void MP_load(Thread *th, jint *a, jint *r) {
    Ref arr = (Ref)a[0];
    pthread_mutex_lock(&lock);
    int h = -1;
    for (int i = 0; i < MAX_TUNES; i++) if (!tunes[i].used) { h = i; break; }
    if (h >= 0) {
        Tune *t = &tunes[h];
        memset(t, 0, sizeof *t);
        t->used = true; t->tempo = 500000;
        if (!arr || !parse(t, vm_array_data(arr), vm_array_len(arr))) { t->n = 0; }
    }
    pthread_mutex_unlock(&lock);
    r[0] = h;
}
static void MP_play(Thread *th, jint *a, jint *r) {
    int h = a[0]; if (h < 0 || h >= MAX_TUNES) return;
    pthread_mutex_lock(&lock);
    Tune *t = &tunes[h];
    stop_voices(h);
    t->idx = 0; t->tick = 0; t->tempo = 500000;
    t->loops = a[1] == 0 ? 1 : a[1];
    t->playing = t->n > 0;
    pthread_mutex_unlock(&lock);
}
static void MP_halt(Thread *th, jint *a, jint *r) {
    int h = a[0]; if (h < 0 || h >= MAX_TUNES) return;
    pthread_mutex_lock(&lock); tunes[h].playing = false; stop_voices(h); pthread_mutex_unlock(&lock);
}
static void MP_free(Thread *th, jint *a, jint *r) {
    int h = a[0]; if (h < 0 || h >= MAX_TUNES) return;
    pthread_mutex_lock(&lock); stop_voices(h); free(tunes[h].ev); memset(&tunes[h], 0, sizeof(Tune)); pthread_mutex_unlock(&lock);
}
static void MP_playing(Thread *th, jint *a, jint *r) {
    int h = a[0]; r[0] = h >= 0 && h < MAX_TUNES && tunes[h].playing;
}

typedef struct { const char *cls, *name, *desc; NativeFn fn; } Native;
#define MP "javax/microedition/media/MidiPlayer"
const Native midi_natives[] = {
    {MP, "load", "([B)I", MP_load},
    {MP, "play", "(II)V", MP_play},
    {MP, "halt", "(I)V", MP_halt},
    {MP, "free", "(I)V", MP_free},
    {MP, "playing", "(I)Z", MP_playing},
    {0},
};
