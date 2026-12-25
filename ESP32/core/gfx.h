// Draws the picture that goes to the screen: the ready-made pictures and letters in art.bin, plus
// simple shapes. Everything is placed on a 240 x 240 square, whatever the screen has: SCALE is how
// many of its pixels go into one of those. Colours are 0xRRGGBB, alphas 0...1.
#pragma once
#include <stddef.h>
#include <stdint.h>

#include "art_ids.h"

#ifndef TOMO_SCALE
#define TOMO_SCALE 1
#endif

namespace gfx {

constexpr int SIDE = 240, SCALE = TOMO_SCALE, PIXELS = SIDE * SCALE;
constexpr uint32_t INK = 0x1D173C, WHITE = 0xFFFFFF, RED = 0xEC4646, GREEN = 0x7BC188;

// Where this task draws from now on: rows top...bottom of the screen, PIXELS wide, RGB565. A screen
// too big for the fast memory is drawn in bands, and two tasks can each draw their own.
void target(uint16_t *rows, int top = 0, int bottom = PIXELS);
void newFrame();                             // before each picture, with nobody drawing
bool openArt(const uint8_t *data, size_t size);  // false: not this version's art.bin

// Everything drawn after these is moved by x, y and faded by alpha.
struct Shift {
  Shift(float x, float y, float alpha = 1);
  ~Shift();
  Shift(const Shift &) = delete;
  Shift &operator=(const Shift &) = delete;

 private:
  float x_, y_, alpha_;
};

struct Pose {
  float sx = 1, sy = 1;      // scale (negative: mirrored), around...
  float ax = 0.5f, ay = 0.5f;  // ...this point of the picture's box
  float alpha = 1;
  float turn = 0;            // degrees, clockwise
};
void sprite(int id, float cx, float cy, const Pose &pose = {});  // its box centred on cx, cy
void stencil(int id, float cx, float cy, uint32_t rgb, float alpha = 1);  // its shape in one colour
float boxWidth(int id);

void fill(uint32_t rgb, float alpha = 1);
void rect(float x, float y, float w, float h, uint32_t rgb, float alpha = 1);
void roundRect(float x, float y, float w, float h, float r, uint32_t rgb, float alpha = 1);
void disc(float cx, float cy, float r, uint32_t rgb, float alpha = 1);
void ring(float cx, float cy, float r, float width, uint32_t rgb, float alpha = 1);
void glow(float cx, float cy, float r, float blur, uint32_t rgb, float alpha);  // a disc with a soft edge
void line(float x0, float y0, float x1, float y1, float width, uint32_t rgb, float alpha = 1);  // square ends, so pieces of a curve don't overlap
void gradient(uint32_t top, uint32_t bottom);  // the whole picture, dithered

enum class Align { left, center, right };
float textWidth(int px, const char *s, size_t len = SIZE_MAX);
void text(int px, float x, float baseline, const char *s, uint32_t rgb, float alpha = 1, Align align = Align::center, size_t len = SIZE_MAX);

}  // namespace gfx
