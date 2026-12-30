/* Tomomix Pix bridge. One active device, owned by the family gate. */
#ifndef IOS_PIX_H
#define IOS_PIX_H

#include <stdbool.h>
#include <stdint.h>

/* Two of these toys can run at once (two toys connected on one phone): the
 * core is built twice, and every call here goes to the copy its thread chose
 * last, 0 (what every thread starts with) or 1. Returns the one before. */
int ios_pix_use_copy(int copy);

#define IOS_PIX_LCD_SIDE 128
#define IOS_PIX_ROM_SIZE 0x800000u

bool ios_pix_start(const uint8_t *rom, uint32_t len);
void ios_pix_stop(void);
void ios_pix_set_buttons(int mask); /* A/B/C */
/* Sets the toy's clock (date and time; local time, seconds since 1970), as
 * its own clock menu does: the pet doesn't age. */
void ios_pix_set_clock(int64_t local_epoch);
/* Requests for the pet's data, done between frames. The toy empties its memory
 * whenever its screen switches off, so each one waits up to ten seconds for
 * the pet to be there, then is dropped (an egg, or no pet yet). */
/* Fill Hearts: happiness and hunger to full, open calls for them ended. */
void ios_pix_fill_hearts(void);
/* Its hunger, happiness and care mistakes, for the line under its name
 * (pet_stats.h). On the thread that steps the core. */
int ios_pix_pet_stats(void);
/* The same at once, for a pet that isn't on screen: wakes the toy, waits for
 * the pet to be in memory and fills. Returns the seconds that took, or -1 if
 * nothing was filled (then the session shouldn't be kept). */
double ios_pix_fill_hearts_closed(void);
/* The Gotchi Points total, up to 99999. */
void ios_pix_set_points(int value);
/* The owner name: 8 letter codes and a closing 0 (see OwnerName.swift). Only on
 * a toy that already has a name. */
void ios_pix_set_owner_name(const uint16_t codes[9]);
/* Settings > Speed, 1-600: the toy's clock only, in live play. */
void ios_pix_set_speed(uint32_t k);
/* The toy started calling since the last time this was asked (live or catch-up). */
bool ios_pix_take_call(void);
/* The same during a catch-up, by what it calls for: 2 = something new since
 * the session was loaded (hatching too), 1 = only what it already called for,
 * 0 = nothing. */
int ios_pix_take_news(void);
/* The pet's age group, 0 for an egg or when it can't be read. Only good for
 * telling that it grew up: the number goes up each time. */
int ios_pix_stage(void);
uint32_t ios_pix_run_frames(uint32_t frames, uint32_t max_ms);
uint32_t ios_pix_get_frame_rgba(uint8_t *out);
uint32_t ios_pix_advance(uint32_t frames); /* 75 Hz, no input/audio */
bool ios_pix_camera_active(void);
void ios_pix_camera_bgra(const uint8_t *bytes, uint32_t stride);
void ios_pix_camera_nv21(const uint8_t *bytes, int width, int height, int rotation, bool mirror);
void ios_pix_camera_reset(void);
/* Connect: a Pix on another phone. While enabled, call give before every frame,
 * with what the other sent during one of its frames (len 0 if nothing), run
 * that frame, then take what this one sends (up to 2048 bytes). Nothing in it
 * depends on timing, so the two toys needn't keep step. */
void ios_pix_link_enable(bool on);
void ios_pix_link_give(const uint8_t *events, uint32_t len);
uint32_t ios_pix_link_take(uint8_t *out, uint32_t max);
/* Off-core identification. GeneralPlus is recognized for diagnostics only. */
#define IOS_PIX_UNKNOWN 0
#define IOS_PIX_WAVE2 1
#define IOS_PIX_PARTY 2
#define IOS_PIX_GENERALPLUS 3
int ios_pix_firmware(const uint8_t *rom, uint32_t len);
bool ios_pix_is_v3(const uint8_t *rom, uint32_t len);

/* UI thread. 1/2/4 = A/B/C, 5/6 = right/left swipe, 7 = A, B and C at once, 8 = shutter. */
void ios_pix_gesture(int gesture);

/* UI thread. A finger on the pads, as it moves: x is where along the row it is,
 * 0 (A's left edge) to 1 (C's right edge), or negative once it lifts. Returns the
 * pad it is on (0-2), or -1. The toy tells taps, slides and holds apart itself. */
int ios_pix_touch(float x);
/* Two more fingers joined it: A, B and C together, until ios_pix_touch(-1). */
void ios_pix_touch_all(void);
/* UI thread. The shutter button goes down, or comes up. Held about half a second
 * in the living room, the toy opens its camera. */
void ios_pix_shutter(bool down);

/* Sound for live play, same scheme as ios_v3 (a ring the audio thread pulls
 * from, resampled to sample_rate). speed: fast-forward factor; only one in
 * that many frames' sound is kept, so notes keep their pitch. */
void ios_pix_sound_live(bool on, uint32_t sample_rate);
void ios_pix_sound_capture(bool on);
void ios_pix_sound_speed(uint32_t k);
uint32_t ios_pix_sound_pull(int16_t *out, uint32_t n, uint32_t target);
bool ios_pix_sound_busy(void);
void ios_pix_sound_skip_to(uint32_t keep);

/* Versioned CPU/flash/LCD snapshot and separate battery-backed game save. */
uint32_t ios_pix_save_state(uint8_t *buf, uint32_t len);
bool ios_pix_load_state(const uint8_t *buf, uint32_t len);
uint32_t ios_pix_save_game(uint8_t *buf, uint32_t len);
bool ios_pix_load_game(const uint8_t *buf, uint32_t len);
/* Validate imported files off-core before replacing a pet. */
bool ios_pix_validate_save(const uint8_t *rom, uint32_t rom_len,
                             const uint8_t *game, uint32_t game_len,
                             const uint8_t *state, uint32_t state_len);
#endif
