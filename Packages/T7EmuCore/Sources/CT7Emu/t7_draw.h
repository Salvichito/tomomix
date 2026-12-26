/* t7_draw.h - the toy's own drawing loops, done natively (iOS port, see t7_draw.c). */
#ifndef T7_DRAW_H
#define T7_DRAW_H
#include <stdbool.h>
#include <stdint.h>

typedef struct { uint32_t pc, a, x, y, s, nz, fc, fv; } t7_draw_regs;

extern uint8_t g_t7_draw_at[0x4000];
void t7_draw_check(void);                                   /* after the static ROM is loaded */
/* pc is at a loop g_t7_draw_at knows and D is clear: runs whole passes of it, at most `room` cycles. Returns the
 * cycles passed; 0 if it did nothing. `cyc`: cycles into this run. `quiet`: the sound hardware is off. */
uint32_t t7_draw_run(t7_draw_regs *r, uint32_t room, uint32_t cyc, bool quiet);
extern uint8_t g_t7_main_seen;                              /* clear at the start of a run and when an IRQ is taken */

#endif
