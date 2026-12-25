#include "call_detect.h"

bool call_detect_edge(CallDetect *c, bool tone_on, float f, double t) {
    bool was = c->tone_was_on;
    c->tone_was_on = tone_on;
    if (!tone_on || was) return false;
    /* The melody goes back to its first note after the second, so one is always
     * left waiting: too old, it must not swallow the next call's first note. */
    if (!c->waiting_second || t - c->since >= 0.5) {
        c->waiting_second = f >= 1330 && f <= 1460;
        c->since = t;
        return false;
    }
    if (!(f >= 1120 && f <= 1230)) return false;
    c->waiting_second = false;
    if (c->raised_once && t - c->last_raised < 2.0) return false;
    c->raised_once = true;
    c->last_raised = t;
    return true;
}
