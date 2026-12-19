/* Tomomix Smart bridge. One active device, owned by the family gate. */
#ifndef IOS_SMART_H
#define IOS_SMART_H

#include <stdbool.h>
#include <stdint.h>

#define IOS_SMART_LCD_SIDE 128
#define IOS_SMART_ROM_SIZE 0x1000000u

bool ios_smart_start(const uint8_t *rom, uint32_t len);
void ios_smart_stop(void);
void ios_smart_set_buttons(int mask); /* B is Home */
uint32_t ios_smart_run_frames(uint32_t frames, uint32_t max_ms);
uint32_t ios_smart_get_frame_rgba(uint8_t *out);
void ios_smart_catch_up(int64_t seconds);

/* UI thread. Taps on quadrants 1..4 in reading order, swipes 5..8
 * right/left/down/up, 9..12 finger held on quadrant 1..4, 13 finger up. */
void ios_smart_gesture(int gesture);

/* Sound for live play, same scheme as ios_v3 (a ring the audio thread pulls
 * from, resampled to sample_rate). speed: fast-forward factor; only one in
 * that many frames' sound is kept, so notes keep their pitch. */
void ios_smart_sound_live(bool on, uint32_t sample_rate);
void ios_smart_sound_capture(bool on);
void ios_smart_sound_speed(uint32_t k);
uint32_t ios_smart_sound_pull(int16_t *out, uint32_t n, uint32_t target);
bool ios_smart_sound_busy(void);
void ios_smart_sound_skip_to(uint32_t keep);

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
