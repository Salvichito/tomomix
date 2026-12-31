/* iOS port: the C entry points this port adds on top of V3Emu's own API
 * (v3cpu.h), implemented in ios_v3_compat.c. Not upstream source. See
 * CREDITS.md. Same shape as ios_t18.h (Meets/On).
 *
 * The upstream core keeps its state in globals: one Connection V3 core per
 * process, so callers serialize access (EngineGate), as for the T7/T18. */
#ifndef IOS_V3_H
#define IOS_V3_H

#include <stdbool.h>
#include <stdint.h>

/* Two of these toys can run at once (two toys connected on one phone): the
 * core is built twice, and every call here goes to the copy its thread chose
 * last, 0 (what every thread starts with) or 1. Returns the one before. */
int ios_v3_use_copy(int copy);

#define IOS_V3_LCD_WIDTH  32
#define IOS_V3_LCD_HEIGHT 30
#define IOS_V3_ICONS      10
#define IOS_V3_ROM_SIZE   0x80000u
#define IOS_V3_EEPROM_SIZE 1024u  /* Connection V3 */
#define IOS_V3_EEPROM_MAX 2048u   /* Uratama */
bool ios_v3_is_uratama(const uint8_t *rom, uint32_t len);
bool ios_v3_uratama_running(void);

/* A 512 KB dump whose reset vector points into the fixed upper ROM bank
 * (0xC000-0xFFFF). Size is the only sure sign; this weeds out junk. */
bool ios_v3_is_firmware(const uint8_t *rom, uint32_t len);

/* Copies the ROM and powers on (EEPROM blank). False if not a V3 dump. */
bool ios_v3_start(const uint8_t *rom, uint32_t len);
void ios_v3_stop(void);
bool ios_v3_running(void);

/* Runs `us` microseconds of the toy's time. While the toy's CPU is
 * stopped (most of the time) the core skips ahead to the next event. */
void ios_v3_run_us(uint32_t us);

/* bit 0 = A (left), bit 1 = B (middle), bit 2 = C (right). */
void ios_v3_set_buttons(int mask);

/* The screen: 32 x 30 dots (row-major, 1 = dark) and the 10 icons (top row
 * left to right, then the bottom row). Returns a counter that goes up when
 * anything changed since the last call, so callers can skip redraws.
 * Either pointer may be NULL. */
uint32_t ios_v3_get_frame(uint8_t *dots /* 960 */, uint8_t *icons /* 10 */);
/* The LCD is on (the toy blanks it in some states). */
bool ios_v3_screen_on(void);

/* Buzzer pitch in Hz right now, 0 = silent. */
uint32_t ios_v3_tone_hz(void);
/* Sound for live play, same scheme as ios_t18 (1 ms slices into a ring
 * the audio thread pulls from). speed: fast-forward factor for the sound. */
void ios_v3_sound_live(bool on, uint32_t sample_rate);
void ios_v3_sound_capture(bool on);
void ios_v3_sound_speed(uint32_t k);
uint32_t ios_v3_sound_pull(int16_t *out, uint32_t n, uint32_t target);
bool ios_v3_sound_busy(void);
/* Drops all but the newest `keep` buffered samples (audio restarted). */
void ios_v3_sound_skip_to(uint32_t keep);
/* The attention icon (icon 9) is lit: the Tama is calling. */
bool ios_v3_attention(void);
/* The pet is sick, also while it sleeps and the skull is hidden. */
bool ios_v3_is_sick(void);
/* The pet's age group, 0 for an egg or when it can't be read. Only good for
 * telling that it grew up: the number goes up each time. */
int ios_v3_stage(void);
/* The egg hatched since the last time this was asked (from the first time on
 * after a start). The toy then waits, silent, for a name. */
bool ios_v3_take_hatched(void);

/* The toy's clock: written only once it runs (the game sets it at setup;
 * hour 0 means never set), as upstream's Paradise program does. True if
 * written. hour 0-23. */
bool ios_v3_set_time(int month, int day, int hour, int minute, int second);
/* The game has started its clock (model-specific setup check). It only does once
 * the time is set in its setup; until then the clock stands. */
bool ios_v3_clock_running(void);
/* -1s if the clock was never set. */
void ios_v3_get_time(int out5[5]);   /* month, day, hour, minute, second */

/* Infrared link (Connection). The core turns the bytes the game sends into
 * whole bytes and plays received bytes back to it as pulses; callers move
 * them between two toys once per frame (LinkPort). take returns how many
 * bytes were taken (up to max). */
void ios_v3_link_give(const uint8_t *bytes, uint32_t n);
uint32_t ios_v3_link_take(uint8_t *out, uint32_t max);

/* Names, as stored letter codes (0x51-0x5A A-J, 0x5B !, 0x5C ?, 0x5D-0x5F
 * K-M, 0x60-0x6C N-Z, 0 = none; found headless 2026-11-28). The owner's
 * (Status, USER NAME) is 5 letters: RAM 0x394 and EEPROM 0x3F0. The pet's
 * (Status, NAME; sent in links) is 5: EEPROM 0x003, plus the copy the game
 * draws from, RAM 0x133, two bytes per letter (font code 0x0501 = A). The
 * Uratama's pet name is 5 letters too, in its own codes (hiragana), at the
 * same EEPROM spot and RAM 0x136 (2026-12-23); it has no owner name. */
void ios_v3_set_owner_name(const uint8_t codes[5]);
void ios_v3_set_pet_name(const uint8_t codes[5]);

/* Gotchi Points: BCD at 0x154/0x155, 0-9999. The Uratama keeps a third
 * byte, 0x157-0x159, and stops at 99999. */
int ios_v3_get_points(void);
void ios_v3_set_points(int value);

/* The password (ten digits, the top five first) that gives an item in the
 * game's PASSWORD menu, for the owner's name in that EEPROM: 0x80-0x9F are
 * the 32 souvenirs, below 0x6B food and things, sold for points. Connection
 * V3 only. Which souvenirs the pet has: a bit each from EEPROM 0x340 on. */
bool ios_v3_password(const uint8_t *eeprom, int item, char out[11]);
/* Goes to that menu and types it, during the next live frames; any button
 * press of the player's ends it. Not while connected to another toy. */
bool ios_v3_type_password(const char *digits);

/* Fills hunger and happiness and ends a hungry or unhappy call. Call between
 * frames. Works on the Uratama too. */
bool ios_v3_fill_hearts(void);
/* Its hunger, happiness and care mistakes, for the line under its name
 * (pet_stats.h). On the thread that steps the core. */
int ios_v3_pet_stats(void);

/* Session: CPU, chips, RAM and the EEPROM (whole core state). NULL buf
 * returns the size. */
uint32_t ios_v3_save_state(uint8_t *buf, uint32_t len);
bool ios_v3_load_state(const uint8_t *buf, uint32_t len);
/* The toy's own save, the model-specific EEPROM (query size with save(NULL, 0)) (what survives a battery change).
 * Load right after ios_v3_start, before the first run, then the core
 * resets so the game starts from it. */
uint32_t ios_v3_eeprom_save(uint8_t *buf, uint32_t len);
bool ios_v3_eeprom_load(const uint8_t *buf, uint32_t len);
bool ios_v3_eeprom_dirty(bool clear);

#endif
