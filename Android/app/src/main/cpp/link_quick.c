#include "link_quick.h"
#include <stdlib.h>
#include <string.h>

/* Of a 16.7 ms screen frame: the rest is for the picture and the sound. */
#define QUICK_BUDGET 0.012

static void flush(LinkPort *p, bool waiting, QuickSend send, void *to) {
    uint8_t m[LS_MAXMSG];
    int n;
    while ((n = ls_flush(p->swap, waiting, m)) > 0) send(to, m, n);
}

static uint8_t *slot(Eng *e, const FamOps *ops, int i) {
    size_t one = (ops->copy_size(e) + sizeof(double) + 15) & ~(size_t)15;
    if (!e->copies) e->copies = malloc(one * LS_SLOTS);
    return e->copies ? e->copies + one * (size_t)i : NULL;
}

bool quick_tick(Eng *e, LinkPort *p, uint8_t mask, bool *called, bool *clock_set, QuickSend send, void *to) {
    const FamOps *ops = fam_ops(e->family);
    double started = now_secs(), lived = e->live_secs;
    bool ran = false, go;
    do {
        uint8_t in[LS_MAXEV], out[LS_MAXEV];
        LsStep st;
        ls_next(p->swap, mask, in, &st);
        if (st.load >= 0) {
            const uint8_t *c = slot(e, ops, st.load);
            memcpy(&e->live_secs, c, sizeof(double));
            ops->copy_load(e, c + sizeof(double), st.frame);
        }
        if (!st.run) break;
        if (st.fresh) quick_end(e);
        if (st.save >= 0) {
            uint8_t *c = slot(e, ops, st.save);
            if (!c) { quick_give_up(p, send, to); return true; }   /* out of memory */
            memcpy(c, &e->live_secs, sizeof(double));
            ops->copy_save(e, c + sizeof(double), st.frame, st.floor);
        } else quick_end(e);
        e->hush = st.again || ls_fast(p->swap) || ls_unsure(p->swap);
        pthread_mutex_lock(&e->link_lock);
        memcpy(e->link_in, in, (size_t)st.n);
        e->link_in_len = st.n;
        e->link_out_len = 0;
        pthread_mutex_unlock(&e->link_lock);
        ops->frame(e, st.buttons, false, called, clock_set);
        pthread_mutex_lock(&e->link_lock);
        int n = e->link_out_len > LS_MAXEV ? LS_MAXEV : e->link_out_len;
        memcpy(out, e->link_out, (size_t)n);
        e->link_out_len = 0;
        pthread_mutex_unlock(&e->link_lock);
        if (n > 0) __atomic_add_fetch(&p->transmitted, 1, __ATOMIC_RELAXED);
        ls_end(p->swap, out, n);
        flush(p, false, send, to);
        ran = true;
        go = st.again || ls_fast(p->swap);   /* what runs again was already on screen once */
    } while (go && now_secs() - started < QUICK_BUDGET && !e->stop);
    if (!ran) flush(p, true, send, to);
    e->unsure = ls_unsure(p->swap);
    /* Lived ahead of the clock: not to be caught up on later. */
    double ahead = e->live_secs - lived - 1.0 / 60;
    if (ahead > 0) e->ff_extra_secs += ahead;
    return ran;
}

void quick_give_up(LinkPort *p, QuickSend send, void *to) {
    ls_give_up(p->swap);
    flush(p, false, send, to);
}

void quick_end(Eng *e) {
    e->hush = e->unsure = false;
    if (!e->copies) return;
    const FamOps *ops = fam_ops(e->family);
    if (e->priv && ops->copy_end) ops->copy_end(e);
    free(e->copies);
    e->copies = NULL;
}
