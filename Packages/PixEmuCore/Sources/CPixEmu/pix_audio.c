#include "two_copies.h" /* first: two of these toys can run at once */
// The toy's sound: a port of pixhw.Speaker (README "Sound"). The firmware plays a note by programming timer 6; PWM
// channel 1 drives the speaker as a square wave. Writes to timer 6 that change the wave are noted as events (a few per
// note, nothing per instruction); pix_audio() turns them into samples when the host asks.
//
// A sample is the pin's mean level over the sample's cycles, less the wave's own mean (see sample() for the Tomomix
// change to an even square). pixhw.Speaker used AMP 16000 and the real pulse width.
#include <math.h>
#include <string.h>
#include "pix_internal.h"

#define T6 0x40006000u
#define CH 1                    // the PWM channel the speaker hangs on

void snd_reset(void) {          // power-up: a new Speaker (what it had not given out is gone, as in the reference)
    Sound *s = &M.snd;
    s->on = s->cur_on = 0;
    s->pos = 0;
    s->head = s->count = 0;
}

static void push(uint64_t t, int on, uint64_t P, uint64_t S, uint64_t Z);

// pixhw.Speaker.write, after the timer has taken the write. v as written, was_running = +0 bit 0 before it.
void snd_timer6_write(uint32_t off, uint32_t v, int was_running) {
    Sound *s = &M.snd;
    if (off != 0 && off != 8 && off != 0x14 && off != 0x18 + 4 * CH && off != 0x24 && off != 0x34) return;
    uint64_t now = arm_cycles(), zero = s->on ? s->Z : now;
    if (off == 0 && ((v & 2) || ((v & 1) && !was_running))) zero = now;     // the count starts again from 0
    uint64_t k = (uint64_t)io_get(T6 + 8) + 1;
    uint64_t period = io_get(T6 + 0x24) * k, sw = io_get(T6 + 0x18 + 4 * CH) * k;
    int on = (io_get(T6) & 1) && (io_get(T6 + 0x34) & (1u << CH)) && period;
    if (sw > period) sw = period;
    if (on == s->on && (!on || (period == s->P && sw == s->S && zero == s->Z))) return;
    if (on && (!s->on || s->P != period || s->S != sw)) s->notes++;
    s->on = on; s->P = on ? period : 0; s->S = on ? sw : 0; s->Z = on ? zero : 0;
    push(now, on, s->P, s->S, s->Z);
}

// ---------------------------------------------------------------- turning events into samples

static uint64_t rate(void) { return M.audio_rate; }

// Tomomix: another rate from here on (the phone's own); the position is converted as in pix_state_load.
void snd_set_rate(uint32_t rate) {
    uint64_t r0 = M.audio_rate, r1 = rate;
    if (!r0 || !r1 || r0 == r1) return;
    M.snd.pos = M.snd.pos / r0 * r1 + M.snd.pos % r0 * r1 / r0;
    M.snd.silence = M.snd.silence * r1 / r0;
    M.audio_rate = rate;
}

static void apply(const SndEvent *e) {
    Sound *s = &M.snd;
    s->cur_on = e->on; s->cP = e->P; s->cS = e->S; s->cZ = e->Z;
}

// Cycles the pin has been high from the wave's zero up to x (Speaker._high). The position of the last call (its whole
// periods n and the rest r) is kept: a sample's start is the last sample's end, and its end is less than a period on as
// a rule, so a sounding sample takes no division here (one only when the wave or the position jumps). Exact either way.
static struct { uint64_t P, S, Z, x, n, r; int ok; } hc;
static uint64_t high(uint64_t P, uint64_t S, uint64_t Z, uint64_t x) {
    uint64_t n, r;
    if (hc.ok && hc.P == P && hc.S == S && hc.Z == Z && x >= hc.x && x - hc.x < P) {
        n = hc.n; r = hc.r + (x - hc.x);
        if (r >= P) { r -= P; n++; }
    } else {
        uint64_t d = x - Z; n = d / P; r = d - n * P;
    }
    hc.P = P; hc.S = S; hc.Z = Z; hc.x = x; hc.n = n; hc.r = r; hc.ok = 1;
    return n * (P - S) + (r > S ? r - S : 0);
}

// The sample from cycle b0 to b1 (cps = its length as Speaker.take sees it). Moves through the events in it.
// Tomomix change (Dec 2026): the firmware drives the speaker with a narrow pulse (about 10% high). Played as-is that is
// a thin, nasal "trumpet" and 10-15 dB quieter than the other colour devices; the real piezo rounds it into a beep. So
// the pin is played as an even (50%) square at the note's pitch, BEEP_AMP loud at the toy's usual pulse width and
// quieter for narrower pulses (a pulse's fundamental goes as sin(pi x width)), so a smaller width still plays softer.
#define BEEP_AMP 26000.0f       // the same full level as the V3 core's square
#define BEEP_REF 0.30901699f    // sin(pi x 0.10): the pulse width the firmware uses for its beeps
static float beep_level(uint64_t P, uint64_t S) {
    float w = (float)(P - S) / (float)P, l = sinf(3.14159265f * w) / BEEP_REF;
    return l > 1 ? 1 : l;
}
static int16_t sample(uint64_t b0, uint64_t b1, uint64_t cps) {
    Sound *s = &M.snd;
    if (!s->cur_on && (!s->count || s->ev[s->head].t >= b1)) return 0;
    int parts = 0;
    float acc = 0;
    uint64_t s0 = b0;
    for (;;) {
        int last = !s->count || s->ev[s->head].t >= b1;
        uint64_t s1 = last ? b1 : s->ev[s->head].t;
        if (s->cur_on && s1 > s0 && s->cP < (1ull << 31) && s->cP >= 2) {
            uint64_t P = s->cP, S = P / 2, dc = s1 - s0;
            uint64_t h0 = high(P, S, s->cZ, s0), h1 = high(P, S, s->cZ, s1);
            int64_t dh = (int64_t)(h1 - h0);
            // the pin's mean over the part, less the square's own mean (1/2), from -1/2 to 1/2: times 2 x level
            float mean = ((float)dh - (float)dc * 0.5f) / (float)cps;
            acc += 2.0f * BEEP_AMP * beep_level(P, s->cS) * mean;
            parts++;
        }
        if (last) break;
        apply(&s->ev[s->head]);
        s->head = (s->head + 1) % SND_EVENTS; s->count--;
        s0 = s1;
    }
    if (parts > 1) s->multi++;
    float v = acc < 0 ? acc - 0.5f : acc + 0.5f;
    return (int16_t)(v < -32768 ? -32768 : v > 32767 ? 32767 : v);
}

// Up to n samples from the CPU's time: Speaker.take, out may be 0 (then they are only skipped). Returns how many.
static uint64_t synth(int16_t *out, uint64_t n) {
    Sound *s = &M.snd;
    uint64_t hz = hw_cpu_hz(), R = rate(), now = arm_cycles() * R;
    if (now <= s->pos) return 0;
    uint64_t avail = (now - s->pos) / hz;
    if (n > avail) n = avail;
    uint64_t cps = hz / R;              // cycles a sample (as a whole number when the rate divides the clock)
    if (out && !s->cur_on && !s->count) {   // silent and nothing to come in it: zeros, no work a sample
        memset(out, 0, (size_t)n * sizeof *out);
        s->pos += n * hz;
        return n;
    }
    // b0 = pos / R and b1 = (pos + hz) / R for each sample, kept as quotient and remainder (one divide a call, not two a
    // sample): pos + hz has quotient q + hz / R, plus 1 when the remainders carry.
    uint64_t hq = hz / R, hr = hz % R, q = s->pos / R, rem = s->pos % R;
    for (uint64_t i = 0; i < n; i++) {
        uint64_t b0 = q, r1 = rem + hr, b1 = q + hq + (r1 >= R);
        if (r1 >= R) r1 -= R;
        if (out) out[i] = sample(b0, b1, hr ? b1 - b0 : cps);
        else {
            while (s->count && s->ev[s->head].t < b1) { apply(&s->ev[s->head]); s->head = (s->head + 1) % SND_EVENTS; s->count--; }
        }
        s->pos += hz; q = b1; rem = r1;
    }
    return n;
}

static void push(uint64_t t, int on, uint64_t P, uint64_t S, uint64_t Z) {
    Sound *s = &M.snd;
    while (s->count == SND_EVENTS) {    // full: give up the samples up to the oldest event
        uint64_t hz = hw_cpu_hz(), R = rate(), want = (s->ev[s->head].t + 1) * R, k = want > s->pos ? (want - s->pos + hz - 1) / hz : 1;
        s->dropped += synth(0, k);
        if (s->count == SND_EVENTS) { apply(&s->ev[s->head]); s->head = (s->head + 1) % SND_EVENTS; s->count--; }
    }
    SndEvent *e = &s->ev[(s->head + s->count) % SND_EVENTS];
    e->t = t; e->on = on; e->P = P; e->S = S; e->Z = Z;
    s->count++;
}

void snd_frame_off(void) {              // sound_test.py: RATE // FPS samples of silence for a frame the toy is off
    Sound *s = &M.snd;
    s->sil_acc += (uint32_t)rate();
    s->silence += s->sil_acc / FPS;
    s->sil_acc %= FPS;
    if (s->silence > rate()) { s->dropped += s->silence - rate(); s->silence = rate(); }
}

void snd_trim(void) {                   // more than a second waiting: keep the last half second
    Sound *s = &M.snd;
    uint64_t hz = hw_cpu_hz(), R = rate(), now = arm_cycles() * R;
    if (now <= s->pos || (now - s->pos) / hz <= R) return;
    s->dropped += synth(0, (now - s->pos) / hz - R / 2);
}

int pix_audio(int16_t *out, int max) {
    Sound *s = &M.snd;
    int k = 0;
    if (M.power_on) {                   // silence of the frames it was off comes before what it plays now
        while (s->silence && k < max) { out[k++] = 0; s->silence--; }
        k += (int)synth(out + k, (uint64_t)(max - k));
    } else {                            // the last sounds before it switched off, then silence
        k += (int)synth(out + k, (uint64_t)(max - k));
        while (s->silence && k < max) { out[k++] = 0; s->silence--; }
    }
    return k;
}
