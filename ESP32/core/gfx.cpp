#include "gfx.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#include <algorithm>
#include <iterator>
#include <mutex>

using std::clamp;
using std::max;
using std::min;

namespace gfx {

namespace {

struct Picture {
  uint32_t at;
  int16_t ox, oy;
  uint16_t w, h, boxW, boxH, flags, pad;
  uint32_t pad2;
};
static_assert(sizeof(Picture) == 24);
struct Glyph {
  uint32_t at;
  uint32_t code;
  uint16_t advance;  // 64ths of a pixel
  int16_t left, top;
  uint8_t w, h;
};
static_assert(sizeof(Glyph) == 16);

constexpr float S = SCALE;
enum : uint16_t { SHAPE_ONLY = 1, RUNS = 2 };  // Picture::flags

thread_local uint16_t *fb;  // as if the whole screen were there
thread_local int clipTop, clipBottom;
thread_local float shiftX = 0, shiftY = 0, fade = 1;  // in the screen's own pixels
const uint8_t *art;
const Picture *pictures;
const Glyph *glyphs;

inline uint16_t pack(uint32_t rgb) { return (uint16_t)((rgb >> 8 & 0xF800) | (rgb >> 5 & 0x07E0) | (rgb >> 3 & 0x1F)); }

// Mixes c over d; a is 0...32. Red and blue go through one multiplication, green through the other.
inline uint16_t mix(uint32_t d, uint32_t c, uint32_t a) {
  const uint32_t rb = d & 0xF81F, g = d & 0x07E0;
  return (uint16_t)(((rb + (((c & 0xF81F) - rb) * a >> 5)) & 0xF81F) | ((g + (((c & 0x07E0) - g) * a >> 5)) & 0x07E0));
}
inline uint32_t to32(uint32_t a255) { return (a255 * 32 + 160) >> 8; }

inline int alpha256(float alpha) { return clamp((int)(alpha * fade * 256 + 0.5f), 0, 256); }

inline void put(uint16_t *p, uint16_t c, uint32_t a) {
  if (a >= 32)
    *p = c;
  else if (a)
    *p = mix(*p, c, a);
}

// n pixels of one colour.
inline void span(uint16_t *p, int n, uint16_t c, uint32_t a) {
  if (a >= 32)
    std::fill_n(p, n, c);
  else if (a)
    for (; n > 0; n--, p++) *p = mix(*p, c, a);
}

// Calls shade(x, y) (0...1 coverage) for each pixel's middle inside the bounds, and paints it.
template <typename F>
void cover(float x0, float y0, float x1, float y1, uint32_t rgb, float alpha, F shade) {
  const int a = alpha256(alpha);
  if (!a)
    return;
  const uint16_t c = pack(rgb);
  const int l = max(0, (int)floorf(x0 + shiftX)), r = min(PIXELS, (int)ceilf(x1 + shiftX));
  const int t = max(clipTop, (int)floorf(y0 + shiftY)), b = min(clipBottom, (int)ceilf(y1 + shiftY));
  for (int y = t; y < b; y++) {
    uint16_t *p = fb + y * PIXELS + l;
    const float fy = y + 0.5f - shiftY;
    for (int x = l; x < r; x++, p++) {
      const float s = shade(x + 0.5f - shiftX, fy);
      if (s > 0)
        put(p, c, (uint32_t)(min(s, 1.0f) * a) >> 3);
    }
  }
}

// ---- pictures kept as runs (see make_art.py, runs()) ----

enum Kind { gap, flat, colors, blend, tint };

void blitRuns(const Picture &q, int x, int y, bool mirror, int a) {
  const uint32_t *rows = (const uint32_t *)(art + q.at);
  const int t = max(clipTop, y), b = min(clipBottom, y + q.h);
  if (x >= PIXELS || x + q.w <= 0)
    return;
  const int step = mirror ? -1 : 1;
  for (int v = t; v < b; v++) {
    const uint16_t *p = (const uint16_t *)(art + q.at + rows[v - y]);
    uint16_t *line = fb + v * PIXELS;
    for (int pos = 0; pos < q.w;) {
      const int n = *p & 0x1FFF, kind = *p >> 13;
      p++;
      const int sx = mirror ? x + q.w - 1 - pos : x + pos;  // where its first pixel goes
      const int skip = max(0, mirror ? sx - (PIXELS - 1) : -sx), end = min(n, mirror ? sx + 1 : PIXELS - sx);
      uint16_t *d = line + sx + step * skip;
      pos += n;
      switch (kind) {
        case gap: break;
        case flat: {
          const uint16_t c = *p++;
          for (int i = skip; i < end; i++, d += step) put(d, c, (uint32_t)a >> 3);
          break;
        }
        case colors:
          for (int i = skip; i < end; i++, d += step) put(d, p[i], (uint32_t)a >> 3);
          p += n;
          break;
        case blend: {
          const uint8_t *m = (const uint8_t *)(p + n);
          for (int i = skip; i < end; i++, d += step) put(d, p[i], to32((uint32_t)(m[i] * a) >> 8));
          p += n + (n + 1) / 2;
          break;
        }
        default: {
          const uint16_t c = *p++;
          const uint8_t *m = (const uint8_t *)p;
          for (int i = skip; i < end; i++, d += step) put(d, c, to32((uint32_t)(m[i] * a) >> 8));
          p += (n + 1) / 2;
        }
      }
    }
  }
}

// A picture with every pixel at hand, for turning and resizing. The ones kept as runs are unpacked
// for that, and the last few stay unpacked.
struct Open { const uint16_t *color; const uint8_t *alpha; };
struct Unpacked { int id = -1; uint32_t used = 0; size_t size = 0; uint8_t *data = nullptr; };
constexpr size_t UNPACKED_MOST = 5 * 1024 * 1024;
Unpacked unpacked[32];
uint32_t frameCount = 1;
std::mutex unpacking;

void unpack(const Picture &q, uint8_t *to) {
  uint16_t *c = (uint16_t *)to;
  uint8_t *m = to + q.w * q.h * 2;
  memset(to, 0, (size_t)q.w * q.h * 3);
  const uint32_t *rows = (const uint32_t *)(art + q.at);
  for (int y = 0; y < q.h; y++) {
    const uint16_t *p = (const uint16_t *)(art + q.at + rows[y]);
    for (int pos = 0; pos < q.w;) {
      const int n = *p & 0x1FFF, kind = *p >> 13;
      p++;
      if (kind == flat || kind == tint) {
        std::fill(c, c + n, *p++);
      } else if (kind != gap) {
        memcpy(c, p, (size_t)n * 2);
        p += n;
      }
      if (kind == flat || kind == colors) {
        memset(m, 255, (size_t)n);
      } else if (kind != gap) {
        memcpy(m, p, (size_t)n);
        p += (n + 1) / 2;
      }
      c += n, m += n, pos += n;
    }
  }
}

Open open(int id) {
  const Picture &q = pictures[id];
  if (q.flags & SHAPE_ONLY)
    return {nullptr, art + q.at};
  if (!(q.flags & RUNS))
    return {(const uint16_t *)(art + q.at), art + q.at + q.w * q.h * 2};
  const std::lock_guard<std::mutex> lock(unpacking);
  Unpacked *place = nullptr;
  for (Unpacked &u : unpacked)
    if (u.id == id)
      place = &u;
  if (!place) {
    const size_t size = (size_t)q.w * q.h * 3;
    uint8_t *data = nullptr;
    for (;;) {
      size_t total = size;
      Unpacked *oldest = nullptr;
      place = nullptr;
      for (Unpacked &u : unpacked) {
        total += u.size;
        if (!u.data)
          place = &u;
        else if (u.used != frameCount && (!oldest || u.used < oldest->used))
          oldest = &u;
      }
      if (place && total <= UNPACKED_MOST && (data = (uint8_t *)malloc(size)))
        break;
      if (!oldest)
        return {nullptr, nullptr};
      free(oldest->data);
      *oldest = {};
    }
    unpack(q, data);
    *place = {id, 0, size, data};
  }
  place->used = frameCount;
  return {(const uint16_t *)place->data, place->data + q.w * q.h * 2};
}

// The picture as it is (or mirrored), on whole pixels.
void blit(const Picture &q, int x, int y, bool mirror, int a) {
  if (q.flags & RUNS)
    return blitRuns(q, x, y, mirror, a);
  const uint16_t *color = (const uint16_t *)(art + q.at);
  const uint8_t *alpha = art + q.at + q.w * q.h * 2;
  const int l = max(0, x), r = min(PIXELS, x + q.w), t = max(clipTop, y), b = min(clipBottom, y + q.h);
  const int step = mirror ? -1 : 1;
  for (int v = t; v < b; v++) {
    uint16_t *d = fb + v * PIXELS + l;
    const int at = (v - y) * q.w + (mirror ? q.w - 1 - (l - x) : l - x);
    const uint16_t *c = color + at;
    const uint8_t *m = alpha + at;
    if (a == 256) {
      for (int n = r - l; n > 0; n--, d++, c += step, m += step) {
        if (*m == 255)
          *d = *c;
        else if (*m)
          *d = mix(*d, *c, to32(*m));
      }
    } else {
      for (int n = r - l; n > 0; n--, d++, c += step, m += step)
        if (*m)
          put(d, *c, to32(*m * a >> 8));
    }
  }
}

// A shape in one colour: a letter, an icon.
void shape(const uint8_t *m, int x0, int y0, int w, int h, uint16_t c, int a) {
  const int l = max(0, -x0), r = min(w, PIXELS - x0);
  for (int y = max(0, clipTop - y0); y < min(h, clipBottom - y0); y++) {
    uint16_t *d = fb + (y0 + y) * PIXELS + x0;
    for (int x = l; x < r; x++)
      if (const uint32_t v = m[y * w + x])
        put(d + x, c, to32(v * (uint32_t)a >> 8));
  }
}

}  // namespace

void target(uint16_t *rows, int top, int bottom) {
  fb = rows - top * PIXELS;
  clipTop = top;
  clipBottom = bottom;
}
void newFrame() { frameCount++; }

bool openArt(const uint8_t *data, size_t size) {
  uint32_t head[8];
  if (size < sizeof head)
    return false;
  memcpy(head, data, sizeof head);
  if (memcmp(head, "TART", 4) || head[1] != 1 || head[2] != A_COUNT || head[4] > size || head[5] != ART_CRC[SCALE - 1])
    return false;
  art = data;
  pictures = (const Picture *)(data + 32);
  glyphs = (const Glyph *)(data + head[6]);
  return true;
}

Shift::Shift(float x, float y, float alpha) : x_(shiftX), y_(shiftY), alpha_(fade) {
  shiftX += x * S;
  shiftY += y * S;
  fade *= clamp(alpha, 0.0f, 1.0f);
}
Shift::~Shift() {
  shiftX = x_;
  shiftY = y_;
  fade = alpha_;
}

float boxWidth(int id) { return pictures[id].boxW / S; }

void sprite(int id, float cx, float cy, const Pose &o) {
  const Picture &q = pictures[id];
  const int a = alpha256(o.alpha);
  if (!a || o.sx == 0 || o.sy == 0)
    return;
  const float left = cx * S + shiftX - q.boxW * 0.5f, top = cy * S + shiftY - q.boxH * 0.5f;
  if (o.turn == 0 && o.sy == 1 && fabsf(o.sx) == 1) {
    const int y = (int)floorf(top + 0.5f) + q.oy;
    if (o.sx > 0)
      blit(q, (int)floorf(left + 0.5f) + q.ox, y, false, a);
    else  // mirrored around ax
      blit(q, (int)floorf(left + (2 * o.ax - 1) * q.boxW + 0.5f) + q.boxW - q.ox - q.w, y, true, a);
    return;
  }
  // Turned or resized: for each pixel on screen, the four picture pixels around where it comes from.
  const float px = left + q.boxW * o.ax, py = top + q.boxH * o.ay;
  const float rad = o.turn * (float)(M_PI / 180), cs = cosf(rad), sn = sinf(rad);
  float x0 = 1e9f, y0 = 1e9f, x1 = -1e9f, y1 = -1e9f;
  for (int i = 0; i < 4; i++) {
    const float u = (q.ox + (i & 1 ? q.w : 0) - q.boxW * o.ax) * o.sx, v = (q.oy + (i & 2 ? q.h : 0) - q.boxH * o.ay) * o.sy;
    const float x = px + u * cs - v * sn, y = py + u * sn + v * cs;
    x0 = min(x0, x), x1 = max(x1, x), y0 = min(y0, y), y1 = max(y1, y);
  }
  const int l = max(0, (int)floorf(x0)), r = min(PIXELS, (int)ceilf(x1) + 1), t = max(clipTop, (int)floorf(y0)), b = min(clipBottom, (int)ceilf(y1) + 1);
  if (l >= r || t >= b)
    return;
  const auto [color, alpha] = open(id);
  if (!color)
    return;
  constexpr float ONE = 65536;
  const int32_t dudx = (int32_t)(cs / o.sx * ONE), dvdx = (int32_t)(-sn / o.sy * ONE);
  for (int y = t; y < b; y++) {
    const float dx = l + 0.5f - px, dy = y + 0.5f - py;
    int32_t u = (int32_t)(((dx * cs + dy * sn) / o.sx + q.boxW * o.ax - q.ox - 0.5f) * ONE);
    int32_t v = (int32_t)(((-dx * sn + dy * cs) / o.sy + q.boxH * o.ay - q.oy - 0.5f) * ONE);
    uint16_t *d = fb + y * PIXELS + l;
    for (int x = l; x < r; x++, d++, u += dudx, v += dvdx) {
      const int iu = u >> 16, iv = v >> 16;
      if (iu < -1 || iv < -1 || iu >= q.w || iv >= q.h)
        continue;
      if (iu >= 0 && iv >= 0 && iu < q.w - 1 && iv < q.h - 1) {  // inside a plain area: no mixing needed
        const int at = iv * q.w + iu;
        const uint32_t all = alpha[at] & alpha[at + 1] & alpha[at + q.w] & alpha[at + q.w + 1];
        if (all == 255 && a == 256 && color[at] == color[at + 1] && color[at] == color[at + q.w] && color[at] == color[at + q.w + 1]) {
          *d = color[at];
          continue;
        }
      }
      const uint32_t fu = u >> 11 & 31, fv = v >> 11 & 31;
      uint32_t sumA = 0, sumR = 0, sumG = 0, sumB = 0;
      for (int k = 0; k < 4; k++) {
        const int su = iu + (k & 1), sv = iv + (k >> 1);
        if (su < 0 || sv < 0 || su >= q.w || sv >= q.h)
          continue;
        const int at = sv * q.w + su;
        const uint32_t m = alpha[at] * (k & 1 ? fu : 32 - fu) * (k >> 1 ? fv : 32 - fv);  // up to 255 << 10
        if (!m)
          continue;
        const uint32_t c = color[at];
        sumA += m;
        sumR += m * (c >> 11);
        sumG += m * (c >> 5 & 63);
        sumB += m * (c & 31);
      }
      if (sumA < 1024)
        continue;
      const uint32_t f = (uint32_t)a;  // sums are x 255 << 10
      const uint32_t cover8 = (sumA >> 10) * f >> 8;  // 0...255
      const uint32_t keep = 255 - cover8, dst = *d;
      const uint32_t rr = ((sumR >> 10) * f >> 8) + (dst >> 11) * keep + 127;
      const uint32_t gg = ((sumG >> 10) * f >> 8) + (dst >> 5 & 63) * keep + 127;
      const uint32_t bb = ((sumB >> 10) * f >> 8) + (dst & 31) * keep + 127;
      *d = (uint16_t)(min<uint32_t>(rr / 255, 31) << 11 | min<uint32_t>(gg / 255, 63) << 5 | min<uint32_t>(bb / 255, 31));
    }
  }
}

void stencil(int id, float cx, float cy, uint32_t rgb, float alpha) {
  const Picture &q = pictures[id];
  const int a = alpha256(alpha);
  const uint16_t c = pack(rgb);
  const int x0 = (int)floorf(cx * S + shiftX - q.boxW * 0.5f + 0.5f) + q.ox, y0 = (int)floorf(cy * S + shiftY - q.boxH * 0.5f + 0.5f) + q.oy;
  if (y0 < clipBottom && y0 + q.h > clipTop)
    if (const uint8_t *m = open(id).alpha)
      shape(m, x0, y0, q.w, q.h, c, a);
}

void fill(uint32_t rgb, float alpha) {
  const int a = alpha256(alpha) >> 3;
  const uint16_t c = pack(rgb);
  uint16_t *const from = fb + clipTop * PIXELS, *const to = fb + clipBottom * PIXELS;
  if (a >= 32)
    std::fill(from, to, c);
  else if (a)
    for (uint16_t *p = from; p < to; p++) *p = mix(*p, c, a);
}

void rect(float x, float y, float w, float h, uint32_t rgb, float alpha) {
  const int l = max(0, (int)floorf(x * S + shiftX)), r = min(PIXELS, (int)ceilf((x + w) * S + shiftX));
  const int t = max(clipTop, (int)floorf(y * S + shiftY)), b = min(clipBottom, (int)ceilf((y + h) * S + shiftY));
  for (int v = t; v < b && l < r; v++) span(fb + v * PIXELS + l, r - l, pack(rgb), (uint32_t)alpha256(alpha) >> 3);
}

void roundRect(float x, float y, float w, float h, float r, uint32_t rgb, float alpha) {
  x *= S, y *= S, w *= S, h *= S;
  r = min(r * S, min(w, h) / 2);
  const float cx = x + w / 2, cy = y + h / 2, hw = w / 2 - r, hh = h / 2 - r;
  const auto shade = [=](float px, float py) {
    const float dx = fabsf(px - cx) - hw, dy = fabsf(py - cy) - hh;
    if (dx <= 0 || dy <= 0)
      return min(1.0f, r + 0.5f - max(dx, dy));
    return r + 0.5f - sqrtf(dx * dx + dy * dy);
  };
  const int a = alpha256(alpha);
  const uint16_t c = pack(rgb);
  const int l = max(0, (int)floorf(x + shiftX)), e = min(PIXELS, (int)ceilf(x + w + shiftX));
  const int t = max(clipTop, (int)floorf(y + shiftY)), b = min(clipBottom, (int)ceilf(y + h + shiftY));
  for (int v = t; v < b; v++) {
    uint16_t *line = fb + v * PIXELS;
    const float fy = v + 0.5f - shiftY, dy = fabsf(fy - cy) - hh;
    const auto edge = [&](int from, int to) {
      for (int u = from; u < to; u++)
        if (const float s = shade(u + 0.5f - shiftX, fy); s > 0)
          put(line + u, c, (uint32_t)(min(s, 1.0f) * a) >> 3);
    };
    // All but the ends of a row are alike. (A pixel less on either side, for the rounding.)
    const float half = dy <= 0 ? hw + r - 0.5f : hw;
    const int m0 = clamp((int)ceilf(cx - half + shiftX) + 1, l, max(l, e)), m1 = clamp((int)floorf(cx + half + shiftX) - 1, m0, max(m0, e));
    if (r < 1 || m1 == m0) {
      edge(l, e);
      continue;
    }
    edge(l, m0);
    span(line + m0, m1 - m0, c, (uint32_t)(clamp(r + 0.5f - max(dy, 0.0f), 0.0f, 1.0f) * a) >> 3);
    edge(m1, e);
  }
}

void disc(float cx, float cy, float r, uint32_t rgb, float alpha) {
  cx *= S, cy *= S, r *= S;
  cover(cx - r - 1, cy - r - 1, cx + r + 1, cy + r + 1, rgb, alpha,
        [=](float x, float y) { return r + 0.5f - sqrtf((x - cx) * (x - cx) + (y - cy) * (y - cy)); });
}

void ring(float cx, float cy, float r, float width, uint32_t rgb, float alpha) {
  cx *= S, cy *= S, r *= S, width *= S;
  const float o = r + width;
  cover(cx - o, cy - o, cx + o, cy + o, rgb, alpha,
        [=](float x, float y) { return width / 2 + 0.5f - fabsf(sqrtf((x - cx) * (x - cx) + (y - cy) * (y - cy)) - r); });
}

void glow(float cx, float cy, float r, float blur, uint32_t rgb, float alpha) {
  cx *= S, cy *= S, r *= S, blur *= S;
  const float o = r + blur, in = max(0.0f, r - blur), span = o - in;
  cover(cx - o, cy - o, cx + o, cy + o, rgb, alpha, [=](float x, float y) {
    const float d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy);
    if (d2 >= o * o)
      return 0.0f;
    const float t = clamp((o - sqrtf(d2)) / span, 0.0f, 1.0f);
    return t * t * (3 - 2 * t);
  });
}

void line(float x0, float y0, float x1, float y1, float width, uint32_t rgb, float alpha) {
  x0 *= S, y0 *= S, x1 *= S, y1 *= S, width *= S;
  const float r = width / 2, dx = x1 - x0, dy = y1 - y0, len2 = max(1e-6f, dx * dx + dy * dy);
  cover(min(x0, x1) - r - 1, min(y0, y1) - r - 1, max(x0, x1) + r + 1, max(y0, y1) + r + 1, rgb, alpha, [=](float x, float y) {
    const float t = ((x - x0) * dx + (y - y0) * dy) / len2;
    if (t < 0 || t >= 1)
      return 0.0f;
    const float ex = x - x0 - t * dx, ey = y - y0 - t * dy;
    return r + 0.5f - sqrtf(ex * ex + ey * ey);
  });
}

void gradient(uint32_t top, uint32_t bottom) {
  static const uint8_t bayer[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};
  const uint32_t a = (uint32_t)alpha256(1) >> 3;
  if (!a)
    return;
  const int oy = (int)floorf(shiftY + 0.5f);
  for (int y = max(clipTop, oy); y < min(clipBottom, PIXELS + oy); y++) {
    const int f = y - oy;
    int c[3];  // 8.4 fixed point
    for (int i = 0; i < 3; i++) {
      const int s = 16 - i * 8, p = top >> s & 255, q = bottom >> s & 255;
      c[i] = p * 16 + (q - p) * 16 * f / (PIXELS - 1);
    }
    uint16_t four[4];
    for (int x = 0; x < 4; x++) {
      const int d = bayer[y & 3][x];
      four[x] = (uint16_t)(min((c[0] + d * 8) >> 7, 31) << 11 | min((c[1] + d * 4) >> 6, 63) << 5 | min((c[2] + d * 8) >> 7, 31));
    }
    uint16_t *p = fb + y * PIXELS;
    if (a >= 32) {
      uint32_t two[2];
      memcpy(two, four, sizeof two);
      for (uint32_t *w = (uint32_t *)p, *end = w + PIXELS / 2; w < end; w += 2) w[0] = two[0], w[1] = two[1];
      continue;
    }
    for (int x = 0; x < PIXELS; x++) p[x] = mix(p[x], four[x & 3], a);
  }
}

// ---- text ----

static const FontRow &font(int px) {
  for (const FontRow &r : FONT_ROWS)
    if (r.px >= px)
      return r;
  return FONT_ROWS[std::size(FONT_ROWS) - 1];
}

// The next letter of UTF-8 text.
static uint32_t next(const char *&s) {
  const uint8_t c = (uint8_t)*s++;
  int more = c >= 0xE0 ? 2 : c >= 0xC0 ? 1 : 0;
  uint32_t v = c >= 0xE0 ? c & 15 : c >= 0xC0 ? c & 31 : c;
  while (more-- && *s) v = v << 6 | ((uint8_t)*s++ & 63);
  return v;
}

static const Glyph *glyph(const FontRow &f, uint32_t code) {
  if (code >= 32 && code < 127)
    return &glyphs[f.first + code - 32];
  for (int i = 95; i < f.count; i++)
    if (glyphs[f.first + i].code == code)
      return &glyphs[f.first + i];
  return &glyphs[f.first + '?' - 32];
}

float textWidth(int px, const char *s, size_t len) {
  const FontRow &f = font(px);
  int w = 0;
  for (const char *p = s; *p && (size_t)(p - s) < len;) w += glyph(f, next(p))->advance;
  return w / (64 * S);
}

void text(int px, float x, float baseline, const char *s, uint32_t rgb, float alpha, Align align, size_t len) {
  const FontRow &f = font(px);
  const int a = alpha256(alpha);
  if (!a)
    return;
  const uint16_t c = pack(rgb);
  if (align != Align::left)
    x -= textWidth(px, s, len) * (align == Align::center ? 0.5f : 1);
  int pen = (int)((x * S + shiftX) * 64);
  const int base = (int)floorf(baseline * S + shiftY + 0.5f);
  if (base - px * SCALE * 2 >= clipBottom || base + px * SCALE <= clipTop)
    return;
  for (const char *p = s; *p && (size_t)(p - s) < len;) {
    const Glyph *g = glyph(f, next(p));
    const int x0 = ((pen + 32) >> 6) + g->left, y0 = base + g->top;
    shape(art + g->at, x0, y0, g->w, g->h, c, a);
    pen += g->advance;
  }
}

}  // namespace gfx
