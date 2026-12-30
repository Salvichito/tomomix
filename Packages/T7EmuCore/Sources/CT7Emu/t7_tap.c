#include "two_copies.h" /* first: two of these toys can run at once */
/* iOS port (Dec 2026, both apps): "Random Tap" on Tamagotchi Friends. Not upstream source. See CREDITS.md.
 *
 * The real toy does nothing when it's bumped into just anything, only into another Friends. So this is another Friends:
 * a pretend one called TOMOMIX, a different character each time. The buttons are pressed for the player, up to the
 * side of the bump that waits (icon 5, then BFF BUMP's right half or VISIT BUMP's HOST), and the two messages the
 * other toy would send are handed over (t7_bump_give). Everything after that is the game's own: it picks the prize,
 * plays the visit and counts the bump, one of its five a day.
 *
 * Messages, as two emulated toys exchange them (types in the first byte; the ID is the sender's $0300-$0301):
 *   0: 1 0 ID ID 0, character (16 bits), name (8 letters, A = 0, 26 = space)    answered with a 1, the same way
 *   4 (visit): 1 4 ID ID 1    6 (BFF): 1 6 ID ID                                answered with a 5 or a 7
 * The game keeps a friend per ID, so TOMOMIX always has the same one and takes a single place in its list.
 *
 * Game variables, found headless: $0104 the icon that's lit (1-9, 0 none), $01A4 the bump menu's line, $01B0 the
 * line or half in the menu after it, $0164 the bump driver (2 listening), $032B bumps today. */
#include "t7.h"
#include "ios_t7.h"
#include "t7_internal.h"
#include <string.h>

bool t7_bump_take(uint8_t *out32);
void t7_bump_give(const uint8_t *in32);

#define ICON     0x0104
#define LINE     0x01A4
#define SIDE     0x01B0
#define DRIVER   0x0164
#define TODAY    0x032B
#define A_DAY    5
#define NOT_OPEN 0xFF              /* written to LINE and SIDE before opening their menu, which sets them to 0 */
#define BUMP_ICON 5
#define FIRST_VISITOR 2            /* characters, in the order they grow: 0 egg, 1 newborn... */
#define VISITORS 35                /* ...36 the last */

#define PRESS_FRAMES 6
#define REST_FRAMES 18
#define MENU_FRAMES 60             /* how long a menu may take to open */
#define LISTEN_FRAMES 150
#define ANSWER_FRAMES 90           /* before saying hello again */

enum { OFF, HOME, FIND_ICON, OPEN_MENU, FIND_LINE, OPEN_SIDE, FIND_SIDE, START, HELLO, ANSWER, SECOND };

static struct {
  int step, frames, tries;
  bool visit;
  uint8_t character;
  uint8_t button; int held, rest;  /* the press going on */
  int result;
} s_tap;

static void go(int step) { s_tap.step = step; s_tap.frames = s_tap.tries = 0; }
static void miss(void) { s_tap.step = OFF; s_tap.result = IOS_T7_TAP_MISSED; }

void ios_t7_random_tap(uint32_t seed)
{
  if (!ios_t7_is_friends() || s_tap.step != OFF) return;
  memset(&s_tap, 0, sizeof s_tap);
  if (t7_ram_read(0x0306) > 23) { miss(); return; }        /* its clock isn't set yet: leave the setup alone */
  if (t7_ram_read(TODAY) >= A_DAY) { s_tap.result = IOS_T7_TAP_NONE_LEFT; return; }
  s_tap.visit = seed & 1;
  s_tap.character = (uint8_t)(FIRST_VISITOR + (seed >> 1) % VISITORS);
  s_tap.step = HOME;
}

int ios_t7_random_tap_result(void)
{
  int r = s_tap.result;
  s_tap.result = 0;
  return r;
}

void t7_tap_reset(void) { memset(&s_tap, 0, sizeof s_tap); }

/* The player pressed something: theirs from here on. */
void t7_tap_cancel(void) { s_tap.step = OFF; }

static void press(uint8_t button)
{
  s_tap.button = button; s_tap.held = PRESS_FRAMES; s_tap.rest = REST_FRAMES;
  s_tap.tries++;
  t7_set_buttons(button);
}

static void say(uint8_t type, const uint8_t *body, uint8_t n)
{
  uint8_t p[32] = { 0xF0, type, n };
  memcpy(p + 3, body, n);
  for (int i = 0; i < 31; i++) p[31] = (uint8_t)(p[31] + p[i]);
  t7_bump_give(p);
}

#define TOMOMIX_ID 0x54, 0x4D

static void say_hello(void)
{
  const uint8_t m[15] = { 1, 0, TOMOMIX_ID, 0, s_tap.character, 0, 19, 14, 12, 14, 12, 8, 23, 26 };
  say(0, m, sizeof m);
}

static void say_second(void)
{
  const uint8_t bff[4] = { 1, 6, TOMOMIX_ID }, visit[5] = { 1, 4, TOMOMIX_ID, 1 };
  if (s_tap.visit) say(4, visit, sizeof visit); else say(6, bff, sizeof bff);
}

static bool bump_icon_lit(void)
{
  uint8_t icons[IOS_T7_ICON_COUNT];
  t7_get_icons(icons);
  return t7_ram_read(ICON) == BUMP_ICON && icons[BUMP_ICON - 1];
}

/* After every frame. */
void t7_tap_frame(void)
{
  uint8_t heard[32];
  if (s_tap.step == OFF) return;
  if (s_tap.held) { if (--s_tap.held == 0) t7_set_buttons(0); return; }
  if (s_tap.rest) { s_tap.rest--; return; }
  s_tap.frames++;
  switch (s_tap.step) {
  case HOME:                       /* out of whatever is open */
    if (t7_ram_read(ICON) == 0) go(FIND_ICON);
    else if (s_tap.tries < 6) press(T7_BTN_C);
    else miss();
    break;
  case FIND_ICON:
    if (bump_icon_lit()) { t7_ram_write(LINE, NOT_OPEN); go(OPEN_MENU); press(T7_BTN_B); }
    else if (s_tap.tries < 12) press(T7_BTN_A);
    else miss();
    break;
  case OPEN_MENU:
    if (t7_ram_read(LINE) == 0) go(FIND_LINE);
    else if (s_tap.frames > MENU_FRAMES) miss();
    break;
  case FIND_LINE:
    if (t7_ram_read(LINE) == (s_tap.visit ? 2 : 1)) { t7_ram_write(SIDE, NOT_OPEN); go(OPEN_SIDE); press(T7_BTN_B); }
    else if (s_tap.tries < 4) press(T7_BTN_A);
    else miss();
    break;
  case OPEN_SIDE:
    if (t7_ram_read(SIDE) == 0) go(FIND_SIDE);
    else if (s_tap.frames > MENU_FRAMES) miss();
    break;
  case FIND_SIDE:
    if (t7_ram_read(SIDE) == 1) { go(START); press(T7_BTN_B); }
    else if (s_tap.tries < 3) press(T7_BTN_A);
    else miss();
    break;
  case START:
    if (t7_ram_read(DRIVER) == 2) go(HELLO);
    else if (s_tap.frames > LISTEN_FRAMES) miss();
    break;
  case HELLO:                      /* "CONNECT" shows for a second first */
    if (s_tap.frames < 60) break;
    t7_bump_take(heard);           /* nothing old */
    say_hello();
    s_tap.step = ANSWER; s_tap.frames = 0; s_tap.tries++;
    break;
  case ANSWER:
    if (t7_bump_take(heard) && heard[1] == 1) go(SECOND);
    else if (s_tap.frames > ANSWER_FRAMES) { if (s_tap.tries < 4) s_tap.step = HELLO; else miss(); }
    break;
  case SECOND:
    if (s_tap.frames < 6) break;
    say_second();
    s_tap.step = OFF; s_tap.result = IOS_T7_TAP_DONE;
    break;
  }
}
