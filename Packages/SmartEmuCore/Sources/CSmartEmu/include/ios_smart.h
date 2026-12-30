/* Tomomix Smart bridge. One active device, owned by the family gate. */
#ifndef IOS_SMART_H
#define IOS_SMART_H

#include <stdbool.h>
#include <stdint.h>

/* Two of these toys can run at once (two toys connected on one phone): the
 * core is built twice, and every call here goes to the copy its thread chose
 * last, 0 (what every thread starts with) or 1. Returns the one before. */
int ios_smart_use_copy(int copy);

#define IOS_SMART_LCD_SIDE 128
#define IOS_SMART_ROM_SIZE 0x1000000u

bool ios_smart_start(const uint8_t *rom, uint32_t len);
void ios_smart_stop(void);
void ios_smart_set_buttons(int mask); /* B is Home */
/* Returns the frames run: more than asked while a skipped fade is hidden. */
uint32_t ios_smart_run_frames(uint32_t frames, uint32_t max_ms);
/* Settings > Speed, 1-60, in live play only: up to 15 just the toy's clock,
 * beyond that the whole toy runs faster too. */
void ios_smart_set_speed(uint32_t k);
/* The pet started calling since the last time this was asked (live or catch-up). */
bool ios_smart_take_call(void);
/* The same during a catch-up, by what it calls for: 2 = something new since
 * the session was loaded (hatching too), 1 = only what it already called for,
 * 0 = nothing. */
int ios_smart_take_news(void);
/* The pet's age group, 0 for an egg or when it can't be read. Only good for
 * telling that it grew up: the number goes up each time. */
int ios_smart_stage(void);
/* Setting: hide the game's fade to black between scenes (see ios_smart_compat.c). */
void ios_smart_skip_fades(bool on);
uint32_t ios_smart_get_frame_rgba(uint8_t *out);
/* Time away: added to what is owed (up to 7 days). run_frames replays it
 * with the game's clock fast: with max_ms 0 it only replays (a catch-up
 * pass); in live play it replays first, then runs the frame. */
void ios_smart_catch_up(int64_t seconds);
bool ios_smart_catching_up(void);
/* Seconds of time away not replayed yet (the app shows a percent). */
int64_t ios_smart_owed_seconds(void);

/* Sets the toy's clock (date and time; local time, seconds since 1970), as
 * its own clock menu does: the pet doesn't age. Time away still to replay
 * brings it up to that time. */
void ios_smart_set_clock(int64_t local_epoch);

/* Fill Hearts: fondness and hunger to full, open calls for them ended. False
 * on an egg or before the toy is set up. */
bool ios_smart_fill_hearts(void);
/* Its hunger, happiness and care mistakes, for the line under its name
 * (pet_stats.h). On the thread that steps the core. */
int ios_smart_pet_stats(void);
/* The Gotchi Points total, up to 99999. */
bool ios_smart_set_points(int value);
/* The owner name: 8 letter codes, unused ones 0 (see OwnerName.swift). Only on
 * a toy that is set up. */
bool ios_smart_set_owner_name(const uint8_t codes[8]);

/* Connect: the sound link with a Smart on another phone. While enabled, call
 * give before every frame, with what the other sent during one of its frames
 * (len 0 if nothing), run that one frame, then take what this one sent. */
void ios_smart_link_enable(bool on);
void ios_smart_link_give(const uint8_t *events, uint32_t len);
uint32_t ios_smart_link_take(uint8_t *out, uint32_t max);

/* UI thread. The screen quarter under the finger, 1..4 in reading order,
 * or 0 when it lifts. Call again whenever it changes. */
void ios_smart_touch(int quad);

/* Any thread. The motion sensor: the phone's acceleration in g, gravity
 * included, on the toy's axes (x right, y up the screen, z out of it).
 * ios_smart_shake: shake the toy while on (the on-screen fallback; a tap
 * still shakes about 1.5 s). ios_smart_mic_level: how loud the room is,
 * 0 (silence) to 1; the toy's microphone hears noise that loud. */
void ios_smart_motion(float x, float y, float z);
void ios_smart_shake(bool on);
void ios_smart_mic_level(float level);

/* Sound for live play, same scheme as ios_v3 (a ring the audio thread pulls
 * from, resampled to sample_rate). speed: fast-forward factor; only one in
 * that many frames' sound is kept, so notes keep their pitch. */
void ios_smart_sound_live(bool on, uint32_t sample_rate);
void ios_smart_sound_capture(bool on);
void ios_smart_sound_speed(uint32_t k);
uint32_t ios_smart_sound_pull(int16_t *out, uint32_t n, uint32_t target);
bool ios_smart_sound_busy(void);
void ios_smart_sound_skip_to(uint32_t keep);

/* TamaSma Cards. check (any thread, no toy needed): 1 = a good card dump,
 * 0 = not one, -1 = damaged. insert copies the card, so the player's file never
 * changes; put it in after start and before load_state, so a session saved in
 * the middle of a download goes on. The toy's own menu does the download. */
int ios_smart_card_check(const uint8_t *data, uint32_t len);
bool ios_smart_card_insert(const uint8_t *data, uint32_t len);
void ios_smart_card_eject(void);

/* Versioned CPU/flash/LCD snapshot and separate battery-backed game save. */
uint32_t ios_smart_save_state(uint8_t *buf, uint32_t len);
bool ios_smart_load_state(const uint8_t *buf, uint32_t len);
uint32_t ios_smart_save_game(uint8_t *buf, uint32_t len);
bool ios_smart_load_game(const uint8_t *buf, uint32_t len);
/* Validate imported files off-core before replacing a pet. */
bool ios_smart_validate_save(const uint8_t *rom, uint32_t rom_len,
                             const uint8_t *game, uint32_t game_len,
                             const uint8_t *state, uint32_t state_len);
#endif
