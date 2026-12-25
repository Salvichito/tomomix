// The room, the meadow, the pet and everything it does: the board's version of the app's
// TomoScene.kt, with the same numbers. Positions are fractions of the 240-pixel screen.
#include <math.h>
#include <stdlib.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <iterator>

#include "game.h"
#include "gfx.h"

using gfx::Pose;
using std::clamp;
using std::max;
using std::min;

namespace {

constexpr float SIDE = gfx::SIDE, K = SIDE / 300;
constexpr float FEET = 415.f / 596, CENTER = 306.f / 596, BASELINE = 442.f / 512;
constexpr float W = SIDE * 0.8f, H = SIDE * 0.64f, SIZE = H * 0.86f;  // the stage, and the pet's square on it
constexpr float POOP = H * 0.52f;
constexpr float STAGE_X = SIDE * CENTER - W / 2, STAGE_Y = SIDE * FEET + SIZE * (1 - BASELINE) - H;
constexpr float PI = (float)M_PI;
constexpr double FALL_START = 3.5, BURST_SECONDS = 0.9;
constexpr float HOVER_X = 0.5f, HOVER_Y = 0.17f, LANDING_X = 0.5f, LANDING_Y = 367.f / 596;

struct At { float x, y; };

enum PoseId : uint8_t { idle, blink, eat1, eat2, refuse, happy, sick, look, lookRight, asleep_ = eat1, sad_ = sick };

int64_t floorDiv(double a, double b) { return (int64_t)floor(a / b); }
bool alternate(double e, double step) { return (int64_t)(e / step) % 2 == 0; }

const InkBox &ink(int c) { return INK_BOXES[c]; }
float midX(const InkBox &b) { return b.x + b.w / 2; }
float midY(const InkBox &b) { return b.y + b.h / 2; }

double smooth(double x) {
  const double t = clamp(x, 0.0, 1.0);
  return t * t * t * (t * (t * 6 - 15) + 10);
}

// How far the pet has stepped, in words the drawing understands.
struct Look {
  int character;
  uint8_t pose = idle;
  float x = 0, y = 0;
  bool sleeping = false;
};

float grumpyX(int step) { return (float)step * 0.06f * W; }

}  // namespace

// ---- where things are ----

namespace scene {

uint64_t shuffle(int64_t n) {
  TomoRandom r{(uint64_t)n};
  return r.next();
}

float scaleOf(TomoCharacter c) {
  static const float by[] = {0.38f, 0.48f, 0.58f, 0.7f};
  return by[(int)stageOf(c)];
}

bool shootingStar(double t, Star &out) {
  constexpr double period = 3.2, flight = 1.6;
  const int64_t n = floorDiv(t, period);
  const double e = t - (double)n * period;
  if (e >= flight)
    return false;
  TomoRandom rng{(uint64_t)n * 0x9E3779B97F4A7C15ull + 17};
  out.leftward = rng.unit() < 0.5;
  const double y0 = 0.3 + rng.unit() * 0.22, lift = 0.14 + rng.unit() * 0.06, p = e / flight;
  const double q = p < 0.5 ? 4 * p * p * p : 1 - pow(-2 * p + 2, 3) / 2;
  const double x = -0.1 + 1.2 * q;
  out.x = out.leftward ? 1 - x : x;
  out.y = y0 - lift * 4 * q * (1 - q) + 0.08 * q;
  return true;
}

Walk wander(double t, double jumpChance) {
  constexpr int perLeg = 8, reach = 4;
  const int64_t beats = floorDiv(t, 0.5), leg = beats >= 0 ? beats / perLeg : (beats - perLeg + 1) / perLeg;
  const int into = (int)(beats - leg * perLeg);
  const auto spot = [](int64_t n) { return (int)(shuffle(n) % (2 * reach + 1)) - reach; };
  const auto depthSpot = [](int64_t n) { return (int)(shuffle(n * 31 + 5) % 5) - 2; };
  const int from = spot(leg - 1), distance = spot(leg) - from;
  const int moved = min(abs(distance), into) * (distance < 0 ? -1 : 1);
  const int fromDepth = depthSpot(leg - 1), deep = depthSpot(leg) - fromDepth;
  Walk w;
  w.x = (float)(from + moved) * 0.06f;
  w.depth = fromDepth + min(abs(deep), into) * (deep < 0 ? -1 : 1);
  w.heading = into < abs(distance) ? (distance < 0 ? -1 : 1) : 0;
  w.jump = 0;
  const int travel = max(abs(distance), abs(deep)), wait = perLeg - travel;
  if (jumpChance <= 0 || wait < 2)
    return w;
  const uint64_t roll = shuffle(leg * 7919 + 1);
  if ((double)(roll % 1000) / 1000 >= jumpChance)
    return w;
  const int start = travel + (int)(roll / 1000 % (uint64_t)(wait - 1));
  w.jump = into == start ? 1 : into == start + 1 ? 2 : 0;
  return w;
}

float petCenterX(const TomoBrain &b, double t, int grumpyStep) {
  const float x = b.sick ? 0 : b.misbehaving && !b.asleep ? (float)grumpyStep * 0.06f : wander(t * (b.isOld ? 0.7 : 1), 0).x;
  return SIDE * CENTER + x * W;
}

bool petHit(const TomoBrain &b, double t, float x, float y, int grumpyStep) {
  const float cx = petCenterX(b, t, grumpyStep);
  const int depth = b.sick || (b.misbehaving && !b.asleep) ? 0 : wander(t * (b.isOld ? 0.7 : 1), 0).depth;
  const float feet = SIDE * FEET + (float)depth * SIZE * 0.035f, body = SIZE * scaleOf(b.character) + SIZE * 0.12f;
  return fabsf(x - cx) <= body * 0.6f && y >= feet - body && y <= feet + SIZE * 0.06f;
}

// The middle of the poop's body on a spot (right to left).
static At bodyCenter(int spot, bool big) {
  static const At spots[4] = {{0.904f, 0.731f}, {0.7296f, 0.806f}, {0.2704f, 0.806f}, {0.096f, 0.731f}};
  return {spots[spot].x * SIDE, spots[spot].y * SIDE - POOP * (big ? 0.18f : 0.23f)};
}

int poopHit(const Piles &piles, float x, float y) {
  int best = -1;
  float nearest = 1e9f;
  for (int i = 0; i < 4; i++) {
    if (!piles.at[i])
      continue;
    const bool big = piles.at[i] > 1;
    const At b = bodyCenter(i, big);
    const float d = hypotf(x - b.x, y - b.y);
    if (d <= max(16.0f, POOP * (big ? 0.34f : 0.28f)) && d < nearest)
      best = i, nearest = d;
  }
  return best;
}

}  // namespace scene

namespace {

using namespace scene;

// ---- sky, room, meadow ----

enum TimeOfDay { morning, day, evening, night };
TimeOfDay timeOfDay(int64_t at) {
  const int h = (int)(at / 3600000 % 24);
  return h >= 6 && h <= 9 ? morning : h >= 10 && h <= 16 ? day : h >= 17 && h <= 19 ? evening : night;
}

void nightSky(int64_t ms) {
  struct Twinkle { int32_t period; float phase; };
  static const auto twinkles = [] {
    std::array<Twinkle, std::size(NIGHT_STARS)> all;
    TomoRandom rng{7};
    for (Twinkle &t : all) {
      t.period = (int32_t)((5 + rng.unit() * 6) * 1000);
      t.phase = (float)(rng.unit() * 2 * M_PI);
    }
    return all;
  }();
  gfx::rect(0, 0, SIDE, SIDE, gfx::INK);
  constexpr float s = SIDE / 596;
  for (size_t i = 0; i < std::size(NIGHT_STARS); i++) {
    const NightStar &star = NIGHT_STARS[i];
    const float shine = (sinf(2 * PI * (float)(ms % twinkles[i].period) / (float)twinkles[i].period + twinkles[i].phase) + 1) / 2;
    gfx::disc(star.x * s, star.y * s, star.r * s, 0xF9FA93, 0.15f + 0.85f * shine);
  }
}

void sky(int64_t at, int64_t ms) {
  switch (timeOfDay(at)) {
    case morning: gfx::gradient(0xFFD9A8, 0xBFE0F7); break;
    case day: gfx::gradient(0x8CCCF7, 0xC7E8FC); break;
    case evening: gfx::gradient(0xFA9E7A, 0x8C6BB3); break;
    case night: nightSky(ms); break;
  }
}

void plant(bool down, int64_t ms) {
  static std::atomic<int64_t> changed{0};  // when, times two, plus which way it went: one number, as two tasks may be drawing
  if ((changed & 1) != down)
    changed = ms * 2 + down;
  const double e = (double)(ms - changed / 2) / 1000;
  const double q = clamp(e / (down ? 0.4 : 0.5), 0.0, 1.0);
  const float angle = (float)(down ? -90 * q * q : -90 * (1 - q) * (1 - q));
  Pose p{.ax = 469.5f / 596, .ay = 373.f / 596, .turn = angle};
  const float drop = 0.02f * SIDE;
  gfx::sprite(angle != 0 ? A_PLANT_SHADOW_TIP : A_PLANT_SHADOW, SIDE / 2 + drop * 0.4f, SIDE / 2 + drop, p);
  gfx::sprite(angle != 0 ? A_PLANT_TIP : A_PLANT, SIDE / 2, SIDE / 2, p);
}

void place(int id) { gfx::sprite(id, SIDE / 2, SIDE / 2); }

void room(const Game &g, int64_t at, bool outdoors, int64_t ms, bool plantDown, int left, int right, float nightFade = 0) {
  sky(at, ms);
  if (nightFade > 0) {
    gfx::Shift s(0, 0, nightFade);
    nightSky(ms);
  }
  if (outdoors) {
    place(A_OUTDOORS);
    place(A_OUTDOORS_FLOWERS_RIGHT_0 + clamp(right, 0, 6));
    place(A_OUTDOORS_FLOWERS_LEFT_0 + clamp(left, 0, 6));
  } else {
    place(A_ROOM);
    plant(plantDown, g.paused() ? g.frozenAt : ms);
  }
}

void meadow() {
  place(A_OUTDOORS_BIRTH);
  place(A_OUTDOORS_BIRTH_FLOWERS_RIGHT);
  place(A_OUTDOORS_BIRTH_FLOWERS_LEFT);
}

// ---- the pet ----

int petArt(int character, int pose) { return character * POSES_PER_CHARACTER + pose; }

void grumpy(Look &l, double t, int step) {
  l.x = grumpyX(step);
  l.pose = refuse;
  const int64_t n = floorDiv(t, 3);
  const double into = t - (double)n * 3;
  if (into < 0.5) {
    if (alternate(into, 0.125))
      l.y = -SIZE * 0.05f;
  } else if (into < 0.9) {
    l.x += (alternate(into - 0.5, 0.06) ? 1 : -1) * SIZE * 0.025f;
  } else if (into >= 1.9) {
    l.pose = n % 2 == 0 ? look : lookRight;
  }
}

Look gameLook(const FollowMe &g, int character, int64_t ms) {
  Look l{character};
  const float bounce = ms / 250 % 2 == 0 ? -SIZE * 0.1f : 0;
  if (g.intro) {
    l.pose = happy;
    l.y = bounce;
  } else if (g.cheerAt >= 0) {
    l.pose = happy;
    const int64_t e = (ms - g.cheerAt) % 500;
    l.y = e < 100 ? -SIZE * 0.08f : e < 220 ? -SIZE * 0.13f : e < 340 ? -SIZE * 0.06f : 0;
  } else if (g.step == FollowMe::result) {
    l.pose = g.reward > 0 ? happy : sad_;
    if (g.score == rules::gameRounds)
      l.y = bounce;
  } else {
    l.pose = g.lit < 0 ? idle : g.lit ? lookRight : look;
  }
  return l;
}

Look liveLook(const Game &g, const Moment *m, int64_t ms) {
  const TomoBrain &b = g.brain();
  const double t = (double)ms / 1000 * (b.isOld ? 0.7 : 1);
  if (g.screen == Screen::game)
    return gameLook(g.follow, b.character, ms);
  Look l{b.character};
  if (b.asleep) {
    l.pose = asleep_;
    l.sleeping = true;
    l.y = max(0.0f, SIDE * 0.33f - (SIDE * FEET - SIZE * BASELINE + SIZE * ink(b.character).y));
  } else if (b.sick) {
    l.pose = sick;
    const int64_t n = floorDiv(t, 2.2);
    const double into = t - (double)n * 2.2, start = (double)(shuffle(n * 977 + 3) % 100) / 100 * 1.2;
    if (into >= start && into < start + 0.36)
      l.x = (alternate(into - start, 0.06) ? 1 : -1) * SIZE * 0.025f;
  } else if (b.misbehaving) {
    grumpy(l, t, g.grumpyStep);
  } else {
    const bool calm = !b.needsCare();
    if (!calm)
      l.pose = sad_;
    else if (fmod(t, 3.7) < 0.15)
      l.pose = blink;
    const Walk w = wander(t, !calm ? 0 : b.happiness >= rules::maxLevel ? 0.6 : b.happiness * 2 > rules::maxLevel ? 0.35 : 0);
    l.x = w.x * W;
    l.y = (float)w.depth * SIZE * 0.035f;
    if (w.jump) {
      l.pose = happy;
      if (w.jump == 1)
        l.y -= SIZE * 0.12f;
    } else if (calm && w.heading && shuffle(floorDiv(t, 0.5) * 131 + 7) % 4 != 0) {
      l.pose = w.heading < 0 ? look : lookRight;
    }
  }
  if (!m || m->kind == Moment::clean)
    return l;
  const double e = m->elapsed(ms), p = m->progress(ms);
  l.sleeping = false;
  if (m->kind == Moment::poke) {
    l.pose = happy;
    l.y -= e < 0.1 ? SIZE * 0.08f : e < 0.22 ? SIZE * 0.13f : e < 0.34 ? SIZE * 0.06f : 0;
    return l;
  }
  l.x = l.y = 0;
  l.pose = idle;
  switch (m->kind) {
    case Moment::eat:
      if (e >= 0.4)
        l.pose = alternate(e - 0.4, 0.25) ? eat1 : eat2;
      break;
    case Moment::refuse:
      l.pose = refuse;
      l.x = (float)(sin(e * 30) * (1 - p)) * SIZE * 0.04f;
      break;
    case Moment::happy:
      l.pose = happy;
      l.y = -fabsf(sinf((float)p * PI * 3)) * SIZE * 0.1f;
      break;
    case Moment::sad: case Moment::confused: l.pose = sad_; break;
    case Moment::burst: l.pose = happy; break;
    case Moment::medicine:
      l.pose = sick;
      if (e >= FROG_TOOT && e < FROG_TOOT + 0.7) {
        l.pose = refuse;
        l.x = sinf((float)e * 30) * SIZE * 0.02f;
      } else if (e >= FROG_TOOT && m->flag) {
        l.pose = happy;
        l.y = -fabsf(sinf((float)(e - FROG_TOOT - 0.7) / 1.2f * PI * 2)) * SIZE * 0.08f;
      }
      break;
    case Moment::scold:
      if (e < 0.7) {
        l.pose = refuse;
        l.x = (alternate(e, 0.06) ? 1 : -1) * SIZE * 0.025f;
      } else if (e < 1.5) {
        l.pose = sad_;
        l.x = (alternate(e, 0.09) ? 1 : -1) * SIZE * 0.012f;
      } else {
        l.pose = happy;
        if (e < 1.85)
          l.y = -SIZE * 0.1f;
      }
      break;
    case Moment::evolve:
      l.character = p < 0.5 ? m->a : m->b;
      l.pose = happy;
      if (p < 0.5) {
        const float up = 1 - min(1.0f, (float)p / 0.2f);
        l.y = -SIZE * 0.1f * (1 - up * up);
      }
      break;
    case Moment::huff: {
      l.pose = refuse;
      const float from = grumpyX(m->a);
      if (e < 0.45) {
        l.x = from + (alternate(e, 0.06) ? 1 : -1) * SIZE * 0.03f;
      } else {
        const float q = min(1.0f, (float)(e - 0.45) / 0.25f);
        l.x = from + (grumpyX(m->b) - from) * q;
        l.y = -sinf(q * PI) * SIZE * 0.1f;
      }
      break;
    }
    default: break;
  }
  return l;
}

void blanket(const Look &l) {
  // How far down the drawing the blanket's edge lies, for each character (of 1025).
  static const uint16_t edges[CHARACTERS] = {169, 159, 141, 315, 351, 393, 612, 494, 486, 372, 465, 390, 528, 468, 492, 560, 304, 392};
  const InkBox &box = ink(l.character);
  const float s = SIZE * 1.163f, edge = H - SIZE + l.y + SIZE * box.y + SIZE * (float)edges[l.character] / 1025;
  gfx::sprite(A_BLANKET, W / 2 + l.x + SIZE * (midX(box) - 0.5f), edge - s * 185.5f / 596 + s / 2);
}

// ---- what floats around it. head: the middle of the top of its head ----

struct Head {
  int character;
  At at;
  const InkBox &box() const { return ink(character); }
  float top() const { return at.y - SIZE * (0.8f - scaleOf((TomoCharacter)character)); }
  At corner() const { return {at.x + SIZE * (box().x + box().w - 0.5f), top() + SIZE * box().y}; }
  At faceLeft() const { return {at.x + SIZE * (box().x - 0.5f), top() + SIZE * (box().y + box().h * 0.4f)}; }
  At middle() const { return {at.x + SIZE * (midX(box()) - 0.5f), top() + SIZE * midY(box())}; }
};

void mark(int id, const Head &h) {
  At n = {0, 0};
  switch (h.character) {
    case ADULT_1A: n = {-10, 10}; break;
    case ADULT_1C: case ADULT_2D: n = {0, 10}; break;
    case ADULT_2C: case ADULT_3D: n = {-20, 0}; break;
    default: break;
  }
  const At c = h.corner();
  gfx::sprite(id, c.x + SIZE * 0.1f + SIDE * n.x / 596, c.y - SIZE * 0.05f + SIDE * n.y / 596);
}

void thought(const Head &h, bool meal, bool snack, int64_t ms) {
  const float s = SIZE * 0.52f;
  const At c = h.corner(), n = h.character == ADULT_1A ? At{-10, 10} : At{0, 0};
  const float x = min(c.x + SIZE * 0.04f + s * (0.5f - 23.f / 256) + SIDE * n.x / 596, W * 1.1f - s / 2);
  const float y = max(c.y + SIZE * 0.1f - s * (248.f / 256 - 0.5f) + SIDE * n.y / 596, s / 2 - H * 0.12f);
  gfx::sprite(A_THOUGHT, x, y, {.alpha = 0.75f});
  const bool showMeal = meal && (!snack || ms / 800 % 2 == 0);
  gfx::sprite(showMeal ? A_MEAL_THOUGHT : A_SNACK_THOUGHT, x - s / 2 + s * 129 / 256, y - s / 2 + s * 112 / 256);
}

void explosion(float q, float side, float cx, float cy) {
  const float sc = (0.25f + 1.6f * q) * side / gfx::boxWidth(A_EVOLUTION);
  gfx::sprite(A_EVOLUTION, cx, cy, {.sx = sc, .sy = sc, .turn = 40 * q});
}

void hearts(float p, At head) {
  for (int i = 0; i < 3; i++) {
    const float local = clamp(p * 1.4f - (float)i * 0.2f, 0.0f, 1.0f);
    if (local > 0)
      gfx::sprite(A_HEART, head.x + (float)(i - 1) * SIZE * 0.18f, head.y - local * SIZE * 0.35f, {.alpha = 1 - local});
  }
}

void sparkles(float p, const Head &h, int64_t ms) {
  const InkBox &b = h.box();
  const float fade = clamp(p < 0.2f ? p / 0.2f : (1 - p) / 0.3f, 0.0f, 1.0f);
  for (int i = 0; i < 9; i++) {
    const float rx = (float)(shuffle(i * 37 + 11) % 1000) / 1000, ry = (float)(shuffle(i * 53 + 29) % 1000) / 1000;
    const float speed = 4 + (float)(i % 4) * 1.7f;
    const float shine = max(0.0f, sinf((float)(ms % 100000) / 1000 * speed + (float)i * 2.3f));
    const float s = SIZE * (0.06f + 0.07f * (float)(shuffle(i * 71) % 100) / 100);
    const float sc = (0.3f + 0.9f * shine) * s / gfx::boxWidth(A_SPARKLE);
    gfx::sprite(A_SPARKLE, h.at.x + SIZE * (b.x - 0.05f + (b.w + 0.1f) * rx - 0.5f), h.top() + SIZE * (b.y - 0.05f + (b.h + 0.05f) * ry),
                {.sx = sc, .sy = sc, .alpha = shine * fade});
  }
}

void frog(double e, At face) {
  const float side = gfx::boxWidth(A_HEALING_FROG), pane = SIDE * 0.12f / side, hopHeight = SIZE * 0.12f;
  const At spot = {face.x - SIDE * 0.03f - side * 0.1f, face.y - side * 0.12f}, home = {(0.2325f - 0.1134f) * SIDE, (0.397f - 0.1316f) * SIDE};
  constexpr double out = 0.45, there = FROG_TOOT - 0.15, leave = FROG_TOOT + 0.9, gone = FROG_SECONDS - 0.45;
  At pos = home;
  float scale = pane, hop = 0;
  bool right = false;
  const auto hops = [&](At a, At b, double q) {
    const int step = min(3, (int)(q * 3) + 1);
    pos = {a.x + (b.x - a.x) * (float)step / 3, a.y + (b.y - a.y) * (float)step / 3};
    hop = q * 3 - (step - 1) < 0.45 ? hopHeight : 0;
    return step;
  };
  if (e < out) {
    scale = pane * (e < out / 2 ? 0.5f : 1);
    right = true;
  } else if (e < there) {
    hops(home, spot, (e - out) / (there - out));
    scale = 1;
    right = true;
  } else if (e < leave) {
    pos = spot;
    scale = 1;
  } else if (e < gone) {
    scale = hops(spot, home, (e - leave) / (gone - leave)) == 3 ? pane : 1;
  } else {
    scale = pane * (e < gone + (FROG_SECONDS - gone) / 2 ? 0.5f : 0);
  }
  const float fade = (float)(e < out ? e / out : e >= gone ? max(0.0, 1 - (e - gone) / (FROG_SECONDS - gone)) : 1);
  gfx::sprite(A_HEALING_FROG, pos.x, pos.y - hop, {.sx = right ? -scale : scale, .sy = scale, .alpha = fade});
  if (e >= FROG_TOOT && e < FROG_TOOT + 1.1) {
    const float q = (float)(e - FROG_TOOT) / 1.1f, glide = 1 - (1 - q) * (1 - q), sc = 0.2f + 0.9f * glide;
    gfx::sprite(A_HEALING_CLOUD, spot.x + side * 0.3f * glide, spot.y, {.sx = sc, .sy = sc, .ax = 0.6f, .ay = 0.62f, .alpha = q < 0.65f ? 1 : (1 - q) / 0.35f});
  }
}

void effects(const Game &g, const Moment *m, const Head &h, int64_t ms) {
  const TomoBrain &b = g.brain();
  const bool playing = g.screen == Screen::game;
  if (b.asleep && !m) {
    const double e = (double)(ms % 3000) / 1000;
    for (int i = 0; i < 3; i++)
      if (e >= i * 0.6 && e < 2.4)
        gfx::sprite(A_ZZZ_1 + i, h.at.x + SIZE * 0.32f, h.at.y - SIZE * 0.2f);
  }
  const int frame = (int)(ms / 220 % 3);
  if (b.sick)
    mark(A_SICK_1 + frame, h);
  if (!b.asleep && !b.sick && !m && !playing) {
    if (b.needsCare())
      mark(A_NEEDY_1 + frame, h);
    else if (b.hunger == 1 || b.happiness == 1)
      thought(h, b.hunger == 1, b.happiness == 1, ms);
  }
  if (!m)
    return;
  const double e = m->elapsed(ms);
  const float p = (float)m->progress(ms);
  switch (m->kind) {
    case Moment::happy: case Moment::poke: hearts(p, h.at); break;
    case Moment::medicine:
      frog(e, h.faceLeft());
      if (m->flag && e >= FROG_TOOT + 0.7 && e < FROG_TOOT + 2.3)
        sparkles((float)(e - FROG_TOOT - 0.7) / 1.6f, h, ms);
      break;
    case Moment::confused: mark(A_CONFUSED_1 + frame, h); break;
    case Moment::evolve:
      if (p >= 0.15f && p < 0.55f)
        explosion((p - 0.15f) / 0.4f, SIZE * 0.9f, h.middle().x, h.middle().y);
      break;
    default: break;
  }
}

// ---- poop ----

void piece(bool big, int spot, At c, int64_t ms, const Pose &pose = {}) {
  const int art = big ? A_POOP_BIG : A_POOP_SMALL;
  gfx::sprite(art, c.x, c.y, pose);
  for (int wave = 0; wave < 3; wave++) {
    const bool flip = floorDiv((double)ms / 1000 * 1.1 + (wave + 1) * 0.37 + spot * 0.5, 1) % 2 == 1;
    gfx::sprite(art + 1 + wave * 2 + flip, c.x, c.y, pose);
  }
}

At spotCenter(int i, bool big) {
  const At b = bodyCenter(i, big);
  return {b.x - 0.1134f * SIDE, b.y - 0.1316f * SIDE};
}

// The new one: shot out to the right, off the wall, down onto its spot, a bounce or two.
void flying(double e, int spot, At to, int64_t ms) {
  constexpr double hitAt = 0.3, splat = 0.38, land = 0.82, b1 = 0.9, b2 = 1.12, b3 = 1.17, still = 1.3;
  const At from = {W / 2 + SIZE * 0.05f, H - SIZE * 0.38f}, hit = {(0.985f - 0.1134f) * SIDE - POOP * 0.3f, from.y - H * 0.18f};
  const auto part = [e](double a, double b) { return (float)((e - a) / (b - a)); };
  const auto arc = [](float u) { return 4 * u * (1 - u); };
  At at = to;
  Pose p;
  if (e < hitAt) {
    const float u = part(0, hitAt);
    at = {from.x + (hit.x - from.x) * u, from.y + (hit.y - from.y) * u - H * 0.12f * arc(u)};
    p.sx = p.sy = 0.45f + 0.55f * min(1.0f, u * 2.5f);
    p.turn = u * 540;
  } else if (e < splat) {
    at = hit;
    p = {.sx = 0.55f, .sy = 1.3f, .ax = 1};
  } else if (e < land) {
    const float u = part(splat, land), pop = H * 0.12f;
    at = {hit.x + (to.x - hit.x) * u, hit.y - pop * u + (to.y - hit.y + pop) * u * u};
    p.turn = -u * 360;
  } else if (e < b1) {
    p = {.sx = 1.35f, .sy = 0.65f, .ay = 1};
  } else if (e < b2) {
    at.y -= H * 0.14f * arc(part(b1, b2));
    p = {.sx = 0.9f, .sy = 1.1f, .ay = 1};
  } else if (e < b3) {
    p = {.sx = 1.15f, .sy = 0.85f, .ay = 1};
  } else if (e < still) {
    at.y -= H * 0.045f * arc(part(b3, still));
  }
  piece(false, spot, at, ms, p);
}

float swooshX(float p) {
  const float q = p < 0.5f ? 2 * p * p : 1 - (-2 * p + 2) * (-2 * p + 2) / 2, band = gfx::boxWidth(A_SWOOSH);
  const float from = -W * 0.15f - band / 2, to = W * 1.15f + band / 2;
  return from + (to - from) * q;
}

void poops(const Game &g, const Moment *m, int64_t ms, bool behind) {
  constexpr double wallHit = 0.3, settled = 1.3, lands = 1.4;
  const bool sweeping = m && m->kind == Moment::clean, dropping = m && m->kind == Moment::poop;
  const Piles &piles = sweeping ? m->piles : g.brain().piles(g.s.outdoors);
  const float grab = sweeping ? swooshX((float)m->progress(ms)) : -1e9f;
  const int newest = dropping ? m->a : 0;
  const double e = dropping ? m->elapsed(ms) : lands;
  const bool isFlying = e < lands && piles.at[newest] > 0;
  const bool merging = isFlying && piles.at[newest] > 1, merged = merging && e >= settled;  // onto a small one: they turn into a big one
  if (!behind) {
    for (int i = 0; i < 4; i++) {
      const bool big = piles.at[i] > 1;
      if (!piles.at[i] || (i == newest && isFlying && !merging))
        continue;
      At c = spotCenter(i, big);
      if (i == newest && merging && !merged) {
        piece(false, i, spotCenter(i, false), ms);
      } else if (i == newest && merged) {
        const float k = 1 + 0.3f * (1 - (float)((e - settled) / (lands - settled)));
        piece(true, i, c, ms, {.sx = k, .sy = k, .ay = 1});
      } else {
        c.x = max(c.x, grab);
        piece(big, i, c, ms);
      }
    }
    for (const Fling &f : g.flings) {  // tapped away
      const float fe = (float)(ms - f.start) / 1000;
      if (f.outdoors != g.s.outdoors || fe < 0 || fe >= (float)FLING_SECONDS)
        continue;
      const At c = spotCenter(f.spot, f.big);
      if (fe < 0.08f) {
        piece(f.big, f.spot, c, ms, {.sx = 1.25f, .sy = 0.75f, .ay = 1});
      } else {
        const float u = (fe - 0.08f) / ((float)FLING_SECONDS - 0.08f);
        const bool right = f.spot < 2;
        const float target = right ? (1.2f - 0.1134f) * SIDE : -(0.2f + 0.1134f) * SIDE;
        piece(f.big, f.spot, {c.x + (target - c.x) * u, c.y - H * 0.7f * u + H * 0.4f * u * u}, ms, {.turn = (right ? 600 : -600) * u});
      }
    }
  }
  if (isFlying && !merged && behind == (e < wallHit)) {
    At to = spotCenter(newest, false);
    if (merging)
      to.y -= POOP * 0.17f;
    flying(e, newest, to, ms);
  }
}

// Poop in the other place: its smell drifts in from the left.
void otherSmell(int n, int64_t ms) {
  const double t = (double)ms / 1000;
  for (int s = 0; s < (n > 4 ? 2 : 1); s++) {
    const float u = (float)fmod(t / 3.2 + s * 0.5, 1);
    for (int wave = 0; wave < 3; wave++) {
      const bool flip = floorDiv(t * 1.1 + (wave + 1) * 0.37 + s * 0.5, 1) % 2 == 1;
      gfx::sprite(A_POOP_SMALL_WAVE_1 + wave * 2 + flip, -0.1134f * SIDE + POOP * (0.1f + 0.45f * u), H * (0.5f - 0.15f * u + 0.16f * (float)s),
                  {.alpha = u < 0.25f ? u / 0.25f : (1 - u) / 0.75f});
    }
  }
}

void swoosh(const Moment &m, int64_t ms) {
  const float x = swooshX((float)m.progress(ms)), y = H * (0.5f - 0.1316f) / 0.64f, t = (float)(ms % 100000) / 1000;
  gfx::sprite(A_SWOOSH, x, y);
  static const At middles[8] = {{0.677f, 0.106f}, {0.677f, 0.411f}, {0.677f, 0.722f}, {0.677f, 0.959f}, {0.328f, 0.025f}, {0.328f, 0.249f}, {0.328f, 0.560f}, {0.328f, 0.871f}};
  for (int i = 1; i <= 8; i++) {
    const float shine = fabsf(sinf(t * (5 + (float)(i * 7 % 5) * 1.6f) + (float)i * 1.7f)) * (0.75f + 0.25f * sinf(t * 2.3f + (float)i));
    const float sc = 0.35f + 0.75f * shine;
    gfx::sprite(A_SWOOSH_SPARKLE_1 + i - 1, x, y, {.sx = sc, .sy = sc, .ax = middles[i - 1].x, .ay = middles[i - 1].y});
  }
}

void stage(const Game &g, const Moment *m, int64_t ms) {
  const TomoBrain &b = g.brain();
  gfx::Shift shift(STAGE_X, STAGE_Y);
  const Look l = liveLook(g, m, ms);
  if (m && m->kind == Moment::eat) {
    const double e = m->elapsed(ms);
    const int eaten = e < 0.4 ? 0 : (int)((e - 0.4) / 0.5) + 1;
    const float left = 1 - (float)min(eaten, (int)m->a) / (float)m->a;
    gfx::sprite((m->flag ? A_SNACK_1 : A_MEAL_1) + (left > 0.6f ? 0 : left > 0 ? 1 : 2), W / 2 - SIZE * 0.5f, H - SIZE * 0.23f);
  }
  if (m && m->kind == Moment::poop)
    poops(g, m, ms, true);
  const float breath = l.sleeping ? 1 + 0.025f * sinf((float)(ms % 3200) / 3200 * 2 * PI) : 1;
  gfx::sprite(petArt(l.character, l.pose), W / 2 + l.x, H - SIZE / 2 + l.y, {.sx = breath, .sy = breath, .ay = 1});
  if (l.sleeping)
    blanket(l);
  effects(g, m, {l.character, {W / 2 + l.x, H - SIZE * (scaleOf((TomoCharacter)l.character) + 0.2f) + l.y}}, ms);
  poops(g, m, ms, false);
  if (const int n = b.poop(!g.s.outdoors))
    otherSmell(n, ms);
  if (m && m->kind == Moment::clean)
    swoosh(*m, ms);
}

// ---- birth ----

void shadowed(int px, float baseline, const char *text) {
  gfx::text(px, SIDE / 2, baseline + 1, text, 0, 0.45f);
  gfx::text(px, SIDE / 2, baseline, text, gfx::WHITE);
}

template <typename F>
void starTrail(float width, float alpha, F point) {  // point(age, &x, &y): where it was, false before that
  float x0 = 0, y0 = 0;
  constexpr int n = 12;
  for (int i = 0; i <= n; i++) {
    float x, y;
    if (!point(0.4 * i / n, x, y))
      return;
    if (i) {
      const float fade = 1 - (float)i / (n + 1);
      gfx::line(x0 * SIDE, y0 * SIDE, x * SIDE, y * SIDE, width * fade, 0xF9FA93, 0.25f * fade * alpha);
      gfx::line(x0 * SIDE, y0 * SIDE, x * SIDE, y * SIDE, width * 0.4f * fade, 0xF9FA93, 0.55f * fade * alpha);
    }
    x0 = x, y0 = y;
  }
}

void partingAdult(int character, int pose, float x, float hop) {
  gfx::sprite(petArt(character, pose), SIDE * x, SIDE * FEET - SIZE * (BASELINE - 0.5f) - SIZE * hop);
}

void pulsingStar(double left, double total, float flare, float hop) {
  const double elapsed = max(0.0, total - max(0.0, left));
  const float turns = (float)(0.5 * elapsed + 3.5 * elapsed * elapsed / (2 * total));
  const float glow = (sinf(2 * PI * turns) + 1) / 2, s = 60 * K, cx = SIDE * LANDING_X, y = SIDE * LANDING_Y - hop;
  gfx::glow(cx, y, s * 0.3f, (4 + 14 * glow) * K, 0xFFE14D, 0.43f * glow);
  if (flare > 0) {
    gfx::glow(cx, y - s * 0.3f, s * 0.45f, (10 + 22 * flare) * K, 0xFFE14D, 0.9f * flare);
    gfx::glow(cx, y - s * 0.3f, s * 0.3f, 10 * flare * K, gfx::WHITE, 0.6f * flare);
  }
  const float sc = 0.85f + 0.25f * glow + 0.12f * flare;
  gfx::sprite(A_STAR_BIG, cx, y, {.sx = sc, .sy = sc, .ay = 1});
}

void birthScene(const Game &g, const Moment *intro, int64_t ms) {
  const double now = (double)ms / 1000;
  const double pan = g.skyPanAt >= 0 ? clamp((double)(ms - g.skyPanAt) / 1000 / SKY_PAN_SECONDS, 0.0, 1.0) : 1;
  const int parting = g.s.parting;
  if (g.s.waitingForStar && pan < 1) {
    // The sky over the yard turns to night, then the view tilts up to it.
    const float up = (float)smooth((pan - 0.2) / 0.8) * SIDE;
    {
      gfx::Shift s(0, up);
      room(g, g.simTime(ms), true, ms, false, 0, 0, (float)smooth(pan / 0.35));
      if (parting >= 0)
        partingAdult(parting, look, 0.5f, 0);
    }
    gfx::Shift s(0, up - SIDE);
    nightSky(ms);
    return;
  }
  if (g.s.waitingForStar) {
    nightSky(ms);
    Star star;
    if (shootingStar(now, star)) {
      starTrail(22 * 0.75f * K, 1, [now](double age, float &x, float &y) {
        Star s;
        if (!shootingStar(now - age, s))
          return false;
        x = (float)s.x, y = (float)s.y;
        return true;
      });
      gfx::sprite(A_STAR_FLYING, (float)star.x * SIDE, (float)star.y * SIDE);
    }
    const double shown = g.skyPanAt >= 0 ? smooth(((double)(ms - g.skyPanAt) / 1000 - SKY_PAN_SECONDS) / 0.6) : 1;
    gfx::text(16, SIDE / 2, SIDE * 0.88f + 5, "Catch a shooting star", gfx::WHITE, (0.6f + 0.2f * sinf((float)(ms % 100000) / 1000 * 1.5f)) * (float)shown);
    return;
  }
  if (intro) {
    nightSky(ms);
    const double e = intro->elapsed(ms), fall = intro->duration() - FALL_START;
    const float p = (float)clamp((e - FALL_START) / fall, 0.0, 1.0);
    const float fromX = g.caught ? (float)g.caughtX : HOVER_X, fromY = g.caught ? (float)g.caughtY : -0.1f;
    const auto spot = [&](float q, float &x, float &y) { x = fromX + (LANDING_X - fromX) * q, y = fromY + (LANDING_Y - fromY) * q * q; };
    meadow();
    starTrail((26 + 8 * p) * 0.75f * K, 1 - max(0.0f, p - 0.85f) / 0.15f, [&](double age, float &x, float &y) {
      const double q = (e - age - FALL_START) / fall;
      if (q < 0)
        return false;
      spot((float)min(1.0, q), x, y);
      return true;
    });
    float x, y;
    spot(p, x, y);
    const float sc = (26 + 8 * p) / 30;
    gfx::sprite(A_STAR_PAPER, x * SIDE, y * SIDE, {.sx = sc, .sy = sc});
    if (parting >= 0)
      partingAdult(parting, lookRight, 0.2f, 0);
    return;
  }
  const double left = (double)(g.brain().bornAt - g.simTime(ms)) / 1000, total = g.brain().starWait;
  nightSky(ms);
  {
    gfx::Shift s(0, 0, (float)clamp((total - left) / total, 0.0, 1.0));  // dawn, or whatever time it is
    sky(g.simTime(ms), ms);
  }
  meadow();
  const float hop = (float)clamp((1.3 - left) / 0.3, 0.0, 1.0), burst = (float)clamp((BURST_SECONDS - left) / BURST_SECONDS, 0.0, 1.0);
  pulsingStar(left, total, g.starTapAt >= 0 ? max(0.0f, 1 - (float)(ms - g.starTapAt) / 500) : 0, SIDE * 0.08f * (1 - (1 - hop) * (1 - hop)));
  if (parting >= 0) {  // the grown-up it follows waves goodbye
    const double s = g.brain().sinceLanding(g.simTime(ms));
    if (s < 1.2) {
      partingAdult(parting, lookRight, 0.2f, 0);
    } else if (s < 3.6) {
      partingAdult(parting, happy, 0.2f, alternate(s - 1.2, 0.3) ? 0.1f : 0);
    } else if (s < 6) {
      const int step = (int)((s - 3.6) / 0.3);
      partingAdult(parting, look, 0.2f - 0.09f * (float)(step + 1), step % 2 == 0 ? 0.06f : 0);
    }
  }
  if (const int n = g.starCountdown(ms); n > 0) {
    shadowed(13, SIDE * 0.228f + 5, "A new tomomix will be born in");
    shadowed(30, SIDE * 0.375f + 11, std::to_string(n).c_str());
  }
  if (burst > 0) {
    explosion(burst, SIDE * 0.5f, SIDE * LANDING_X, SIDE * (LANDING_Y - 0.08f));
    gfx::fill(gfx::WHITE, burst);
  }
}

// ---- goodbye ----

void endingScene(const Game &g, float p, int64_t ms) {
  const TomoBrain &b = g.brain();
  const float t = (float)(ms % 1000000) / 1000, glow = (sinf(t * 1.8f) + 1) / 2, bob = sinf(t * 1.2f) * SIDE * 0.02f, shown = max(0.0f, (p - 0.5f) * 2);
  gfx::fill(gfx::INK);
  {
    gfx::Shift s(0, 0, p);
    nightSky(ms);
  }
  const float size = SIDE * 0.86f, sc = size / gfx::boxWidth(A_GHOST_BABY);
  const InkBox &box = ink(b.character);
  const At centered = {SIDE / 2 - (midX(box) - 0.5f) * size, SIDE / 2 - (midY(box) - 0.5f) * size}, standing = {SIDE / 2, SIDE - size / 2};
  gfx::sprite((int)A_GHOST_BABY + (int)b.character, standing.x + (centered.x - standing.x) * p, standing.y + (centered.y - standing.y) * p,
              {.sx = sc, .sy = sc, .alpha = 1 - 0.75f * p});
  if (shown > 0) {
    gfx::glow(SIDE / 2, SIDE / 2 + bob, SIDE * 0.048f, (6 + 14 * glow) * K, 0xFFEB61, 0.9f * shown);
    const float s = 0.96f + 0.06f * glow;
    gfx::sprite(A_STAR_FIXED, SIDE / 2, SIDE / 2 + bob, {.sx = s, .sy = s, .alpha = shown});
    gfx::text(30, SIDE / 2, SIDE * 0.23f + 10, g.s.name, gfx::WHITE, shown);
    const std::string age = b.ageYears == 1 ? "1 year old" : std::to_string(b.ageYears) + " years old";
    gfx::text(16, SIDE / 2, SIDE * 0.79f + 5, age.c_str(), gfx::WHITE, 0.75f * shown);
  }
  if (ms < g.endingHintUntil)
    gfx::text(13, SIDE / 2, SIDE * 0.9f + 5, "Press B again for a new star", gfx::WHITE, 0.9f * min(1.0f, (float)(g.endingHintUntil - ms) / 500));
}

}  // namespace

void drawPanels(const Game &g, int64_t ms, bool darkTop, bool darkBottom);  // panels.cpp

void drawAll(const Game &g, int64_t nowMs) {
  const int64_t ms = g.frozenAt >= 0 ? g.frozenAt : nowMs;
  const TomoBrain &b = g.brain();
  const Moment *m = g.activeMoment(ms);
  bool dark = true;
  if (b.phase == TomoBrain::star) {
    birthScene(g, m && m->kind == Moment::birthIntro ? m : nullptr, ms);
  } else if (b.phase == TomoBrain::gone) {
    endingScene(g, m ? (float)m->progress(ms) : 1, ms);
  } else {
    room(g, g.simTime(ms), g.s.outdoors, ms, b.misbehaving, b.careMistakes, b.disciplineMistakes);
    stage(g, m, ms);
    dark = !b.lightsOn;
    if (dark && !g.s.outdoors)
      gfx::fill(gfx::INK, b.asleep ? 0.7f : 0.55f);
    if (m && m->whiteout(ms) > 0)
      gfx::fill(gfx::WHITE, (float)m->whiteout(ms));
  }
  drawPanels(g, nowMs, dark || (g.s.outdoors && timeOfDay(g.simTime(ms)) == night), dark);
}
