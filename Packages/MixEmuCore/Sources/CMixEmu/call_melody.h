/* Tomomix (Dec 2026): hears the toy calling for attention. The m!x and the
 * Pix ring the same five notes (F6 D6 F6 G6 C7) when their call icon comes
 * up, traced on both with real pets. Matched by the steps between the notes,
 * so it holds whatever the clock the core runs at. The same file is in
 * MixEmuCore and PixEmuCore: keep them equal. */
#ifndef TOMOMIX_CALL_MELODY_H
#define TOMOMIX_CALL_MELODY_H
#include <stdbool.h>
#include <stdint.h>

typedef struct {
    float first, last; /* Hz: the melody's first note, the note sounding now */
    int step;          /* notes heard so far */
    uint32_t quiet;    /* frames since the last new note */
} CallMelody;

/* Once per emulated frame with the note sounding (0 = none). True when the
 * melody's last note starts. */
static inline bool call_melody(CallMelody *c, float hz) {
    static const float ratio[5] = { 1.0f, 0.8409f, 1.0f, 1.1225f, 1.4983f };
    if (c->quiet < 1000) c->quiet++;
    if (hz == c->last) return false;
    c->last = hz;
    if (hz <= 0) return false;
    if (c->quiet > 45) c->step = 0;
    c->quiet = 0;
#define CALL_NOTE(n) (hz > c->first * ratio[n] * 0.98f && hz < c->first * ratio[n] * 1.02f)
    if (c->step && CALL_NOTE(c->step)) c->step++;
    else if (c->step == 3 && CALL_NOTE(1)) c->step = 2; /* it began again */
    else if (hz > 1200 && hz < 2100) { c->first = hz; c->step = 1; }
    else c->step = 0;
#undef CALL_NOTE
    if (c->step < 5) return false;
    c->step = 0;
    return true;
}
#endif
