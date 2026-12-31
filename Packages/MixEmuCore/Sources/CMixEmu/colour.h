/* Colour Tamagotchi (iD, iD L, P's, 4U): Epson S1C33 SoC board model.
 * Written for this core (GPLv3). */
#ifndef TAMA_COLOUR_H
#define TAMA_COLOUR_H
#include <stddef.h>
#include <stdint.h>
#include <time.h>

#define CO_LCD_W 128
#define CO_LCD_H 128
/* Tomomix: the m!x runs at 30 MHz, not the iD L's 18.432 MHz (upstream's
 * value). Its sound timer's periods are exactly those of the tempered scale
 * at 30 MHz / 16, and its call tune is then note for note the Pix's. (40 MHz,
 * used at first, is a fourth higher, so its notes looked nearly true as well,
 * and everything ran a third too fast.) Only the m!x uses this core in
 * Tomomix. */
#define CO_FCLK 30000000u /* timer/CPU reference clock */

int co_probe(const uint8_t *rom, size_t len);
/* Returns a short model name for the dump, e.g. "Tamagotchi iD". */
const char *co_model_name(const uint8_t *rom, size_t len);
int co_init(const uint8_t *rom, size_t len);
void co_deinit(void);
void co_reset(void);
/* Buttons: bit 0 A (left), 1 B (middle), 2 C (right). */
void co_set_buttons(unsigned mask);
/* Wall-clock time the RTC should show (local time, seconds since epoch). */
void co_set_wall(time_t local_epoch);
void co_run(uint64_t cycles);
uint64_t co_run_budget(uint64_t cycles, unsigned max_ms);
/* RGB565 frame, CO_LCD_W x CO_LCD_H. */
const uint16_t *co_frame(void);
/* Mono 16-bit samples for this frame's audio; returns the count written. */
size_t co_audio(int16_t *out, size_t max, unsigned rate);
/* Tomomix: the rate the samples are made at (44100 until set), and those made
 * since the last call, however many there are. */
void co_audio_rate(unsigned rate);
size_t co_audio_take(int16_t *out, size_t max);

/* Persistent data (flash sectors the game rewrote + RTC offset). */
size_t co_save_size(void);
void co_save(uint8_t *out);
int co_load_save(const uint8_t *in, size_t len);
/* Clock time stored with the save (0 if it has none). */
int64_t co_saved_wall(void);
/* Replays time spent closed (m!x only, the others follow the RTC). Replaces
 * what is still owed; Tomomix: 0 clears it. */
void co_catch_up(int64_t seconds);
int co_catching_up(void);
/* Tomomix: the panel is on (off while the m!x sleeps). */
int co_display_on(void);
/* Tomomix: the m!x's note sounding now, in Hz (0 = silent). */
unsigned co_tone_hz(void);
/* Tomomix: sets the RTC, as the game's own clock menu does (local time,
 * seconds since 1970). */
void co_set_clock(int64_t local_epoch);
/* Tomomix: seconds still to replay. */
uint32_t co_owed(void);
/* Full machine state for RetroArch save states. */
size_t co_state_size(void);
void co_state_save(uint8_t *out);
int co_state_load(const uint8_t *in, size_t len);

/* A second console for the infrared link. co_select(0/1) picks which one the
 * other calls act on. */
int co_partner_init(const uint8_t *rom, size_t len);
void co_select(int which);
/* Join the two consoles' infrared ports; co_run_pair runs both in lock step. */
void co_link_start(void);
int co_is_linked(void);

/* Tomomix: a partner on another phone; see colour.c. */
void co_host_link(int on);
void co_host_plain(int on);
void co_host_frame(void);
void co_host_give(const uint8_t *ev, size_t n);
size_t co_host_take(uint8_t *out, size_t max);
void co_run_pair(uint64_t cycles);
void co_test_shift(long seconds);
uint8_t co_test_peek(uint32_t a);
void co_test_poke(uint32_t a, uint8_t v);

#endif
