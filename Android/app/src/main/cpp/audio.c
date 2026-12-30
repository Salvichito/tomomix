#include "audio.h"
#include "host.h"
#include <aaudio/AAudio.h>
#include <math.h>
#include <android/log.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "TomoAudio", __VA_ARGS__)
#define IDLE_NS 2000000000LL
#define REC_CAP (48000 * 4)

/* The slider -> amplitude mapping: the same VolumeCurve as iOS
 * (AudioOutput.swift, which explains the numbers); change both together.
 * Linear in dB over 40 dB below a top of 0.045 (a full-on piezo tone at
 * about -27 dBFS, an ordinary app level), bending into silence at 0. */
#define VOL_REF 0.045f
#define VOL_RANGE_DB 40.0f
static _Atomic float g_amp = VOL_REF;
void audio_set_volume(float v) {
    v = v < 0 ? 0 : v > 1 ? 1 : v;
    float top = powf(10.f, VOL_RANGE_DB / 20.f);
    atomic_store(&g_amp, VOL_REF * (powf(10.f, VOL_RANGE_DB * v / 20.f) - 1.f) / (top - 1.f));
}

/* Per-core loudness trims (VolumeCurve.Trim on iOS), measured from each
 * synth's own full-scale level: V3/T18 draw their square 2 dB under the
 * plain tone, the J2ME MIDI synth 13-16 dB under. m!x and Pix are brought to
 * the V3's square in their C bridges; Smart's sampled sounds get the last
 * 10 dB here, in float, so they can't clip (see ios_smart_compat.c). */
static float core_trim(int family) {
    switch (family) {
    case FAM_V3: case FAM_T18: case FAM_MIX: case FAM_PIX: return 1.26f;   /* +2 dB */
    case FAM_SMART: return 4.0f;               /* +12 dB */
    case FAM_J2ME: return 5.0f;                /* +14 dB */
    default: return 1.0f;
    }
}

struct Audio {
    Eng *e;
    AAudioStream *stream;
    int rate;
    double phase;
    atomic_bool restarted;
    atomic_bool playing;
    atomic_bool need_reopen;
    int64_t last_activity;
    bool wanted;
    /* recording ring (single producer: audio callback; single consumer) */
    atomic_bool recording;
    int16_t *rec;
    atomic_uint rec_w, rec_r;
    int16_t pcm[4096];
};

static int64_t mono_ns(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void rec_push(Audio *a, const float *s, int n) {
    if (!atomic_load(&a->recording)) return;
    unsigned w = atomic_load(&a->rec_w), r = atomic_load(&a->rec_r);
    for (int i = 0; i < n; i++) {
        if (w - r >= REC_CAP) break;
        float v = s[i] * 32767.f;
        a->rec[w % REC_CAP] = (int16_t)(v > 32767 ? 32767 : v < -32768 ? -32768 : v);
        w++;
    }
    atomic_store(&a->rec_w, w);
}

static aaudio_data_callback_result_t on_data(AAudioStream *s, void *user, void *data, int32_t n) {
    Audio *a = user;
    use_core(a->e);
    float *out = data;
    float amp = a->e->muted || a->e->hush || a->e->quiet ? 0 : atomic_load(&g_amp) * core_trim(a->e->family);
    const FamOps *ops = fam_ops(a->e->family);
    if (a->e->sound_pcm && ops->pcm) {
        bool restarted = atomic_exchange(&a->restarted, false);
        int done = 0;
        while (done < n) {
            int k = n - done; if (k > 4096) k = 4096;
            ops->pcm(a->e, a->pcm, (uint32_t)k, restarted && done == 0);
            float scale = amp / 32768.f;
            for (int i = 0; i < k; i++) out[done + i] = a->pcm[i] * scale;
            done += k;
        }
    } else {
        bool on = false; float hz = 0;
        if (ops->tone) ops->tone(a->e, &on, &hz);
        double ph = a->phase;
        for (int i = 0; i < n; i++) {
            float v = 0;
            if (on && hz > 0 && amp > 0) {
                v = ph < 0.5 ? amp : -amp;
                ph += hz / a->rate;
                if (ph >= 1.0) ph -= 1.0;
            }
            out[i] = v;
        }
        a->phase = ph;
    }
    rec_push(a, out, n);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void on_error(AAudioStream *s, void *user, aaudio_result_t err) {
    Audio *a = user;
    atomic_store(&a->need_reopen, true); /* e.g. headphones unplugged */
}

static bool open_stream(Audio *a) {
    AAudioStreamBuilder *b;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(b, 1);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setContentType(b, AAUDIO_CONTENT_TYPE_SONIFICATION);
    if (a->rate > 0) AAudioStreamBuilder_setSampleRate(b, a->rate);
    AAudioStreamBuilder_setDataCallback(b, on_data, a);
    AAudioStreamBuilder_setErrorCallback(b, on_error, a);
    aaudio_result_t r = AAudioStreamBuilder_openStream(b, &a->stream);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) { a->stream = NULL; LOG("open failed %d", r); return false; }
    a->rate = AAudioStream_getSampleRate(a->stream);
    return true;
}

Audio *audio_open(Eng *e) {
    Audio *a = calloc(1, sizeof *a);
    a->e = e;
    a->rec = calloc(REC_CAP, sizeof(int16_t));
    if (!open_stream(a)) a->rate = 48000; /* keep going silently */
    a->last_activity = mono_ns();
    return a;
}

int audio_sample_rate(Audio *a) { return a ? a->rate : 48000; }

static void set_playing(Audio *a, bool on) {
    if (!a->stream) return;
    if (on && !atomic_load(&a->playing)) {
        atomic_store(&a->restarted, true);
        if (AAudioStream_requestStart(a->stream) == AAUDIO_OK) atomic_store(&a->playing, true);
    } else if (!on && atomic_load(&a->playing)) {
        AAudioStream_requestPause(a->stream);
        atomic_store(&a->playing, false);
    }
}

void audio_tick(Audio *a, bool buttons_down) {
    if (!a) return;
    if (atomic_exchange(&a->need_reopen, false)) {
        if (a->stream) { AAudioStream_close(a->stream); a->stream = NULL; }
        atomic_store(&a->playing, false);
        a->rate = 0;
        open_stream(a);
    }
    const FamOps *ops = fam_ops(a->e->family);
    bool silent = a->e->muted || a->e->quiet;
    bool active = buttons_down && !silent;
    if (!active && !silent) {
        if (a->e->sound_pcm && ops->sound_busy) active = ops->sound_busy(a->e);
        else if (ops->tone) { bool on = false; float hz; ops->tone(a->e, &on, &hz); active = on; }
    }
    int64_t now = mono_ns();
    if (active) a->last_activity = now;
    bool wanted = atomic_load(&a->recording) || now - a->last_activity < IDLE_NS;
    a->wanted = wanted;
    set_playing(a, wanted);
}

bool audio_wanted(Audio *a) { return a && a->wanted; }

void audio_close(Audio *a) {
    if (!a) return;
    if (a->stream) { AAudioStream_requestStop(a->stream); AAudioStream_close(a->stream); }
    free(a->rec);
    free(a);
}

void audio_set_recording(Audio *a, bool on) {
    if (!a) return;
    atomic_store(&a->rec_r, atomic_load(&a->rec_w));
    atomic_store(&a->recording, on);
}

uint32_t audio_take_recorded(Audio *a, int16_t *out, uint32_t max) {
    if (!a) return 0;
    unsigned r = atomic_load(&a->rec_r), w = atomic_load(&a->rec_w);
    uint32_t n = 0;
    while (r != w && n < max) { out[n++] = a->rec[r % REC_CAP]; r++; }
    atomic_store(&a->rec_r, r);
    return n;
}
