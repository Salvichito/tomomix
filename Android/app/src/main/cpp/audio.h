/* Sound out through AAudio. The stream only runs while there is something
 * to hear (a tone, a press in the last 2 s, or a recording): an idle Tama
 * keeps the audio hardware asleep, same rule as the iOS engine. */
#ifndef TOMOMIX_AUDIO_H
#define TOMOMIX_AUDIO_H
#include <stdbool.h>
#include <stdint.h>
struct Eng;
typedef struct Audio Audio;
Audio *audio_open(struct Eng *e);          /* NULL if no output (silent fallback) */
int    audio_sample_rate(Audio *a);
void   audio_tick(Audio *a, bool buttons_down);
bool   audio_wanted(Audio *a);
void   audio_close(Audio *a);
void   audio_set_volume(float v);            /* 0..1, app-wide */
/* Recording: while on, every rendered sample is also copied out. */
void   audio_set_recording(Audio *a, bool on);
uint32_t audio_take_recorded(Audio *a, int16_t *out, uint32_t max);
#endif
