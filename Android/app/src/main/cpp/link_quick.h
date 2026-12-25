/* Runs a toy through a quick connection (LinkPort.swap, link_swap.h): makes
 * and puts back the copies, and runs frames back to back while the two talk.
 * iOS: LinkPort.QuickRun. */
#ifndef TOMOMIX_LINK_QUICK_H
#define TOMOMIX_LINK_QUICK_H
#include "host.h"

typedef void (*QuickSend)(void *to, const uint8_t *msg, int n);
/* One screen frame's worth. False: nothing could run, the other side must
 * answer first; ask again in a moment. */
bool quick_tick(Eng *e, LinkPort *p, uint8_t mask, bool *called, bool *clock_set, QuickSend send, void *to);
/* The other side doesn't answer: go on alone. */
void quick_give_up(LinkPort *p, QuickSend send, void *to);
/* No copies needed any more (live thread, or once it has stopped). */
void quick_end(Eng *e);
#endif
