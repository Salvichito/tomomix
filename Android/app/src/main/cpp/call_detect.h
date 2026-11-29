/* Port of the iOS CallDetector: the colour Tamas' "calling" melody is a
 * ~1400 Hz note followed within 0.5 s by a ~1175 Hz one. */
#ifndef TOMOMIX_CALL_DETECT_H
#define TOMOMIX_CALL_DETECT_H
#include <stdbool.h>
typedef struct {
    bool waiting_second;
    double since;
    bool tone_was_on;
    bool raised_once;
    double last_raised;
} CallDetect;
bool call_detect_edge(CallDetect *c, bool tone_on, float freq, double emu_secs);
#endif
