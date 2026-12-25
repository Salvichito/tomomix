/* Tomomix (Dec 2026): whether a toy played ahead has something new to call
 * for. It rings every minute or so until somebody answers, so the sound alone
 * can't tell a call the player already knows about from the next one; the
 * reasons the game keeps in memory can. The same file is in TamaCore,
 * MixEmuCore, SmartEmuCore and PixEmuCore: keep them equal. */
#ifndef TOMOMIX_CALL_NEWS_H
#define TOMOMIX_CALL_NEWS_H
#include <stdbool.h>

enum { CALL_NONE, CALL_AGAIN /* still the one it began with */, CALL_NEW };

#define CALL_HATCHED 0x10000 /* beside the reasons: it's out of the egg */
#define CALL_SICK 0x20000    /* beside them too: sick, on a toy that doesn't ring for it */
#define CALL_SILENT (CALL_HATCHED | CALL_SICK)
#define CALL_TAIL 10.0       /* seconds the sound can outlast its reason */

typedef struct {
    bool known;    /* there was a readable look */
    int seen;      /* what the player knows, or was told */
    int last;      /* the last look: a change counts once two agree */
    double ended;  /* when the last reason went away */
} CallNews;

/* After every step. `open`: a bit for each reason it calls for now, and
 * the CALL_SILENT ones; -1 if that can't be read. `rang`: its call was just heard. */
static inline int call_news(CallNews *c, int open, bool rang, double now) {
    /* Nothing untouched turns back into an egg: the memory isn't filled in yet. */
    if (open >= 0 && c->known && (c->seen & CALL_HATCHED) && !(open & CALL_HATCHED)) open = -1;
    if (open >= 0 && !c->known) {
        c->known = true;
        c->seen = c->last = open;
        c->ended = now - 2 * CALL_TAIL;
    } else if (open >= 0 && open == c->last) {
        int fresh = open & ~c->seen;
        if ((c->seen & ~CALL_SILENT) && !(open & ~CALL_SILENT)) c->ended = now;
        c->seen = open;
        if (fresh) return CALL_NEW;
    } else if (open >= 0) {
        c->last = open;
    }
    if (!rang) return CALL_NONE;
    /* Rings for something that isn't among the reasons (bedtime) are news too. */
    bool answers = c->known && ((c->seen & ~CALL_SILENT) || (open > 0 && (open & ~CALL_SILENT)) || now - c->ended < CALL_TAIL);
    return answers ? CALL_AGAIN : CALL_NEW;
}
#endif
