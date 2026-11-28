/* iOS port: the C entry points this port adds on top of T18Emu's own API
 * (t18soc.h), implemented in ios_t18_compat.c. Not upstream source. See
 * CREDITS.md. Same role as ios_t7.h for the Tama-Go/Friends core.
 *
 * There is one Meets/On core per process (the upstream core keeps its
 * guest SRAM and flash map in globals), so callers serialize access the
 * same way they do for the T7 core (EngineGate). */
#ifndef IOS_T18_H
#define IOS_T18_H

#include <stdbool.h>
#include <stdint.h>

#define IOS_T18_LCD_WIDTH  128
#define IOS_T18_LCD_HEIGHT 128
#define IOS_T18_FLASH_SIZE 0x800000u

/* True for an 8 MB Meets/On (TG18) firmware: "SPII" header, entry
 * 0x2000000C (the same test Paramix Studio uses, t18Detect in src/emu.js). */
bool ios_t18_is_firmware(const uint8_t *rom, uint32_t len);

/* Copies the 8 MB firmware into a flash buffer this port owns (the game
 * writes its save into that flash, like the real toy) and powers on.
 * Returns false if the bytes are not a Meets/On firmware. */
bool ios_t18_start(const uint8_t *rom, uint32_t len);
void ios_t18_stop(void);
bool ios_t18_running(void);

/* Runs the core for `us` microseconds of emulated time. While the game has
 * switched itself off (screen dark), this skips ahead to the next alarm
 * or key at almost no cost. */
void ios_t18_run_us(uint32_t us);

/* Sound for live play (catch-up runs without it): while on, ios_t18_run_us
 * steps in 1 ms slices and renders the buzzer as 16-bit mono at
 * `sample_rate`. capture pauses making samples (audio engine idle). pull /
 * skip_to: audio thread only; pull is rate-controlled toward `target`
 * buffered samples. busy: a tone played in the last 200 ms. */
void ios_t18_sound_live(bool on, uint32_t sample_rate);
void ios_t18_sound_capture(bool on);
uint32_t ios_t18_sound_pull(int16_t *out, uint32_t n, uint32_t target);
void ios_t18_sound_skip_to(uint32_t keep);
bool ios_t18_sound_busy(void);
/* Fast-forward: k ms of game time make 1 ms of sound, so notes play
 * k times quicker at their own pitch (like the color models). 1 = normal. */
void ios_t18_sound_speed(uint32_t k);

/* bit 0 = A (left), bit 1 = B (middle), bit 2 = C (right). */
void ios_t18_set_buttons(int mask);

/* The last finished picture, 128x128 RGB565 (row-major). Returns a
 * counter that goes up with every new picture, so callers can skip
 * redraws. out may be NULL to only read the counter. */
uint32_t ios_t18_get_frame(uint16_t *out);
/* The same picture as 8-bit RGBX (4 bytes per pixel, row-major), already
 * dimmed by the screen light (black while the toy is off). out must hold
 * 128*128*4 bytes. Returns the same counter as ios_t18_get_frame. */
uint32_t ios_t18_get_frame_rgba(uint8_t *out);
/* Screen light 0..255; 0 while the game is off (screen dark). */
int ios_t18_backlight(void);
/* Buzzer pitch in Hz right now, 0 = silent. */
uint32_t ios_t18_tone_hz(void);
/* The Tama is calling (the game's call flags), when known for this build. */
bool ios_t18_attention(void);
/* The game is running (not switched off to save power). */
bool ios_t18_power(void);

/* Keep the screen on: the game never reaches its dim-and-sleep step while
 * this is set. Live play only (catch-up is far cheaper with the toy asleep).
 * can_keep_awake: the idle counter it needs was found in this firmware. */
void ios_t18_set_keep_awake(bool on);
bool ios_t18_can_keep_awake(void);

/* Live play only: runs the CPU up to 4x faster than the game's own clock
 * setting (the firmware uses 24 MHz of the chip's 96), so the game reacts
 * to a press in ~0.2 s instead of ~0.5-0.8 s. Timers, the game clock and
 * animations keep their pace. 1 = like the toy. Not saved: a loaded
 * session runs at the speed set here (tg18_load_state recomputes it), and
 * a new start is back at 1. */
void ios_t18_set_cpu_boost(int k);

/* Throwaway cores only (paused page, widget): runs until the game draws a
 * picture, waking it first if asleep. False if none came within 2 s. */
bool ios_t18_draw_for_peek(void);

/* The toy's battery clock, local wall time. */
void ios_t18_set_time(int y, int mo, int d, int h, int mi, int s);
void ios_t18_get_time(int out6[6]);

/* Gotchi Points (16 bit in the game's Param block, +0x20), -1 if unknown. */
int ios_t18_get_points(void);
/* Owner name (Settings → Your Name): 18 bytes, 8 × (page, code) then
 * (0, 0), written at Param+0x7A (see OwnerName.swift). False if this
 * firmware's Param block doesn't hold a name there. */
bool ios_t18_set_owner_name(const uint8_t *pairs, uint32_t len);
bool ios_t18_set_points(int value);

/* Session: CPU and chip state plus the 128 KB SRAM. Pass buf=NULL to get
 * the size needed. Load after ios_t18_flash_load. */
uint32_t ios_t18_save_state(uint8_t *buf, uint32_t len);
bool ios_t18_load_state(const uint8_t *buf, uint32_t len);

/* The game's own save: every 4 KB flash sector it has written since the
 * firmware was loaded (on the real toy this is what survives a battery
 * change). Pass buf=NULL to get the size needed. Load right after
 * ios_t18_start, before the first run. */
uint32_t ios_t18_flash_save(uint8_t *buf, uint32_t len);
bool ios_t18_flash_load(const uint8_t *buf, uint32_t len);

#endif
