/* iOS port: new file, not upstream's. The piezo of the color Tamas and the
 * first-generation toys as audio samples, each note at the moment and for the
 * length the firmware played it.
 *
 * The audio engine asks for sound in chunks that have nothing to do with the
 * 60 Hz emulation frames. Reading "is the piezo on right now?" once per chunk
 * (as both apps did until Dec 2026) moved every note by up to a chunk and
 * lost the short ones. Here the emulator thread writes down each change with
 * its time, and the audio thread plays them back about 50 ms later.
 *
 * Shared by iOS (EmulatorEngine.swift, V1EmulatorEngine.swift) and Android
 * (fam_ctama.c, fam_v1.c). One thread runs the frame calls, another pulls the
 * samples. */
#ifndef TAMA_TONE_PCM_H
#define TAMA_TONE_PCM_H

#include <stdbool.h>
#include <stdint.h>

typedef struct TonePcm TonePcm;

TonePcm *tone_pcm_new(void);
void tone_pcm_free(TonePcm *t);

/* Emulator thread. A frame is always 1/60 s of sound: `at` is how far into
 * it, 0...1, a change happened. */
void tone_pcm_change(TonePcm *t, double at, bool on, float hz);
void tone_pcm_end_frame(TonePcm *t);
/* For a core without fixed frames (the first-generation toys): `secs` more of
 * sound. A change right after it, with `at` 0, falls exactly at its end. */
void tone_pcm_advance(TonePcm *t, double secs);
/* Whether a note is sounding or still waiting to be played. */
bool tone_pcm_busy(TonePcm *t);

/* Audio thread: `n` mono samples at `rate`, full scale. `restarted` on the
 * first call after the audio engine (re)started. */
void tone_pcm_pull(TonePcm *t, int16_t *out, uint32_t n, double rate, bool restarted);

#endif
