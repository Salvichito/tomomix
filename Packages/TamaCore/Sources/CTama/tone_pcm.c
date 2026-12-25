/* iOS port: new file, see tone_pcm.h. */
#include "tone_pcm.h"

#include <pthread.h>
#include <stdlib.h>

#define FRAME_SECS (1.0 / 60.0)
/* How far playback runs behind the emulator: three frames, enough for the
 * uneven rhythm of both threads. */
#define LAG_SECS   0.05
/* Further behind than this (the audio engine was asleep, or stalled) and
 * playback jumps forward. */
#define MAX_LAG_SECS 0.4
/* Playback may have fallen behind for good, by a note waiting for the audio
 * engine to start or by the two clocks drifting apart. That is made up for in
 * a silence at least this long, so the rests inside a tune keep their length. */
#define REST_SECS  0.25
#define N_CHANGES  1024u

typedef struct { double at; float hz; bool on; } Change;

struct TonePcm {
    pthread_mutex_t lock;
    Change change[N_CHANGES];
    unsigned w, r;
    double made;          /* sound exists up to here (emulator thread) */
    double played;        /* and was played up to here (audio thread) */
    double silent_since;
    double phase;
    float hz;
    bool on;
    bool filling;         /* ran dry: wait until enough is ready again */
};

TonePcm *tone_pcm_new(void)
{
    TonePcm *t = calloc(1, sizeof *t);
    if (t) {
        pthread_mutex_init(&t->lock, NULL);
        t->filling = true;
    }
    return t;
}

void tone_pcm_free(TonePcm *t)
{
    if (!t) return;
    pthread_mutex_destroy(&t->lock);
    free(t);
}

static void take_change(TonePcm *t)
{
    const Change *c = &t->change[t->r++ % N_CHANGES];
    if (t->on && !c->on) t->silent_since = c->at;
    t->on = c->on;
    t->hz = c->hz;
}

static void skip_to(TonePcm *t, double at)
{
    while (t->r != t->w && t->change[t->r % N_CHANGES].at <= at) take_change(t);
    if (at > t->played) t->played = at;
}

void tone_pcm_change(TonePcm *t, double at, bool on, float hz)
{
    if (at < 0) at = 0;
    if (at > 1) at = 1;
    pthread_mutex_lock(&t->lock);
    if (t->w - t->r == N_CHANGES) take_change(t);
    t->change[t->w++ % N_CHANGES] = (Change){ t->made + at * FRAME_SECS, hz, on };
    pthread_mutex_unlock(&t->lock);
}

void tone_pcm_end_frame(TonePcm *t)
{
    tone_pcm_advance(t, FRAME_SECS);
}

void tone_pcm_advance(TonePcm *t, double secs)
{
    pthread_mutex_lock(&t->lock);
    t->made += secs;
    if (t->made - t->played > MAX_LAG_SECS) skip_to(t, t->made - MAX_LAG_SECS);
    pthread_mutex_unlock(&t->lock);
}

bool tone_pcm_busy(TonePcm *t)
{
    pthread_mutex_lock(&t->lock);
    bool busy = t->on || t->r != t->w;
    pthread_mutex_unlock(&t->lock);
    return busy;
}

/* Shortens the wait to `lag` during silence, never past the next note. */
static void close_gap(TonePcm *t, double lag)
{
    double to = t->made - lag;
    if (t->r != t->w && t->change[t->r % N_CHANGES].at < to) to = t->change[t->r % N_CHANGES].at;
    if (to > t->played) t->played = to;
}

/* How much an edge of the square bends the sample `t` (in turns) after or
 * before it: a PolyBLEP. Plain samples of a square can only change on a sample,
 * so the edges jitter, heard as a faint rough sound under the note that isn't in
 * tune with it. The same as in ios_t18_compat.c and ios_v3_compat.c. */
static double edge(double t, double turn)
{
    if (t < turn) { t /= turn; return t + t - t * t - 1; }
    if (t > 1 - turn) { t = (t - 1) / turn; return t * t + t + t + 1; }
    return 0;
}

static int16_t square(double phase, double turn)
{
    double level = phase < 0.5 ? 1 : -1;
    if (turn < 0.25) level += edge(phase, turn) - edge(phase < 0.5 ? phase + 0.5 : phase - 0.5, turn);
    return (int16_t)(level * 32767);
}

void tone_pcm_pull(TonePcm *t, int16_t *out, uint32_t n, double rate, bool restarted)
{
    pthread_mutex_lock(&t->lock);
    const double step = 1.0 / rate;
    /* A chunk longer than the usual wait would run dry every time. */
    double lag = n * step + 2 * FRAME_SECS;
    if (lag < LAG_SECS) lag = LAG_SECS;
    if (!t->on && (restarted || t->played - t->silent_since > REST_SECS)) {
        if (t->made - t->played > lag + FRAME_SECS) close_gap(t, lag);
        else if (t->made - t->played < lag / 2) t->filling = true;
    }
    if (t->filling && t->made - t->played >= lag) t->filling = false;

    uint32_t i = 0;
    while (i < n && !t->filling) {
        if (t->played >= t->made) { t->filling = true; break; }
        while (t->r != t->w && t->change[t->r % N_CHANGES].at <= t->played) take_change(t);
        double until = t->made;
        if (t->r != t->w && t->change[t->r % N_CHANGES].at < until) until = t->change[t->r % N_CHANGES].at;
        bool sounding = t->on && t->hz >= 20 && t->hz <= 20000;
        double turn = sounding ? t->hz * step : 0;
        do {
            out[i++] = sounding ? square(t->phase, turn) : 0;
            t->phase += turn;
            if (t->phase >= 1.0) t->phase -= 1.0;
            t->played += step;
        } while (i < n && t->played < until);
        if (!sounding) t->phase = 0;
    }
    pthread_mutex_unlock(&t->lock);
    while (i < n) out[i++] = 0;
}
