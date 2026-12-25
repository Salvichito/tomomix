/* Tomomix: the quick way to connect two toys over the internet.
 *
 * Stepping together (LinkPort's lockstep) waits for the other phone on every
 * frame, a round trip each: 22 s of iD L talk took over two minutes at 40 ms.
 * But nearly all frames carry nothing. Here each side goes on without
 * waiting, taking it that the other says nothing, and keeps a copy of its toy
 * from before every frame. When something does arrive for a frame that has
 * already run, the toy goes back to that frame and runs it again having heard
 * it. The toys so hear every signal at the same moment of their own time as
 * in the lockstep at no delay at all; only a change of speaker costs a round
 * trip, and most of those can be guessed (link_swap.c, "Guessed answers").
 *
 * With that, nothing ties the talk to real time either: once both have
 * spoken, the frames run as fast as the phone can (ls_fast).
 *
 * This file only does the bookkeeping; the engine makes and puts back the
 * copies ("slots"). Both apps use it (iOS LinkPort, Android link_port.c), and
 * only when both sides' hello says so.
 *
 * Frames are numbered from the first signal of a conversation (an "epoch").
 * Whoever spoke first hears in frame f what the other sent in its f - 1, and
 * the other hears in f what was sent in f, so an answer takes one frame, as
 * in the lockstep: with two, the iD L gives up. A message holds a run
 * of frames, and replaces everything the sender had said from there on.
 * Messages must arrive whole and in order. */
#ifndef LINK_SWAP_H
#define LINK_SWAP_H
#include <stdbool.h>
#include <stdint.h>

#define LS_DEPTH 96              /* frames a side may run ahead of what is settled */
#define LS_SLOTS 97              /* LS_DEPTH + 1; a plain number, for Swift */
#define LS_MAXEV 2048            /* bytes of signal in one frame */
#define LS_MAXMSG 8192

typedef struct LinkSwap LinkSwap;

typedef struct {
    bool run;        /* false: nothing to do yet, ask again shortly */
    bool again;      /* this frame ran before, so it was seen and heard already */
    bool fresh;      /* a new conversation: throw away all copies of the last one */
    int  load;       /* first put this copy back; -1: none */
    int  save;       /* then copy the toy here; -1: no conversation, copies not needed */
    uint32_t frame;  /* the frame about to run, also when going back to it */
    uint32_t floor;  /* no frame before this will be gone back to */
    uint8_t buttons; /* what to hold down in it */
    int  n;          /* bytes heard, in `in` */
} LsStep;

LinkSwap *ls_new(void);
void ls_free(LinkSwap *s);
/* An engine takes over: copies made by the one before it are gone. */
void ls_attach(LinkSwap *s);
/* Before a frame. `buttons`: held now (a frame that runs again gets what it
 * had the first time). `in` has room for LS_MAXEV bytes. */
void ls_next(LinkSwap *s, uint8_t buttons, uint8_t *in, LsStep *step);
/* After it, with what the toy sent. */
void ls_end(LinkSwap *s, const uint8_t *out, int n);
/* Both have spoken lately: run frames back to back, without the sound. */
bool ls_fast(LinkSwap *s);
/* What the toy shows, and plays, may still be taken back (a "failed" while
 * the answer is on its way): keep the last picture. */
bool ls_unsure(LinkSwap *s);
/* The message to send now, 0 if none; call it after running frames and
 * while waiting (`waiting`) until it gives 0. `msg` has room for LS_MAXMSG. */
int  ls_flush(LinkSwap *s, bool waiting, uint8_t *msg);
/* The other one doesn't answer: go on alone. Then flush. */
void ls_give_up(LinkSwap *s);
/* From the network. */
void ls_receive(LinkSwap *s, const uint8_t *msg, int n);
#endif
