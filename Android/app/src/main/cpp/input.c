#include "input.h"
#include <string.h>
#include <time.h>

#define MAX_QUEUED 2

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

void input_init(InputCtl *in) {
    memset(in, 0, sizeof *in);
    pthread_mutex_init(&in->lock, NULL);
    in->min_hold_ms = 60;
    in->gap_ms = 25;
}

void input_set_timing(InputCtl *in, int64_t min_hold_ms, int64_t gap_ms) {
    pthread_mutex_lock(&in->lock);
    in->min_hold_ms = min_hold_ms;
    in->gap_ms = gap_ms;
    memset(in->hold_override_ms, 0, sizeof in->hold_override_ms);
    pthread_mutex_unlock(&in->lock);
}

void input_set_hold_override(InputCtl *in, int button, int64_t ms) {
    if (button < 0 || button >= BTN_COUNT) return;
    pthread_mutex_lock(&in->lock);
    in->hold_override_ms[button] = ms;
    pthread_mutex_unlock(&in->lock);
}

void input_set_fast_taps(InputCtl *in, int64_t hurried_hold_ms) {
    pthread_mutex_lock(&in->lock);
    in->hurried_hold_ms = hurried_hold_ms;
    pthread_mutex_unlock(&in->lock);
}

void input_set_ack_hold(InputCtl *in, uint8_t buttons, int64_t floor_ms, int64_t cap_ms) {
    pthread_mutex_lock(&in->lock);
    in->ack_buttons = buttons;
    in->ack_floor_ms = floor_ms;
    in->ack_cap_ms = cap_ms;
    in->awaiting_ack = 0;
    pthread_mutex_unlock(&in->lock);
}

static int64_t min_hold(InputCtl *in, int i) {
    return in->hold_override_ms[i] ? in->hold_override_ms[i] : in->min_hold_ms;
}

static void begin_hold(InputCtl *in, int i, int64_t now) {
    in->hold_start_ms[i] = now;
    if (in->ack_buttons & (1 << i)) {
        in->hold_until_ms[i] = now + in->ack_cap_ms;
        in->ack_start_ms[i] = now;
        in->awaiting_ack |= (uint8_t)(1 << i);
    } else {
        in->hold_until_ms[i] = now + min_hold(in, i);
    }
}

/* The firmware beeped: buttons held "until acknowledged" may now let go
 * (but not before their floor). */
void input_acknowledge(InputCtl *in) {
    pthread_mutex_lock(&in->lock);
    if (in->awaiting_ack) {
        int64_t now = now_ms();
        for (int i = 0; i < BTN_COUNT; i++) {
            if (in->awaiting_ack & (1 << i)) {
                int64_t f = in->ack_start_ms[i] + in->ack_floor_ms;
                in->hold_until_ms[i] = f > now ? f : now;
            }
        }
        in->awaiting_ack = 0;
    }
    pthread_mutex_unlock(&in->lock);
}

void input_press(InputCtl *in, int i) {
    if (i < 0 || i >= BTN_COUNT) return;
    pthread_mutex_lock(&in->lock);
    int64_t now = now_ms();
    if (in->hold_until_ms[i] > now || now < in->up_at_ms[i] + in->gap_ms) {
        if (in->queued[i] < (in->hurried_hold_ms ? 1 : MAX_QUEUED)) in->queued[i]++;
        int64_t early = in->hold_start_ms[i] + in->hurried_hold_ms;
        if (in->hurried_hold_ms && in->hold_until_ms[i] > early) in->hold_until_ms[i] = early;
    } else {
        in->held |= (uint8_t)(1 << i);
        begin_hold(in, i, now);
    }
    pthread_mutex_unlock(&in->lock);
}

void input_release(InputCtl *in, int i) {
    if (i < 0 || i >= BTN_COUNT) return;
    pthread_mutex_lock(&in->lock);
    in->held &= (uint8_t)~(1 << i);
    pthread_mutex_unlock(&in->lock);
}

uint8_t input_mask(InputCtl *in) {
    pthread_mutex_lock(&in->lock);
    int64_t now = now_ms();
    uint8_t mask = in->held;
    for (int i = 0; i < BTN_COUNT; i++) {
        if (in->hold_until_ms[i] > now) {
            mask |= (uint8_t)(1 << i);
        } else if (in->queued[i] > 0 && !(mask & (1 << i)) && !(in->last_mask & (1 << i))
                   && now >= in->up_at_ms[i] + in->gap_ms) {
            in->queued[i]--;
            begin_hold(in, i, now);
            mask |= (uint8_t)(1 << i);
        }
    }
    uint8_t went_up = in->last_mask & (uint8_t)~mask;
    in->awaiting_ack &= mask;
    for (int i = 0; i < BTN_COUNT; i++)
        if (went_up & (1 << i)) in->up_at_ms[i] = now;
    in->last_mask = mask;
    pthread_mutex_unlock(&in->lock);
    return mask;
}
