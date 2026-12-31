/* Tomomix port: the C entry points this port adds on top of the colour
 * Tamagotchi core's own API (colour.h), implemented in ios_mix_compat.c.
 * Not upstream source. See CREDITS.md. Same shape as ios_v3.h.
 *
 * Used for the Tamagotchi m!x only (the S1C33L27 board model). The upstream
 * core keeps its state in globals: one core per process, so callers
 * serialize access (EngineGate), as for the other families. */
#ifndef IOS_MIX_H
#define IOS_MIX_H

#include <stdbool.h>
#include <stdint.h>

/* Two of these toys can run at once (two toys connected on one phone): the
 * core is built twice, and every call here goes to the copy its thread chose
 * last, 0 (what every thread starts with) or 1. Returns the one before. */
int ios_mix_use_copy(int copy);

#define IOS_MIX_LCD_SIDE 128
#define IOS_MIX_ROM_SIZE 0x800000u

/* An 8 MB m!x flash dump (mx29lv640et.u4): its vectors sit at the start of
 * the flash (CPU 0x2000000). False for the iD / P's / 4U layouts and for
 * any other 8 MB file (a Meets/On starts with "SPII"). */
bool ios_mix_is_firmware(const uint8_t *rom, uint32_t len);

/* Copies the ROM and powers on. False if not an m!x dump. */
bool ios_mix_start(const uint8_t *rom, uint32_t len);
void ios_mix_stop(void);
bool ios_mix_running(void);

/* The wall clock (local time, seconds since 1970) the core keeps with its
 * saves. The m!x itself counts its own clock, set in the game. */
void ios_mix_set_wall(int64_t local_epoch);

/* Sets the toy's clock (date and time; local time, seconds since 1970), as
 * its own clock menu does: the pet doesn't age. Time away still to replay
 * brings it up to that time. */
void ios_mix_set_clock(int64_t local_epoch);

/* Fill Hearts: affection and hunger to full, open calls for them ended.
 * False on an egg, after the pet has left, or if this firmware's pet data
 * wasn't found. */
bool ios_mix_fill_hearts(void);
/* Its hunger, happiness and care mistakes, for the line under its name
 * (pet_stats.h). On the thread that steps the core. */
int ios_mix_pet_stats(void);
/* The Gotchi Points total, up to 99999. */
bool ios_mix_set_points(int value);
/* The owner name: 8 letter pairs (4, code) and a closing (0, 0), 18 bytes in
 * all, as on the Meets (see OwnerName.swift). Only on a toy that is set up. */
bool ios_mix_set_owner_name(const uint8_t *pairs, uint32_t len);

/* Runs `frames` 1/60 s steps of the toy's time, giving up early once
 * `max_ms` of real time is used (0 = no limit). Returns the frames run. */
/* Settings > Speed, 1-60: the toy's clock only, in live play (max_ms != 0). */
void ios_mix_set_speed(uint32_t k);
/* The toy started calling since the last time this was asked (live or catch-up). */
bool ios_mix_take_call(void);
/* The same during a catch-up, by what it calls for: 2 = something new since
 * the session was loaded (hatching too), 1 = only what it already called for,
 * 0 = nothing. */
int ios_mix_take_news(void);
/* The pet's age group, 0 for an egg or when it can't be read. Only good for
 * telling that it grew up: the number goes up each time. */
int ios_mix_stage(void);
uint32_t ios_mix_run_frames(uint32_t frames, uint32_t max_ms);

/* Connect: the infrared link with an m!x on another phone. While enabled, call
 * give before every frame, with what the other sent during one of its frames
 * (len 0 if nothing), run that one frame, then take what this one sent. */
void ios_mix_link_enable(bool on);
/* The other one is a Meets, not an m!x: give and take pass its bare bytes. */
void ios_mix_link_plain(bool on);
void ios_mix_link_give(const uint8_t *events, uint32_t len);
uint32_t ios_mix_link_take(uint8_t *out, uint32_t max);

/* bit 0 = A (left), bit 1 = B (middle), bit 2 = C (right). */
void ios_mix_set_buttons(int mask);

/* The screen as RGBX bytes (128 x 128 x 4, row-major). Returns a counter
 * that goes up whenever the picture changed since the last call. out may
 * be NULL (just the counter). */
uint32_t ios_mix_get_frame_rgba(uint8_t *out);
/* Wakes a throwaway core whose screen is off, so its picture isn't black. */
bool ios_mix_draw_for_peek(void);

/* Time away: the m!x keeps its clock by counting its own timer ticks, so
 * the seconds spent closed are replayed while it runs (capped at 7 days by
 * the core). catching_up stays true until they all are. */
void ios_mix_catch_up(int64_t seconds);
bool ios_mix_catching_up(void);
/* Ends a pass, finished or not: how many of its seconds the app may count as
 * lived; the caller runs another pass for the rest. If nothing could be
 * replayed (the toy never sat idle on a normal screen) that is all of them,
 * and they stay owed in the session until the toy is on one. looking_ahead:
 * only what was really replayed, for a copy that is thrown away. */
int64_t ios_mix_catch_up_end(bool looking_ahead);
/// Seconds of time away not replayed yet.
int64_t ios_mix_owed_seconds(void);

/* Sound for live play, same scheme as ios_v3 (a ring the audio thread pulls
 * from, resampled to sample_rate). speed: fast-forward factor; only one in
 * that many frames' sound is kept, so notes keep their pitch. */
void ios_mix_sound_live(bool on, uint32_t sample_rate);
void ios_mix_sound_capture(bool on);
void ios_mix_sound_speed(uint32_t k);
uint32_t ios_mix_sound_pull(int16_t *out, uint32_t n, uint32_t target);
bool ios_mix_sound_busy(void);
void ios_mix_sound_skip_to(uint32_t keep);

/* Session: CPU, chips, RAM and the save area (whole core state, ~3 MB).
 * NULL buf returns the size. */
uint32_t ios_mix_save_state(uint8_t *buf, uint32_t len);
bool ios_mix_load_state(const uint8_t *buf, uint32_t len);
/* The toy's own save: the flash sectors the game rewrote, plus the clock
 * time at the save (what survives a battery change). Load right after
 * ios_mix_start, before the first run; the core then resets so the game
 * starts from it. NULL buf returns the size. */
uint32_t ios_mix_save_game(uint8_t *buf, uint32_t len);
bool ios_mix_load_game(const uint8_t *buf, uint32_t len);
/* Clock time stored with the loaded game save (0 = none). */
int64_t ios_mix_saved_wall(void);

#endif
