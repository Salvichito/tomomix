// The board, part by part. Each of the two has its own pins, screen, touch panel and power supply, in
// lcd154/ and amoled216/; the keys and the sound chip are alike.
#pragma once
#include <stdint.h>

#include "driver/i2c_master.h"
#include "game.h"
#include "pins.h"

#ifdef TOMO_EMULATOR
constexpr bool ON_BOARD = false;
#else
constexpr bool ON_BOARD = true;
#endif

namespace screen {
void begin();
void show(void (*paint)(), bool flipped);  // paint draws the whole picture; it may be called several times, from two tasks
void brightness(int level);     // 0 (off) ... 5
void sleep();
}  // namespace screen

namespace wire {  // short messages to the chips around this one (I2C). False: no answer
bool write(uint8_t address, const uint8_t *values, size_t size);
bool ask(uint8_t address, uint8_t reg, uint8_t &value);
// only on the 2.16":
void begin();
bool read(uint8_t address, uint8_t *values, size_t size);
bool stuck();  // something holds the wires down
}  // namespace wire

namespace touch {
void begin();
bool finger(int16_t &x, int16_t &y);  // on the game's 240 x 240 square, the way up the picture is when it isn't flipped
void sleep();
}  // namespace touch

namespace input {
struct Event {
  enum Kind : uint8_t { press, release, tap } kind;
  uint8_t button;
  int16_t x, y;
};
void begin();
bool next(Event &e);
bool anyKeyDown();
void stop();  // before sleeping: leaves the touch panel alone from here on
}  // namespace input

namespace sound {
void begin();
void play(Sound s, int volume);  // 1...5; over whatever is playing
bool busy();
void sleep();
}  // namespace sound

namespace power {
void begin();                    // first of all: keeps the board on when it runs from the battery
void update();                   // now and then
int percent();                   // -1: no battery
bool charging();
bool empty();
bool computer();                 // a computer is at the other end of the cable
i2c_master_bus_handle_t i2c();   // only on the 1.54": shared by the touch panel and the sound chip
[[noreturn]] void sleep(int64_t wakeInMs);  // until a key, or the time (-1: none); then it starts again
[[noreturn]] void off();
bool wokeByTime();               // it started because that time came
void waitForKeysUp();            // these two are the part of sleeping that both boards share
[[noreturn]] void rest(int64_t wakeInMs);
}  // namespace power

namespace diary {
void note(const char *format, ...) __attribute__((format(printf, 1, 2)));  // why the screen came on, or what held up the game
void tell();                     // the last ones, over USB
void tellCrash();                // where it last crashed, if it did
}  // namespace diary

namespace guard {
void begin();                    // from here on the board starts again by itself...
const char *stuckIn();           // what was running when it started again by itself, or nullptr
void feed();                     // ...when this isn't called for a minute and a half
}  // namespace guard
