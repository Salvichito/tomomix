/* Port of the iOS InputController: turns screen-button touches into a
 * button mask the firmware can actually see. A quick tap is held for at
 * least a minimum time; taps that arrive while a press is still being held
 * are queued (up to 2) instead of lost. */
#ifndef TOMOMIX_INPUT_H
#define TOMOMIX_INPUT_H
#include <stdint.h>
#include <pthread.h>

#define BTN_COUNT 8 /* A B C tap K10 K11 K12 K13 */

typedef struct {
    pthread_mutex_t lock;
    int64_t min_hold_ms, gap_ms;
    int64_t hold_override_ms[BTN_COUNT]; /* 0 = none */
    uint8_t ack_buttons;
    int64_t ack_floor_ms, ack_cap_ms;
    int64_t ack_start_ms[BTN_COUNT];
    uint8_t awaiting_ack;
    uint8_t held;
    int64_t hold_until_ms[BTN_COUNT];
    int queued[BTN_COUNT];
    int64_t hurried_hold_ms;             /* 0 = off, see input_set_fast_taps */
    int64_t hold_start_ms[BTN_COUNT];
    int64_t up_at_ms[BTN_COUNT];
    uint8_t last_mask;
} InputCtl;

void input_init(InputCtl *in);
void input_set_timing(InputCtl *in, int64_t min_hold_ms, int64_t gap_ms);
void input_set_hold_override(InputCtl *in, int button, int64_t ms);
/* Fast tapping: once the next tap of the same button is waiting, the one
 * being held may end after this long, and only one tap waits (as iOS's
 * InputController.setFastTaps). */
void input_set_fast_taps(InputCtl *in, int64_t hurried_hold_ms);
void input_set_ack_hold(InputCtl *in, uint8_t buttons, int64_t floor_ms, int64_t cap_ms);
void input_acknowledge(InputCtl *in);
void input_press(InputCtl *in, int button);
void input_release(InputCtl *in, int button);
uint8_t input_mask(InputCtl *in);
#endif
