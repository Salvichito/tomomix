/* Tamagotchi Smart (GeneralPlus GPL951, u'nSP 2.0) board model, written for
 * this core (GPLv3). */
#ifndef TAMA_SMART_H
#define TAMA_SMART_H
#include <stddef.h>
#include <stdint.h>

#define SM_LCD_W 128
#define SM_LCD_H 128

int sm_boot_ok(void); /* the dump's boot checksum matches */
int sm_probe(const uint8_t *data, size_t len);
int sm_init(const uint8_t *data, size_t len);
void sm_deinit(void);
void sm_reset(void);
void sm_set_wall(int64_t local_epoch);
/* Tomomix: sets the toy's clock (local time, seconds since 1970) */
void sm_set_clock(int64_t local_epoch);
void sm_set_rtc_mult(uint32_t mult); /* Tomomix: clock chip pace vs the CPU, 1 = real time */
void sm_hold_rtc(int on); /* Tomomix: the clock chip stands still for the frames in between */

/* touch: bit0 upper left, bit1 upper right, bit2 lower left, bit3 lower right;
 * home: the one real button */
void sm_set_input(unsigned touch, int home);
/* Tomomix: the motion sensor (mg; all 0 = lying still, face up) and the
 * microphone's noise level (0 = silence, up to 32767) */
void sm_set_motion(int x, int y, int z);
void sm_set_mic(int amp);
void sm_run_frame(void);
uint16_t sm_test_peek(uint32_t a); /* test hook */
void sm_poke(uint32_t a, uint16_t v); /* Tomomix: writes the game's RAM */
void sm_video_later(int on); /* Tomomix: draw a picture only when sm_frame asks for it */
const uint16_t *sm_frame(void); /* RGB565 128x128 */
void sm_audio(int16_t *out, int n, int rate);

size_t sm_save_size(void);
void sm_save(uint8_t *out);
int sm_load_save(const uint8_t *in, size_t len);
int sm_save_dirty(void);

/* a second Smart, its speaker held to the first one's microphone and back */
void sm_select(int which);
int sm_partner_init(const uint8_t *data, size_t len);
void sm_link_start(void);
void sm_link_stop(void);
int sm_is_linked(void);
/* Tomomix: a partner on another phone; see smart.c. */
void sm_host_link(int on);
void sm_host_give(const uint8_t *ev, size_t n);
size_t sm_host_take(uint8_t *out, size_t max);

/* Tomomix: the TamaSma Card slot. sm_card_size: 0 = not a card, -1 = damaged. */
long sm_card_size(const uint8_t *data, size_t len);
int sm_card_insert(const uint8_t *data, size_t len); /* copies it; NULL ejects */
size_t sm_card_state_size(void); /* 0 with an empty slot */
void sm_card_state_save(uint8_t *out);
void sm_card_state_load(const uint8_t *in, size_t len); /* after sm_state_load */

#define SM_STATE_SECTORS 128u /* the room sessions had before cards */
uint32_t sm_state_sectors(void); /* the flash sectors a snapshot needs now */
size_t sm_state_size(uint32_t sectors);
void sm_state_save(uint8_t *out, uint32_t sectors);
int sm_state_load(const uint8_t *in, size_t len);
void sm_restore_lcd(const uint8_t *pixels); /* Tomomix */
#endif
