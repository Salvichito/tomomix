/* See link_swap.h. */
#include "link_swap.h"
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#define RING 256u                /* well over twice LS_DEPTH */
#define IX(f) ((f) & (RING - 1))
_Static_assert(LS_SLOTS == LS_DEPTH + 1, "LS_SLOTS");
#define SIGS 256
#define NONE UINT32_MAX
#define QUIET_FRAMES 120u        /* the conversation is over (2 s, as LinkPort) */
#define FAST_FRAMES 60u          /* at full speed until this long after the last signal */
#define TALK_GAP 3u              /* the other is mid-signal: wait for its frames rather than guess */
#define FLUSH_FRAMES 8u          /* silent frames are reported this many at a time */

enum { M_FRAMES = 4, M_DONE = 5 };   /* 1-3 are LinkPort's own */

/* A "got it" of the toys' infrared language (IrDA's): start, address, a
 * counter, seven fixed bytes, two of checksum, end. */
#define GOT_IT 12
#define PACKET_START 0xC0
#define PACKET_END 0xC1
#define PACKET_ESCAPE 0x7D
#define COUNTS 8
#define COUNT_OF(e) ((e)->b[2] >> 5)
#define BIG_PACKET 100           /* bytes: these carry the data, and are answered by a "got it" */
#define GUESS_LATE 6u            /* a guessed answer may come this many frames later than the real one */

typedef struct { uint16_t n; uint8_t b[LS_MAXEV]; } Ev;

struct LinkSwap {
    pthread_mutex_t lock;
    bool fresh;                  /* the engine has no copies of this conversation yet */
    bool talking, running;       /* running: between ls_next and ls_end */
    uint16_t epoch;              /* this conversation, or the last one */
    uint32_t lag;                /* my frame f hears the other's f - lag */
    uint32_t at;                 /* my next frame; those before it have run */
    uint32_t top;                /* my highest frame run so far, plus 1 */
    uint32_t base;               /* there are no copies before this frame */
    uint32_t back;               /* go back to this frame, or NONE */
    uint32_t unsent;             /* my first frame not yet reported */
    uint32_t told;               /* my frames the other knows of */
    uint32_t most_told;          /* the most it knew of before I took some back */
    uint32_t heard;              /* the other's frames I know of */
    uint32_t peer_unsure;        /* the other's frames from here on rest on a guess of its own, or NONE */
    bool told_unsure;            /* mine did, when I last wrote */
    uint32_t my_last, peer_last; /* latest frame with a signal, NONE: none */
    /* Messages that can change what the other has already run, until it
     * confirms them: the message's number and the first frame it changes. */
    struct { uint32_t seq, frame; } sig[SIGS];
    int nsig;
    uint32_t tx, rx;             /* messages sent and received, all epochs */
    bool owe;                    /* confirm the last one soon */
    int done;                    /* 1: say it's over; 2: and that I gave up */
    Ev *out, *in, *used;         /* mine; the other's; the other's as my frames heard it */
    uint8_t buttons[RING];
    /* Guessed answers. Nearly all of a talk is one toy sending the picture of
     * its pet in a hundred pieces, the other saying "got it" to each. Those
     * are known before they come, so the sender goes on without the round
     * trip. It hears a guess a little late rather than early; the real one,
     * when it comes, is moved to that frame. */
    uint32_t answer_after[COUNTS];   /* frames from the end of my packet to its answer, by the answer's
                                      * counter (a toy may take longer over every eighth); 0: don't guess */
    bool guessed[RING];          /* used[] is a guess */
    bool moved[RING];            /* in[] was sent earlier, in frame from[] */
    uint32_t from[RING];
    /* The first bytes of a "got it" cut in two by the end of a frame: they
     * go with the rest, so that it always is in one piece. */
    struct { uint8_t n, b[GOT_IT]; } held[RING];
};

LinkSwap *ls_new(void) {
    LinkSwap *s = calloc(1, sizeof *s);
    if (!s) return NULL;
    s->out = calloc(RING, sizeof(Ev)); s->in = calloc(RING, sizeof(Ev)); s->used = calloc(RING, sizeof(Ev));
    if (!s->out || !s->in || !s->used) { free(s->out); free(s->in); free(s->used); free(s); return NULL; }
    pthread_mutex_init(&s->lock, NULL);
    s->back = s->my_last = s->peer_last = s->peer_unsure = NONE;
    return s;
}

void ls_free(LinkSwap *s) {
    if (!s) return;
    pthread_mutex_destroy(&s->lock);
    free(s->out); free(s->in); free(s->used);
    free(s);
}

static void put16(uint8_t *b, uint32_t v) { b[0] = (uint8_t)v; b[1] = (uint8_t)(v >> 8); }
static void put32(uint8_t *b, uint32_t v) { put16(b, v); put16(b + 2, v >> 16); }
static uint32_t get16(const uint8_t *b) { return b[0] | (uint32_t)b[1] << 8; }
static uint32_t get32(const uint8_t *b) { return get16(b) | get16(b + 2) << 16; }

static void set_ev(Ev *e, const uint8_t *b, int n) { e->n = (uint16_t)n; if (n) memcpy(e->b, b, (size_t)n); }
static bool same_ev(const Ev *a, const Ev *b) { return a->n == b->n && !memcmp(a->b, b->b, a->n); }

/* The latest frame before `end` with a signal in it. */
static uint32_t last_ev(const Ev *ring, uint32_t end) {
    for (uint32_t i = 1; i <= RING / 2 && i <= end; i++) if (ring[IX(end - i)].n) return end - i;
    return NONE;
}

static void open_epoch(LinkSwap *s, uint16_t epoch, uint32_t at, uint32_t lag) {
    s->lag = lag;
    s->talking = s->fresh = true;
    s->epoch = epoch;
    s->at = s->top = s->base = s->unsent = s->told = s->most_told = at;
    s->heard = 0;
    s->back = s->my_last = s->peer_last = s->peer_unsure = NONE;
    s->told_unsure = false;
    s->nsig = 0;
    s->done = 0;
    memset(s->answer_after, 0, sizeof s->answer_after);
    for (uint32_t i = 0; i < RING; i++) {
        s->out[i].n = s->in[i].n = s->used[i].n = 0;
        s->guessed[i] = s->moved[i] = false;
        s->held[i].n = 0;
    }
}

static void close_epoch(LinkSwap *s, int done) {
    s->talking = false;
    s->back = NONE;
    s->nsig = 0;
    s->owe = false;
    s->done = done;
}

/* The other's frame p holds a "got it" it sent a little earlier. */
static bool is_moved(const LinkSwap *s, uint32_t p) {
    return s->moved[IX(p)] && p - s->from[IX(p)] <= GUESS_LATE;   /* or that was a frame long ago */
}

/* The first frame in which I said something, or took it back, that the other
 * hasn't confirmed (or that isn't even on its way). */
static uint32_t unconfirmed(const LinkSwap *s) {
    uint32_t f = s->unsent < s->told ? s->unsent : NONE;
    for (uint32_t i = s->unsent; i < s->at && f == NONE; i++) if (s->out[IX(i)].n) f = i;
    for (int i = 0; i < s->nsig; i++) if (s->sig[i].frame < f) f = s->sig[i].frame;
    return f;
}

/* The first frame of mine that may still have to run again: the one hearing
 * the other's first unknown frame, or the first of its frames that something
 * I said, or a guess of its own, may still change. */
static uint32_t floor_of(const LinkSwap *s) {
    uint32_t f = s->heard + s->lag, mine = unconfirmed(s);
    if (mine != NONE && mine + 1 < f) f = mine + 1;
    if (s->peer_unsure != NONE && s->peer_unsure + s->lag < f) f = s->peer_unsure + s->lag;
    if (f < s->base) f = s->base;
    return f < s->at ? f : s->at;
}

static bool is_got_it(const Ev *e) {
    return e->n == GOT_IT && e->b[0] == PACKET_START && e->b[GOT_IT - 1] == PACKET_END && !memchr(e->b, PACKET_ESCAPE, GOT_IT);
}

/* The one after `was`: both halves of its counter go up by one, and the
 * checksum (CRC-16, as IrDA) with them. */
static bool next_got_it(const Ev *was, Ev *e) {
    set_ev(e, was->b, was->n);
    e->b[2] = (uint8_t)(((e->b[2] + 0x20) & 0xE0) | (e->b[2] & 0x10) | ((e->b[2] + 2) & 0x0E) | (e->b[2] & 1));
    uint16_t crc = 0xFFFF;
    for (int i = 1; i < GOT_IT - 3; i++) {
        crc ^= e->b[i];
        for (int k = 0; k < 8; k++) crc = (uint16_t)(crc & 1 ? crc >> 1 ^ 0x8408 : crc >> 1);
    }
    crc = (uint16_t)~crc;
    e->b[GOT_IT - 3] = (uint8_t)crc; e->b[GOT_IT - 2] = (uint8_t)(crc >> 8);
    for (int i = 1; i < GOT_IT - 1; i++)
        if (e->b[i] == PACKET_START || e->b[i] == PACKET_END || e->b[i] == PACKET_ESCAPE) return false;   /* sent otherwise */
    return true;
}

/* Whether the last thing said before frame `end` was a big packet, and in
 * which frames. */
static bool big_packet(const Ev *ring, uint32_t end, uint32_t *first, uint32_t *last) {
    uint32_t f = last_ev(ring, end);
    if (f == NONE) return false;
    const Ev *e = &ring[IX(f)];
    if (e->b[e->n - 1] != PACKET_END) return false;
    *last = f;
    int size = 0;
    for (uint32_t i = 0; i < RING / 4; i++, f--) {
        e = &ring[IX(f)];
        if (!e->n) return false;
        size += e->n;
        if (e->b[0] == PACKET_START) { *first = f; return size >= BIG_PACKET; }
        if (f == 0) return false;
    }
    return false;
}

/* The other's first frame that may yet turn out differently, because it ran
 * without something I said: its silence there says nothing. */
static uint32_t sure_until(const LinkSwap *s) {
    uint32_t mine = unconfirmed(s);
    return mine != NONE && mine + 1 - s->lag < s->heard ? mine + 1 - s->lag : s->heard;
}

/* My first frame that rests on a guess not come true yet. */
static uint32_t unsure_from(const LinkSwap *s) {
    for (uint32_t p = sure_until(s); p + s->lag < s->at; p++) if (s->guessed[IX(p)] && !is_moved(s, p)) return p + s->lag;
    return NONE;
}

/* What the other's frame `hear` will say, if that can be told. */
static bool guess(const LinkSwap *s, uint32_t hear, Ev *e) {
    uint32_t first, last;
    if (!big_packet(s->out, hear + s->lag, &first, &last) || hear < last) return false;
    /* What my packet's first frame heard, the last answer perhaps, was used[first - lag]. */
    uint32_t before = first + 1 - s->lag;
    for (uint32_t j = before; j < hear; j++) if (s->used[IX(j)].n) return false;   /* it has answered */
    uint32_t was = last_ev(s->used, before);
    if (was == NONE || !is_got_it(&s->used[IX(was)]) || !next_got_it(&s->used[IX(was)], e)) return false;
    uint32_t after = s->answer_after[COUNT_OF(e)];
    return after && hear - last == after;
}

/* The other sent `e` in its frame j: how long after my packet. */
static void learn(LinkSwap *s, uint32_t j, const Ev *e) {
    uint32_t first, last;
    if (!is_got_it(e) || !big_packet(s->out, j + s->lag, &first, &last)) return;
    uint32_t after = j - last + 1;
    if (after > GUESS_LATE) return;
    for (int i = 0; i < COUNTS; i++) if (i == COUNT_OF(e) || !s->answer_after[i]) s->answer_after[i] = after;
}

static uint32_t quiet_since(const LinkSwap *s) {
    uint32_t a = s->my_last == NONE ? 0 : s->my_last, b = s->peer_last == NONE ? 0 : s->peer_last;
    return a > b ? a : b;
}

void ls_attach(LinkSwap *s) {
    pthread_mutex_lock(&s->lock);
    s->running = false;
    if (s->talking) {
        s->fresh = true;
        s->base = s->at;
        s->back = NONE;
    }
    pthread_mutex_unlock(&s->lock);
}

void ls_next(LinkSwap *s, uint8_t buttons, uint8_t *in, LsStep *st) {
    memset(st, 0, sizeof *st);
    st->load = st->save = -1;
    st->buttons = buttons;
    pthread_mutex_lock(&s->lock);
    if (!s->talking) { st->run = true; s->running = true; pthread_mutex_unlock(&s->lock); return; }
    if (s->back != NONE) {
        if (s->back < s->base) s->back = s->base;
        if (s->back < s->at) {
            st->load = (int)(s->back % LS_SLOTS);
            s->at = s->back;
            if (s->unsent > s->at) s->unsent = s->at;
            if (s->my_last != NONE && s->my_last >= s->at) s->my_last = last_ev(s->out, s->at);
        }
        s->back = NONE;
    }
    uint32_t f = s->at, hear = f - s->lag;
    st->floor = floor_of(s);
    st->frame = f;
    bool known = hear < s->heard, wait = false;
    if (!known) {
        /* No more than the copies there is room for. */
        if (f - st->floor >= LS_DEPTH) wait = true;
        else if (s->peer_last != NONE && s->heard > s->peer_last && s->heard - 1 - s->peer_last < TALK_GAP) {
            const Ev *e = &s->in[IX(s->peer_last)];
            wait = !e->n || e->b[e->n - 1] != PACKET_END;
        }
    } else if (f - st->floor >= LS_DEPTH) wait = true;
    /* All quiet: let the other get this far, then it's over. */
    uint32_t q = quiet_since(s) + QUIET_FRAMES;
    if (!s->nsig && s->unsent == f && s->told == f && st->floor >= q && f >= q) {
        if (s->heard >= f) {
            close_epoch(s, 1);
            st->run = true; s->running = true;
            pthread_mutex_unlock(&s->lock);
            return;
        }
        wait = true;
    } else if (f >= q && st->floor >= q && !s->nsig) wait = true;
    if (wait) {
        /* The toy may have just been put back: that must still happen. */
        pthread_mutex_unlock(&s->lock);
        return;
    }
    static const Ev silence;
    const Ev *e = known || is_moved(s, hear) ? &s->in[IX(hear)] : &silence;
    Ev will;
    s->guessed[IX(hear)] = false;
    if (!e->n && hear >= sure_until(s) && guess(s, hear, &will)) { e = &will; s->guessed[IX(hear)] = true; }
    set_ev(&s->used[IX(hear)], e->b, e->n);
    if (e->n) memcpy(in, e->b, e->n);
    st->n = e->n;
    st->again = f < s->top;
    if (st->again) st->buttons = s->buttons[IX(f)]; else s->buttons[IX(f)] = buttons;
    st->save = (int)(f % LS_SLOTS);
    st->fresh = s->fresh;
    s->fresh = false;
    st->run = true;
    s->running = true;
    pthread_mutex_unlock(&s->lock);
}

void ls_end(LinkSwap *s, const uint8_t *out, int n) {
    if (n > LS_MAXEV) n = LS_MAXEV;
    pthread_mutex_lock(&s->lock);
    bool mine = s->running;
    s->running = false;
    if (!s->talking) {
        if (!n || !mine) { pthread_mutex_unlock(&s->lock); return; }
        open_epoch(s, (uint16_t)(s->epoch + 1), 0, 1);
        s->base = 1;
        s->unsent = s->told = 0;
    } else if (!mine) { pthread_mutex_unlock(&s->lock); return; }
    uint32_t f = s->at++, first, last;
    Ev *e = &s->out[IX(f)];
    e->n = s->held[IX(f)].n = 0;
    if (f && s->held[IX(f - 1)].n) set_ev(e, s->held[IX(f - 1)].b, s->held[IX(f - 1)].n);
    if (n > 0 && n < GOT_IT && out[0] == PACKET_START && !memchr(out, PACKET_END, (size_t)n) &&
        f >= s->lag && big_packet(s->used, f - s->lag + 1, &first, &last) && f - s->lag - last < GUESS_LATE) {
        s->held[IX(f)].n = (uint8_t)n;
        memcpy(s->held[IX(f)].b, out, (size_t)n);
    } else if (e->n + n <= LS_MAXEV) { memcpy(e->b + e->n, out, (size_t)n); e->n = (uint16_t)(e->n + n); }
    if (e->n) s->my_last = f;
    if (s->top < s->at) s->top = s->at;
    pthread_mutex_unlock(&s->lock);
}

static bool fast_now(const LinkSwap *s) {
    return s->talking && s->my_last != NONE && s->peer_last != NONE && s->at < quiet_since(s) + FAST_FRAMES;
}

bool ls_unsure(LinkSwap *s) {
    pthread_mutex_lock(&s->lock);
    uint32_t settled = floor_of(s);
    bool both = s->talking && s->my_last != NONE && s->peer_last != NONE;
    /* Until the silence after the last signal is certain, too: a toy that ran
     * ahead without an answer still on its way may be showing a failure. */
    bool unsure = s->back != NONE || (both && settled < s->at && settled < quiet_since(s) + FAST_FRAMES);
    pthread_mutex_unlock(&s->lock);
    return unsure;
}

bool ls_fast(LinkSwap *s) {
    pthread_mutex_lock(&s->lock);
    bool fast = fast_now(s);
    pthread_mutex_unlock(&s->lock);
    return fast;
}

/* My frame f starts to speak up out of a silence that is only assumed: asking
 * again, most likely, because the answer is still on its way. Said only once
 * the silence is certain. */
static bool premature(const LinkSwap *s, uint32_t f) {
    if (!s->out[IX(f)].n || s->peer_last == NONE || f < s->base || f < s->lag || f - s->lag < s->heard) return false;
    if (f && s->out[IX(f - 1)].n) return false;
    uint32_t said = last_ev(s->used, f - s->lag + 1);
    return said == NONE || f - s->lag - said > GUESS_LATE;
}

/* Frames: kind, epoch 2, first frame 4, frames 1, messages received 4,
 * first frame resting on a guess 4, then
 * for each frame with a signal: frame - first 1, bytes 2, the bytes. */
#define HEAD 16
int ls_flush(LinkSwap *s, bool waiting, uint8_t *m) {
    int n = 0;
    pthread_mutex_lock(&s->lock);
    if (s->done) {
        m[0] = M_DONE; put16(m + 1, s->epoch); m[3] = (uint8_t)(s->done == 2); n = 4;
        s->done = 0;
    } else if (s->talking) {
        uint32_t end = s->back < s->at ? s->back : s->at;   /* later ones will run again */
        if (end < s->base && s->base <= s->at) end = s->base;
        uint32_t k = s->unsent < end ? s->unsent : end;
        for (uint32_t f = k; f < end; f++) if (premature(s, f)) end = f;
        bool take_back = end < s->told, news = false;
        for (uint32_t f = k; f < end && !news; f++) news = s->out[IX(f)].n > 0;
        if (s->told_unsure && unsure_from(s) == NONE) s->owe = true;
        if (take_back || news || s->owe || end - k >= FLUSH_FRAMES || (waiting && end > k)) {
            uint32_t f = k, first = NONE;
            /* The other may have run on what I said before for these. */
            if (k < s->told) s->most_told = s->most_told > s->told ? s->most_told : s->told;
            if (k < s->most_told) first = k;
            m[0] = M_FRAMES; put16(m + 1, s->epoch); put32(m + 3, k);
            n = HEAD;
            for (; f < end && f - k < 255; f++) {
                const Ev *e = &s->out[IX(f)];
                if (!e->n) continue;
                if (n + 3 + e->n > LS_MAXMSG) break;
                m[n] = (uint8_t)(f - k); put16(m + n + 1, e->n); memcpy(m + n + 3, e->b, e->n);
                n += 3 + e->n;
                if (f < first) first = f;
            }
            m[7] = (uint8_t)(f - k);
            put32(m + 8, s->rx);
            uint32_t unsure = unsure_from(s);
            put32(m + 12, unsure);
            s->told_unsure = unsure != NONE;
            s->tx++;
            if (first != NONE) {
                if (s->nsig == SIGS) { s->nsig--; if (s->sig[s->nsig].frame < first) first = s->sig[s->nsig].frame; }
                s->sig[s->nsig].seq = s->tx; s->sig[s->nsig].frame = first; s->nsig++;
            }
            s->unsent = s->told = f;
            s->owe = false;
        }
    }
    pthread_mutex_unlock(&s->lock);
    return n;
}

void ls_give_up(LinkSwap *s) {
    pthread_mutex_lock(&s->lock);
    if (s->talking) close_epoch(s, 2);
    pthread_mutex_unlock(&s->lock);
}

static void take_frames(LinkSwap *s, const uint8_t *m, int n) {
    uint16_t epoch = (uint16_t)get16(m + 1);
    uint32_t k = get32(m + 3), end = k + m[7], ack = get32(m + 8);
    s->rx++;
    uint32_t unsure = get32(m + 12);
    int keep = 0;
    for (int i = 0; i < s->nsig; i++) if ((int32_t)(s->sig[i].seq - ack) > 0) s->sig[keep++] = s->sig[i];
    s->nsig = keep;
    bool signal = n >= HEAD + 3;
    int16_t newer = (int16_t)(epoch - s->epoch);
    if (!s->talking || newer > 0) {
        if (newer < 0 || !signal) return;
        uint32_t at = k + m[HEAD];
        /* Over here already, but the other had more to say. */
        if (newer == 0 && s->at > at) at = s->at;
        open_epoch(s, epoch, at, newer == 0 ? 1 : 0);
        s->running = false;       /* a frame under way isn't part of it */
    } else if (newer < 0) return;
    if (end + 4 > s->at + RING || k + RING / 2 < s->heard) return;   /* can't happen */
    s->owe |= signal || k < s->heard;
    uint32_t stop = s->at + (s->running ? 1 : 0);
    /* Frames nobody told us about: the other sat them out. */
    uint32_t j = k < s->heard ? k : s->heard;
    if (k > RING / 2 && j < k - RING / 2) j = k - RING / 2;
    for (uint32_t p = k; p < s->at + GUESS_LATE; p++)   /* taken back */
        if (is_moved(s, p) && s->from[IX(p)] >= k) { s->moved[IX(p)] = false; s->guessed[IX(p)] = true; s->in[IX(p)].n = 0; }
    int i = HEAD;
    for (; j < end; j++) {
        Ev now, *e = &s->in[IX(j)];
        now.n = 0;
        if (j >= k && i + 3 <= n && m[i] == j - k) {
            int len = (int)get16(m + i + 1);
            if (len > LS_MAXEV || i + 3 + len > n) break;
            set_ev(&now, m + i + 3, len);
            i += 3 + len;
        }
        bool was_moved = is_moved(s, j);
        if (!was_moved) s->moved[IX(j)] = false;
        uint32_t f = j + s->lag;
        bool ran = f >= s->base && f < stop && f < s->back;
        if (ran) learn(s, j, &now);
        /* Heard already, a little later? */
        if (ran && is_got_it(&now) && !was_moved && !s->used[IX(j)].n) {
            uint32_t p = j + 1;
            while (p <= j + GUESS_LATE && p + s->lag < stop && p + s->lag < s->back && !s->used[IX(p)].n) p++;
            if (p <= j + GUESS_LATE && p + s->lag < stop && p + s->lag < s->back && same_ev(&now, &s->used[IX(p)])) {
                set_ev(&s->in[IX(p)], now.b, now.n);
                s->moved[IX(p)] = true; s->from[IX(p)] = j;
                now.n = 0;
            }
        }
        if (!was_moved) set_ev(e, now.b, now.n);
        else {
            e->n = GOT_IT;   /* with what it sent in this frame itself */
            if (now.n + GOT_IT <= LS_MAXEV) { memcpy(e->b + GOT_IT, now.b, now.n); e->n = (uint16_t)(GOT_IT + now.n); }
        }
        if (ran && !same_ev(e, &s->used[IX(j)])) {
            if (!s->guessed[IX(j)] || e->n) s->back = f;
        }
    }
    s->heard = end;
    s->peer_unsure = unsure;
    s->peer_last = last_ev(s->in, end);
    /* Guesses that did not come true. */
    uint32_t sure = sure_until(s);
    for (uint32_t p = s->base > s->lag ? s->base - s->lag : 0; p < sure && p + s->lag < stop && p + s->lag < s->back; p++) {
        if (p + LS_DEPTH + GUESS_LATE < sure) { p = sure - LS_DEPTH - GUESS_LATE - 1; continue; }
        if (s->guessed[IX(p)] && !s->in[IX(p)].n) {
            s->back = p + s->lag;
            s->answer_after[COUNT_OF(&s->used[IX(p)])] = 0;   /* watch that one first */
        }
    }
}

void ls_receive(LinkSwap *s, const uint8_t *m, int n) {
    if (n < 1) return;
    pthread_mutex_lock(&s->lock);
    if (m[0] == M_FRAMES && n >= HEAD) take_frames(s, m, n);
    else if (m[0] == M_DONE && n >= 4 && s->talking && get16(m + 1) == s->epoch) {
        /* Unless we have said something since that it hasn't heard. */
        bool more = s->nsig > 0;
        for (uint32_t f = s->unsent; f < s->at && !more; f++) more = s->out[IX(f)].n > 0;
        if (m[3] || !more) close_epoch(s, 0);
    }
    pthread_mutex_unlock(&s->lock);
}
