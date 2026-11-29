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
const char *j2me_error(void);
/* A manifest value (e.g. "MIDlet-Name") of a .jar, without starting it.
 * Returns its length, or -1 if the bytes aren't a phone game. */
int j2me_manifest_value(const uint8_t *jar, uint32_t len, const char *key, char *out, int cap);
uint64_t j2me_instructions(void);
#endif
