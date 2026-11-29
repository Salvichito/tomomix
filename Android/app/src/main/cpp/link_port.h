/* Port of the iOS LinkPort: keeps two Tamas on two phones stepping
 * together while they talk, so infrared timing survives the network.
 * Each side sends one message per emulated frame while "talking"; a side
 * may run at most `window` frames ahead of what the other has played. */
#ifndef TOMOMIX_LINK_PORT_H
#define TOMOMIX_LINK_PORT_H
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>

#define LP_QUEUE 256
#define LP_MAXEV 128

typedef struct {
    pthread_mutex_t lock;
    bool talking;
    uint8_t q[LP_QUEUE][LP_MAXEV];
    int qlen[LP_QUEUE];
    int qhead, qcount;
    uint32_t sent, confirmed_by_peer, played, played_reported;
    int quiet, peer_quiet;
    bool played_events_this_frame;
    uint32_t window;
} LinkPort;

/* Outgoing message buffer (filled by the calls below, sent by the caller). */
typedef struct { uint8_t b[LP_MAXEV + 8]; int n; } LpMsg;

void lp_init(LinkPort *p, uint32_t window);
/* 1: run this frame with events in out (len in *n); 0: wait. *confirm gets a
 * message to send (n = 0 if none). */
int  lp_next_step(LinkPort *p, uint8_t *out, int *n, LpMsg *confirm);
void lp_finish_frame(LinkPort *p, const uint8_t *events, int n, LpMsg *msg);
void lp_give_up(LinkPort *p, LpMsg *msg);
void lp_receive(LinkPort *p, const uint8_t *m, int n, LpMsg *reply);
#endif
