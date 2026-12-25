// Plays the board's game on a computer: runs a script of steps and saves pictures of the screen.
//     host/run.sh "script" [folder] [board]        board: lcd154 (240 pixels) or amoled216 (480)
// Steps, separated by spaces: A B C (press), A+C, tap:x,y, hold:C:ms, wait:ms, min:minutes (time
// jumps), hour:h (jump to the next time it's h o'clock), as:form (0...17), set:field=value,
// name:Word, shot:name, call (prints when it would wake the board).
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <fstream>
#include <iterator>
#include <sstream>

#include "game.h"
#include "gfx.h"

static int64_t clockMs = 20454LL * 86400000 + 10 * 3600000;
static uint64_t seed = 5;
static uint16_t frame[gfx::PIXELS * gfx::PIXELS], banded[gfx::PIXELS * gfx::PIXELS];
static double drawMs = 0;
static int frames = 0;

namespace board {
int64_t now() { return clockMs; }
void setClock(int64_t ms) { clockMs = ms; }
void play(Sound s) { printf("[sound %d]", (int)s); }
uint64_t dice() { TomoRandom r{seed++}; return r.next(); }
void save(const char *, const void *, size_t) {}
int battery() { return 82; }
bool charging() { return false; }
void turnOff() { printf("[off]"); }
}  // namespace board

static void run(int64_t ms) {
  for (int64_t end = clockMs + ms; clockMs < end;) {
    clockMs += std::min<int64_t>(33, end - clockMs);
    game.update();
  }
}

static void shot(const std::string &path) {
  timespec a, b;
  clock_gettime(CLOCK_MONOTONIC, &a);
  drawAll(game, clockMs);
  clock_gettime(CLOCK_MONOTONIC, &b);
  drawMs += (double)(b.tv_sec - a.tv_sec) * 1e3 + (double)(b.tv_nsec - a.tv_nsec) / 1e6;
  frames++;
  // The boards may draw it in bands: that has to come out the same.
  for (int y = 0; y < gfx::PIXELS; y += 40) {
    gfx::target(banded + y * gfx::PIXELS, y, y + 40);
    drawAll(game, clockMs);
  }
  gfx::target(frame);
  gfx::newFrame();
  if (memcmp(frame, banded, sizeof frame))
    printf("[%s differs in bands]", path.c_str());
  FILE *f = fopen(path.c_str(), "wb");
  fprintf(f, "P6 %d %d 255\n", gfx::PIXELS, gfx::PIXELS);
  for (const uint16_t c : frame) {
    const uint8_t rgb[3] = {(uint8_t)((c >> 11) * 255 / 31), (uint8_t)((c >> 5 & 63) * 255 / 63), (uint8_t)((c & 31) * 255 / 31)};
    fwrite(rgb, 1, 3, f);
  }
  fclose(f);
}

static void set(const std::string &field, double v) {
  TomoBrain &b = game.s.brain;
#define FIELD(n) if (field == #n) b.n = (decltype(b.n))v;
  FIELD(hunger) FIELD(happiness) FIELD(discipline) FIELD(careMistakes) FIELD(disciplineMistakes) FIELD(sick) FIELD(misbehaving) FIELD(asleep)
  FIELD(lightsOn) FIELD(weight) FIELD(ageYears) FIELD(lifetimeLeft) FIELD(poopCountdown) FIELD(sicknessesThisForm) FIELD(healthyLeft) FIELD(sickMinutes)
#undef FIELD
  for (int i = 0; i < 4; i++) {
    if (field == "room" + std::to_string(i)) b.roomPiles.at[i] = (uint8_t)v;
    if (field == "grass" + std::to_string(i)) b.grassPiles.at[i] = (uint8_t)v;
  }
  if (field == "tips") game.s.tips = (uint32_t)v;
}

int main(int argc, char **argv) {
  std::ifstream file(argv[1], std::ios::binary);
  const std::string art((std::istreambuf_iterator<char>(file)), {});
  if (argc < 4 || !gfx::openArt((const uint8_t *)art.data(), art.size()))
    return fprintf(stderr, "no art\n"), 1;
  gfx::target(frame);
  game.begin(nullptr, nullptr, 0, true);
  std::istringstream script(argv[2]);
  for (std::string step; script >> step;) {
    const size_t colon = step.find(':');
    const std::string what = step.substr(0, colon), rest = colon == std::string::npos ? "" : step.substr(colon + 1);
    if (what == "A" || what == "B" || what == "C") {
      game.press(what[0] - 'A');
      run(60);
      game.release(what[0] - 'A');
      run(60);
    } else if (what == "A+C") {
      game.press(0), game.press(2), game.release(0), game.release(2);
    } else if (what == "tap") {
      float x, y;
      sscanf(rest.c_str(), "%f,%f", &x, &y);
      game.tap(x, y);
      run(33);
    } else if (what == "hold") {
      const int button = rest[0] - 'A';
      game.press(button);
      run(atoi(rest.c_str() + 2));
      game.release(button);
    } else if (what == "wait") {
      run(atoi(rest.c_str()));
    } else if (what == "min") {
      clockMs += (int64_t)(atof(rest.c_str()) * 60000);
      run(300);
    } else if (what == "hour") {
      const int64_t of = atoi(rest.c_str()) * 3600000LL;
      clockMs += (of - clockMs % 86400000 + 86400000) % 86400000;
      game.s.brain.skipPause(clockMs);
      run(300);
    } else if (what == "as") {
      game.s.brain.character = (TomoCharacter)atoi(rest.c_str());
    } else if (what == "set") {
      const size_t eq = rest.find('=');
      set(rest.substr(0, eq), atof(rest.c_str() + eq + 1));
      run(300);
    } else if (what == "name") {
      game.typed = rest;
      game.gridAt = GRID_OK;
      game.press(1);
      game.release(1);
    } else if (what == "shot") {
      shot(std::string(argv[3]) + "/" + rest + ".ppm");
    } else if (what == "call") {
      const int64_t at = game.nextCall();
      printf("[next call in %.1f min]", at < 0 ? -1 : (double)(at - clockMs) / 60000);
    } else {
      return fprintf(stderr, "what is %s?\n", step.c_str()), 1;
    }
  }
  printf("\n%d pictures, %.2f ms each\n", frames, frames ? drawMs / frames : 0);
}
