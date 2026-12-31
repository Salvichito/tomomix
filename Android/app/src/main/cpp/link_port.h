/* Port of the iOS LinkPort: keeps two Tamas on two phones stepping
 * together while they talk, so infrared timing survives the network.
 * Each side sends one message per emulated frame while "talking"; a side
 * may run at most `window` frames ahead of what the other has played. */
#ifndef TOMOMIX_LINK_PORT_H
#define TOMOMIX_LINK_PORT_H
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include "link_swap.h"

#define LP_QUEUE 256
/* Bytes of IR events in one frame. iOS sends a frame's events whole, and a
 * P's can put more than 128 in one frame (iPhone console 2026-12-22: up to
 * ~160 B average per frame); at 128 the rest was cut off on receipt, the
 * P's heard a broken call and never answered (Android with iPhone failed
 * every time). 2048 is well above anything seen; memory: 512 KB per port. */
#define LP_MAXEV 2048
#define LP_BURST_END 6

typedef struct {
    pthread_mutex_t lock;
    int refs;                    /* lp_retain / lp_release */
    bool talking;
    uint8_t q[LP_QUEUE][LP_MAXEV];
    int qlen[LP_QUEUE];
    int qhead, qcount;
    uint32_t transmitted;        /* frames in which this Tama sent something, for FriendScreenLogic.kt */
    uint32_t sent, confirmed_by_peer, played, played_reported;
    int quiet, peer_quiet;
    bool played_events_this_frame;
    uint32_t window;
    /* Two toys on this phone (LP_RUSH; iOS LinkPort.rush): while signals go
     * back and forth without a pause, the engines run as fast as they can.
     * They keep in step anyway, so the toys notice nothing. `said`, `heard`:
     * one bit a frame, the newest lowest. */
    bool rush, rushing;
    uint64_t said, heard;
    bool plain;                  /* the m!x passes a Meets's bare bytes (ios_mix_link_plain; iOS LinkPort.bareBytes) */
    bool closed;                 /* for good: nothing waits for it any more */
    /* Burst mode (window 0, the Digimon; iOS LinkPort.burstsOnly): no
     * lockstep. Each side runs freely and plays the other's frames as they
     * come, skipping quiet ones it is behind on, and only holds still in
     * the middle of the other's transmission, so a burst is always played
     * back whole, frame after frame. A burst ends after LP_BURST_END
     * frames without events: longer than any pause inside a Digimon
     * packet (its 64 ms opening pulse is the longest). */
    bool bursts;
    bool in_burst;
    int burst_quiet;  /* quiet frames played since the burst's last event */
    /* Turn mode (window < 0 at lp_init, P's with P's; iOS
     * LinkPort.takesTurns): the Tama that has just finished transmitting
     * "follows" -- plays the other's frames one per frame, holding still
     * when the next hasn't arrived, starting from the frame in which the
     * other saw the end of its transmission -- while the other "leads" at
     * full speed. Roles swap each time one side finishes transmitting, so
     * a round trip is paid once per turn instead of once per frame, and
     * the follower still hears every answer at exactly the moment of its
     * own time it was sent. */
    bool turns, leader, prev_tx, prev_played_ev;
    bool peer_holds;             /* the other waits too, and has played all we sent (see lp_next_step) */
    uint32_t align_min;          /* follower: skip quiet peer frames sent before the peer saw this many of ours */
    /* Quick connection (window LP_SWAP, iOS LinkPort.swap): link_swap.h does
     * all of it, and none of the above is used. */
    LinkSwap *swap;
    uint32_t qp[LP_QUEUE];       /* per queued frame: how many of our frames the peer had played */
} LinkPort;

/* Outgoing message buffer (filled by the calls below, sent by the caller). */
typedef struct { uint8_t b[LP_MAXEV + 8]; int n; } LpMsg;

#define LP_SWAP (-2)
#define LP_PLAIN (-3)            /* turn mode for an m!x with a Meets: see LinkPort.plain */
#define LP_RUSH 256              /* added to a window above 0: see LinkPort.rush */
/* window LP_SWAP = quick connection (link_quick.c runs it), 0 = burst mode (see LinkPort.bursts), -1 = turn mode (LinkPort.turns). */
void lp_init(LinkPort *p, int window);
/* One port per connection, not per engine: frame counts in messages are
 * absolute, so the port must start with the connection (a new partner
 * counts from 0) and outlive the engine, which is stopped and made again
 * whenever the app or the page leaves the screen. It goes on receiving
 * meanwhile. Counted: the connection (LinkPort.kt) and the engine each hold
 * one reference. lp_new returns the first. */
LinkPort *lp_new(int window);
void lp_retain(LinkPort *p);
void lp_release(LinkPort *p);
/* 1: run this frame with events in out (len in *n); 0: wait. *confirm gets a
 * message to send (n = 0 if none). */
int  lp_next_step(LinkPort *p, uint8_t *out, int *n, LpMsg *confirm);
void lp_finish_frame(LinkPort *p, const uint8_t *events, int n, LpMsg *msg);
void lp_give_up(LinkPort *p, LpMsg *msg);
/* The connection is over. An engine that still holds the port runs on alone,
 * whatever is still on its way. */
void lp_close(LinkPort *p);
bool lp_rushing(LinkPort *p);
void lp_receive(LinkPort *p, const uint8_t *m, int n, LpMsg *reply);
#endif
