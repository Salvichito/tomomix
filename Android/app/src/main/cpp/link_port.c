#include "link_port.h"
#include <stdlib.h>
#include <string.h>

enum { K_FRAME = 1, K_CONFIRM = 2, K_DONE = 3 };
/* Silence, in frames, after which the conversation counts as over. Short for
 * the Connection V3 and the Uratama (window 2), whose sound was cut to pieces
 * by the wait: iOS LinkPort.quietToStop explains it. */
static int quiet_to_stop(const LinkPort *p) { return p->window == 2 ? 18 : 120; }

void lp_init(LinkPort *p, int window) {
    memset(p, 0, sizeof *p);
    pthread_mutex_init(&p->lock, NULL);
    if (window == LP_SWAP) p->swap = ls_new();
    if (window > LP_RUSH) { p->rush = true; window -= LP_RUSH; }
    p->turns = window < 0;   /* also if there was no memory for that */
    p->window = window > 0 ? (uint32_t)window : window < 0 ? 3 : 1;
    p->bursts = window == 0;
    p->plain = window == LP_PLAIN;
}

static void put32(LpMsg *m, uint32_t v) {
    for (int i = 0; i < 4; i++) m->b[m->n++] = (uint8_t)(v >> (8 * i));
}
static uint32_t get32(const uint8_t *b) { return b[0] | b[1] << 8 | b[2] << 16 | (uint32_t)b[3] << 24; }

/* `leads`: this side started it by transmitting (turn mode). */
static void start_talking(LinkPort *p, bool leads) {
    p->talking = true; p->quiet = 0; p->peer_quiet = 0; p->played_events_this_frame = false;
    p->leader = leads; p->prev_tx = false; p->prev_played_ev = false; p->align_min = 0;
    p->peer_holds = false;
}
static void drop_head(LinkPort *p) { p->qhead = (p->qhead + 1) % LP_QUEUE; p->qcount--; p->played++; }
static void stop_talking(LinkPort *p) {
    p->talking = false;
    p->rushing = false; p->said = p->heard = 0;
    p->in_burst = false;
    p->played += (uint32_t)p->qcount;
    p->qcount = 0; p->qhead = 0;
    p->confirmed_by_peer = p->sent;
}
static void note_confirmed(LinkPort *p, uint32_t c) {
    if ((int32_t)(c - p->confirmed_by_peer) > 0 && (int32_t)(c - p->sent) <= 0) p->confirmed_by_peer = c;
}
static void confirmation_if_needed(LinkPort *p, LpMsg *m) {
    m->n = 0;
    if (p->played == p->played_reported) return;
    p->played_reported = p->played;
    m->b[m->n++] = K_CONFIRM;
    put32(m, p->played);
}

int lp_next_step(LinkPort *p, uint8_t *out, int *n, LpMsg *confirm) {
    confirm->n = 0;
    pthread_mutex_lock(&p->lock);
    if (!p->talking) { *n = 0; pthread_mutex_unlock(&p->lock); return 1; }
    if (p->bursts) {
        /* Behind on quiet frames: skip them (they only space bursts out). */
        while (!p->in_burst && p->qcount > 1 && p->qlen[p->qhead] == 0) {
            p->qhead = (p->qhead + 1) % LP_QUEUE;
            p->qcount--;
            p->played++;
        }
        if (p->qcount == 0) {
            if (p->in_burst) {
                confirmation_if_needed(p, confirm);
                pthread_mutex_unlock(&p->lock);
                return 0;
            }
            *n = 0;
            p->played_events_this_frame = false;
            pthread_mutex_unlock(&p->lock);
            return 1;
        }
        int i = p->qhead;
        *n = p->qlen[i];
        memcpy(out, p->q[i], (size_t)*n);
        p->qhead = (p->qhead + 1) % LP_QUEUE;
        p->qcount--;
        p->played++;
        if (*n > 0) { p->in_burst = true; p->burst_quiet = 0; }
        else if (p->in_burst && ++p->burst_quiet >= LP_BURST_END) p->in_burst = false;
        p->played_events_this_frame = *n > 0;
        pthread_mutex_unlock(&p->lock);
        return 1;
    }
    if (p->turns) {
        if (p->leader) {
            /* Run freely; the follower only sends quiet frames, skip any we are behind on. */
            while (p->qcount > 1 && p->qlen[p->qhead] == 0) drop_head(p);
            if (p->qcount == 0) {
                *n = 0;
                p->played_events_this_frame = false;
                p->prev_played_ev = false;
                pthread_mutex_unlock(&p->lock);
                return 1;
            }
        } else {
            /* Start from the frame in which the other saw the end of our transmission. */
            while (p->qcount > 0 && p->qlen[p->qhead] == 0 && (int32_t)(p->qp[p->qhead] - p->align_min) < 0) drop_head(p);
            if (p->qcount == 0) {
                confirmation_if_needed(p, confirm);
                /* Both finished transmitting at the same moment, so both
                 * follow and wait for a frame neither will send (until the
                 * 5 s give-up): lead again. */
                bool stuck = p->peer_holds;
                if (stuck) {
                    p->leader = true; p->peer_holds = false;
                    *n = 0;
                    p->played_events_this_frame = false;
                    p->prev_played_ev = false;
                }
                pthread_mutex_unlock(&p->lock);
                return stuck;
            }
        }
        int i = p->qhead;
        *n = p->qlen[i];
        memcpy(out, p->q[i], (size_t)*n);
        drop_head(p);
        p->played_events_this_frame = *n > 0;
        /* The other has finished transmitting: our turn to lead. */
        if (!p->leader && *n == 0 && p->prev_played_ev) p->leader = true;
        p->prev_played_ev = *n > 0;
        pthread_mutex_unlock(&p->lock);
        return 1;
    }
    if (p->sent - p->confirmed_by_peer >= p->window || p->qcount == 0) {
        confirmation_if_needed(p, confirm);
        pthread_mutex_unlock(&p->lock);
        return 0;
    }
    int i = p->qhead;
    *n = p->qlen[i];
    memcpy(out, p->q[i], (size_t)*n);
    p->qhead = (p->qhead + 1) % LP_QUEUE;
    p->qcount--;
    p->played++;
    p->played_events_this_frame = *n > 0;
    pthread_mutex_unlock(&p->lock);
    return 1;
}

void lp_finish_frame(LinkPort *p, const uint8_t *ev, int n, LpMsg *m) {
    m->n = 0;
    if (n > LP_MAXEV) n = LP_MAXEV;
    if (n > 0) __atomic_add_fetch(&p->transmitted, 1, __ATOMIC_RELAXED);
    pthread_mutex_lock(&p->lock);
    if (!p->talking) {
        if (n == 0 || p->closed) { pthread_mutex_unlock(&p->lock); return; }
        start_talking(p, true);
    }
    if (n == 0 && !p->played_events_this_frame) p->quiet++; else p->quiet = 0;
    if (p->rush) {
        /* Both spoke in the last second or so, and half of the last 32
         * frames had a signal: not the odd one of a game being played. */
        p->said = p->said << 1 | (n > 0);
        p->heard = p->heard << 1 | p->played_events_this_frame;
        p->rushing = p->said && p->heard && __builtin_popcount((uint32_t)(p->said | p->heard)) >= 16;
    }
    p->played_events_this_frame = false;
    const int enough = quiet_to_stop(p);
    if (p->quiet >= enough && p->peer_quiet >= enough - enough / 6) {
        stop_talking(p);
        m->b[m->n++] = K_DONE;
    } else {
        m->b[m->n++] = K_FRAME;
        put32(m, p->played);
        m->b[m->n++] = (uint8_t)(p->quiet > 255 ? 255 : p->quiet);
        memcpy(m->b + m->n, ev, (size_t)n);
        m->n += n;
        p->sent++;
        p->peer_holds = false;
        if (p->turns) {
            /* Just finished transmitting: follow until the other has seen all of it. */
            if (n == 0 && p->prev_tx) { p->leader = false; p->align_min = p->sent; }
            p->prev_tx = n > 0;
        }
        p->played_reported = p->played;
    }
    pthread_mutex_unlock(&p->lock);
}

LinkPort *lp_new(int window) {
    LinkPort *p = malloc(sizeof *p);
    if (!p) return NULL;
    lp_init(p, window);
    p->refs = 1;
    return p;
}

void lp_retain(LinkPort *p) { if (p) __atomic_add_fetch(&p->refs, 1, __ATOMIC_RELAXED); }

void lp_release(LinkPort *p) {
    if (!p || __atomic_sub_fetch(&p->refs, 1, __ATOMIC_ACQ_REL) > 0) return;
    pthread_mutex_destroy(&p->lock);
    ls_free(p->swap);
    free(p);
}

void lp_give_up(LinkPort *p, LpMsg *m) {
    if (p->swap) { ls_give_up(p->swap); m->n = 0; return; }
    pthread_mutex_lock(&p->lock);
    stop_talking(p);
    pthread_mutex_unlock(&p->lock);
    m->n = 1; m->b[0] = K_DONE;
}

void lp_close(LinkPort *p) {
    if (p->swap) { ls_give_up(p->swap); return; }
    pthread_mutex_lock(&p->lock);
    p->closed = true;
    stop_talking(p);
    pthread_mutex_unlock(&p->lock);
}

bool lp_rushing(LinkPort *p) {
    pthread_mutex_lock(&p->lock);
    bool rushing = p->rushing;
    pthread_mutex_unlock(&p->lock);
    return rushing;
}

void lp_receive(LinkPort *p, const uint8_t *msg, int n, LpMsg *reply) {
    reply->n = 0;
    if (n < 1) return;
    if (p->swap) { ls_receive(p->swap, msg, n); return; }
    const uint8_t *body = msg + 1;
    int bn = n - 1;
    pthread_mutex_lock(&p->lock);
    if (p->closed) { pthread_mutex_unlock(&p->lock); return; }
    switch (msg[0]) {
    case K_FRAME: {
        if (bn < 5) break;
        note_confirmed(p, get32(body));
        p->peer_holds = false;
        p->peer_quiet = body[4];
        int en = bn - 5;
        if (en > LP_MAXEV) en = LP_MAXEV;
        if (!p->talking && en == 0) {
            p->played++;
            confirmation_if_needed(p, reply);
        } else {
            if (!p->talking) start_talking(p, false);
            if (p->qcount < LP_QUEUE) {
                int t = (p->qhead + p->qcount) % LP_QUEUE;
                p->qp[t] = get32(body);
                memcpy(p->q[t], body + 5, (size_t)en);
                p->qlen[t] = en;
                p->qcount++;
            } else {
                /* This Tama is stopped (app in the background) while the
                 * other plays on: lost, but still counted. */
                p->played++;
            }
        }
        break;
    }
    case K_CONFIRM:
        if (bn < 4) break;
        note_confirmed(p, get32(body));
        /* Only a Tama that holds still sends these. */
        p->peer_holds = p->turns && p->talking && get32(body) == p->sent;
        break;
    case K_DONE:
        stop_talking(p);
        break;
    }
    pthread_mutex_unlock(&p->lock);
}
