/* J2ME core: plays an old-phone Java game (.jar, CLDC/MIDP) supplied by the
 * player. A small Java VM in C; same shape as the app's other cores: the
 * host steps it once per frame, reads the screen, pulls sound, saves.
 * One game per process (global state). */
#ifndef J2ME_H
#define J2ME_H
#include <stdbool.h>
#include <stdint.h>

/* Phone keys (MIDP key codes). */
#define J2ME_KEY_UP     (-1)
#define J2ME_KEY_DOWN   (-2)
#define J2ME_KEY_LEFT   (-3)
#define J2ME_KEY_RIGHT  (-4)
#define J2ME_KEY_FIRE   (-5)
#define J2ME_KEY_SOFT_L (-6)
#define J2ME_KEY_SOFT_R (-7)
#define J2ME_KEY_NUM(n) (48 + (n))

/* Loads the game and runs its MIDlet's startApp. `save` is a previous
 * j2me_save() blob (the game's own record store), or NULL. Returns false
 * with j2me_error() set if the jar can't run. */
bool j2me_start(const uint8_t *jar, uint32_t len, int width, int height,
                const uint8_t *save, uint32_t save_len, int64_t now_ms);
void j2me_stop(void);
bool j2me_running(void);

/* Runs the game's threads up to the wall-clock time `now_ms` (epoch ms;
 * the game reads it as System.currentTimeMillis), then repaints if asked. */
void j2me_run(int64_t now_ms);
int64_t j2me_now(void);         /* the game's clock: the latest now_ms run */

void j2me_key(int code, bool down);

/* The screen, ARGB, width*height. Returns a counter that changes with it. */
uint32_t j2me_frame(uint32_t *out);
int j2me_width(void);
int j2me_height(void);

/* The game's record store. Pass out=NULL to get the size. */
uint32_t j2me_save(uint8_t *out, uint32_t cap);
bool j2me_save_dirty(bool clear);

/* Sound: 16-bit mono at the rate set by j2me_sound_config. */
void j2me_sound_config(int sample_rate, int speed);
uint32_t j2me_sound_pull(int16_t *out, uint32_t n);
bool j2me_sound_busy(void);

int j2me_take_vibrate(void);   /* ms the game asked to vibrate since last call */
bool j2me_exited(void);         /* the game called notifyDestroyed */
void j2me_pause(void);          /* pauseApp */
void j2me_resume(void);         /* startApp again */
void j2me_destroy(void);        /* destroyApp(true): the game saves; call before j2me_save */
const char *j2me_error(void);
/* A manifest value (e.g. "MIDlet-Name") of a .jar, without starting it.
 * Returns its length, or -1 if the bytes aren't a phone game. */
int j2me_manifest_value(const uint8_t *jar, uint32_t len, const char *key, char *out, int cap);
uint64_t j2me_instructions(void);

/* Tamagotchi Monster only (intro_monster.c). Two builds exist: 240x320
 * (5 languages) and Nokia Series 40 at 128x128 (English only).
 * j2me_tm_layout: the build's screen size and where its device's LCD sits
 * in it: out = {width, height, lcd x, lcd y, lcd w, lcd h}; false if the
 * jar isn't this game. Start the VM at that size.
 * j2me_tm_skip_intro: plays the start-up screens (language menu, sound
 * prompt, logo, title, loading) unseen, running game time from the VM's
 * clock up to limit_ms; language 0-4 = en es fr de it, the menu's order
 * (only asked on a first start), or -1 for the build without the menu.
 * True once the pet's device is on screen. */
bool j2me_tm_layout(const uint8_t *jar, uint32_t len, int out[6]);
bool j2me_tm_skip_intro(int64_t limit_ms, int language);
bool j2me_tm_device_showing(void);
/* The pet is calling: its attention icon is lit in the LCD's bottom-right
 * corner. The game works out time away from its own clock when it
 * starts, so booting a save at "now" (with the intro skipped) and reading
 * this tells whether the pet needs the player, without playing the gap.
 * While playing, the start of a call is also a 1 s j2me_take_vibrate. */
bool j2me_tm_attention(void);
/* Fill Hearts: Hungry and Friend to full (Friend as far as the pet's stage
 * allows) and open calls for them ended. Call between j2me_run()s. False
 * before the pet has hatched. */
bool j2me_tm_fill_hearts(void);
/* Its hunger, happiness and care mistakes, for the line under its name
 * (pet_stats.h). On the thread that steps the core. */
int j2me_tm_pet_stats(void);
/* Which monster it is now: 1 to 12, 0 before the pet has hatched or if it
 * can't be read. A pet that grows up becomes another one. */
int j2me_tm_character(void);
#endif
